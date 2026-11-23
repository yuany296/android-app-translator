package com.manga.translator.translate

/**
 * 像素感知均衡断行（2026-10-14，与 `app/src/main/assets/mt-overlay-renderer.js` 的
 * `breakBalancedLines` **同权重**）。
 *
 * ## 为什么
 *
 * 用户反馈两类排版问题：
 * 1. **有些行只有一两个字** —— 贪心换行的经典毛病（末行孤字）；
 * 2. **断点落在词中间** —— 字符数均衡把「讨｜厌它」劈成两行。
 *
 * 这一层用「分词（ICU 词典分词）+ 实测宽度」替换纯字符贪心：断点只在词边界，
 * 标点优先/禁则（行首不出现收尾标点、行尾不出现开引号）。
 *
 * ## 2026-11-04：不再「拉平所有行」
 *
 * 用户反馈「排版太均匀，不好看」。根因：固定总宽时 `Σ(行宽 − 平均行宽)²` 的最优解
 * 就是**等宽**，怎么调权重都改不了。现在分两条路：
 *
 * - 有原文逐行宽度比例（[lineWidthRatios]）→ DP 的每行目标宽度按比例分配，
 *   译文模仿原文的「短-长-中」形状；
 * - 没有 → **贪心填行 + 末行孤字修正**，行宽自然参差（[greedyWithOrphanFix]）。
 *
 * ## 三条渲染链路共用
 *
 * - 浏览器 DOM（JS 同名函数）；
 * - 悬浮球覆盖层 `OverlayController`（TextView + StaticLayout）；
 * - 覆盖层关闭时的整图 PNG `WebtoonImageTranslator.drawText`。
 *
 * 三条链路的权重必须一致，否则同一次翻译在不同链路下断行不同。
 *
 * ## 约束「行数不变」
 *
 * 调用方都先用原字号/字号拟合拿到**贪心行数**，再调这里断成同样的行数 ——
 * 行数变化会让文字块高度变化、刚拟合好的字号失效。断不开（无解/已含换行/行数≤1）
 * 返回 null，调用方保持原文本。
 */
object BalancedLineBreaker {

    /** 分词单元：`sepAfter` = 段后空白（换行时行尾空格会被折叠，对齐时按保守处理）。 */
    data class Unit(
        val text: String,
        val sepAfter: String = "",
        val wordLike: Boolean = true
    )

    /** 行首不能出现的收尾标点（会挂在前一行末尾）。 */
    private val CLOSING_PUNCT = Regex("[。，、！？；：）］｝」』〉》’”…‥・,!?;:)\\]}\u0027\u0022]")

    /** 省略号字符（2026-11-22）：连续省略号是**不可拆**的整体，断在两个 … 之间 = 省略号占两行。 */
    private val ELLIPSIS_CHAR = Regex("[‥…⋯]")

    /** 行尾不能出现的开引/开括号（会挂到下一行开头）。 */
    private val OPENING_PUNCT = Regex("[（［｛「『〈《“‘〔【(\\[{]")

    /** CJK 字符（含假名/谚文）：超宽单元拆字用。 */
    private val CJK_CHAR = Regex("[\\u3400-\\u9fff\\u3040-\\u30ff\\uac00-\\ud7af]")

    /** 断点落在标点之后：折扣（优先在标点后断行）。 */
    const val PUNCT_BONUS = 60f

    /** 行首收尾标点 / 行尾开括号：重罚（几乎禁止）。 */
    const val FORBIDDEN_PENALTY = 600f

    /** 单单元成行（一个词占一行）：丑。 */
    const val SINGLE_UNIT_PENALTY = 120f

    /** 末行过短（≤2 单元）：丑。 */
    const val SHORT_LAST_PENALTY = 45f

    /** 超宽：尽量别发生；无解时允许（字号拟合/CSS 兜底）。 */
    const val OVERFLOW_WEIGHT = 8f
    const val OVERFLOW_FLAT = 400f

    /** 均衡断行最多支持几行（与渲染层 JS 的上限一致）。 */
    const val MAX_LINES = 8

    /** 比例分配的每行目标宽度下限（平均单元数的倍数）：低于它说明比例里有窄条噪声。 */
    const val MIN_TARGET_UNITS = 1.5f

    /**
     * 动态规划断行：把 [text] 断成恰好 [lineCount] 行。
     *
     * @param measure 文本宽度测量（像素）。
     * @param tokenize 分词（默认 ICU 词典分词；测试可注入）。
     * @return 断好的行列表；无解（单元数不够/行数非法）返回 null。
     */
    fun breakLines(
        text: String,
        lineCount: Int,
        maxWidthPx: Float,
        measure: (String) -> Float,
        tokenize: (String) -> List<Unit> = { segmentWithIcu(it) },
        /**
         * 原文逐行宽度比例（可空，长度必须 = [lineCount]）。
         *
         * 给了就按它分配每行的目标宽度（模仿原文的「短-长-中」形状）；
         * 没给就退回**贪心填行 + 末行孤字修正** —— 不再把所有行拉成一样宽
         * （用户 2026-11-04：「排版太均匀，不好看」）。
         */
        lineWidthRatios: FloatArray? = null
    ): List<String>? {
        // 2026-11-22：先折叠连续空白，再清掉 CJK 邻接的行拼接空格（「定不久后 海上」
        // 「什 么事。」）—— 这些空格不是词界，留在单元里会被 DP 当成行中空格画出来。
        // 拉丁/谚文词间空格由 CjkJoinerWhitespace 口径保留。
        val raw = CjkJoinerWhitespace.strip(text.replace(Regex("\\s+"), " ")).trim()
        val lines = lineCount.coerceIn(1, MAX_LINES)
        if (raw.isEmpty() || lines <= 1 || raw.indexOf('\n') >= 0 || maxWidthPx <= 0f) return null
        var units: List<Unit> = mergeEllipsisRuns(tokenize(raw))
        if (units.size <= lines) return null
        units = splitOverwideUnits(units, maxWidthPx, measure)
        val widths = units.map { (measure(unitText(it))).coerceAtLeast(0f) }
        val ratios = sanitizeRatios(lineWidthRatios, lines)
        return if (ratios != null && hasFeasibleTargets(ratios, widths)) {
            plan(units, widths, lines, maxWidthPx, ratios)
        } else {
            // 贪心凑不出目标行数（例如调用方按硬换行算的行数比自然换行多）时，
            // 退回等分 DP 保证「行数不变」这条硬约束。
            greedyWithOrphanFix(units, widths, lines, maxWidthPx)
                ?: plan(units, widths, lines, maxWidthPx, null)
        }
    }

    /**
     * 劣质比例守卫（2026-11-19）：OCR 在光晕/描边字上经常多切出窄条行框，宽度比例里
     * 会混进一根「只装得下一两个字」的细条。DP 的代价是像素平方级，目标行宽差 1 个字
     * 就是上万的开销，固定罚项（单单元成行 120）根本压不住 —— 真机案例：译文
     * 「别说搏斗的痕迹，连逃跑的痕迹都没有。」的「连」被单独挤成一行。
     *
     * 任一行目标宽度装不下 [MIN_TARGET_UNITS] 个平均单元，整组比例不可信，
     * 放弃并退回贪心 + 末行孤字修正（行数硬约束由调用方兜底）。合理的短行
     * （如「없다.」两三字）仍能通过，不受影响。
     */
    internal fun hasFeasibleTargets(ratios: FloatArray, widths: List<Float>): Boolean {
        if (widths.isEmpty()) return false
        val total = widths.sum()
        val ratioSum = ratios.sum()
        if (total <= 0f || ratioSum <= 0f) return false
        val minTarget = (total / widths.size) * MIN_TARGET_UNITS
        return ratios.all { ratio -> total * ratio / ratioSum >= minTarget }
    }

    /**
     * 合并分词结果里的「连续省略号」为一个单元（2026-11-22，纯函数）：
     * ICU/退化分词都可能把 … 逐个切开；DP 与贪心都在**单元之间**选断点，
     * 不合并就会出现「哇…｜…这」这种把省略号劈成两行的断点
     * （用户反馈「省略号太长了，占据了两行」）。与 JS 渲染层 `mergeEllipsisRuns` 同权重。
     */
    internal fun mergeEllipsisRuns(units: List<Unit>): List<Unit> {
        if (units.size < 2) return units
        val result = ArrayList<Unit>(units.size)
        units.forEach { unit ->
            val last = result.lastOrNull()
            if (last != null &&
                ELLIPSIS_CHAR.containsMatchIn(last.text) &&
                ELLIPSIS_CHAR.containsMatchIn(unit.text) &&
                last.sepAfter.isEmpty() &&
                unit.sepAfter.isEmpty()
            ) {
                result[result.size - 1] = Unit(
                    text = last.text + unit.text,
                    sepAfter = unit.sepAfter,
                    wordLike = last.wordLike && unit.wordLike
                )
            } else {
                result += unit
            }
        }
        return result
    }

    /**
     * 从原文逐行框（百分比 `[left, top, right, bottom]`）算各行宽度比例。
     *
     * 行数对不上（块框合并/跨缝合并导致）/ 拿不到返回 null，调用方退回贪心。
     */
    fun lineWidthRatios(lineBoxes: List<FloatArray>?, lineCount: Int): FloatArray? {
        if (lineBoxes == null || lineCount <= 1) return null
        val boxes = lineBoxes.filter { it.size >= 4 }
        if (boxes.size != lineCount) return null
        val widths = boxes.sortedBy { it[1] }.map { (it[2] - it[0]).coerceAtLeast(0.01f) }
        return widths.toFloatArray()
    }

    private fun sanitizeRatios(ratios: FloatArray?, lines: Int): FloatArray? {
        if (ratios == null || ratios.size != lines || lines <= 1) return null
        var sum = 0f
        ratios.forEach { ratio ->
            if (ratio.isNaN() || ratio.isInfinite() || ratio <= 0f) return null
            sum += ratio
        }
        return if (sum > 0f) ratios else null
    }

    /**
     * 贪心填行（每行都填到可用宽度），只修**末行孤字**：末行只有 1~2 个单元时，
     * 从上一行挪最后一个单元下来（挪完不超宽才挪）。行数保持不变。
     *
     * 为什么不用 DP 均衡：固定总宽时 `Σ(行宽 − 目标)²` 的最优解就是等宽 ——
     * 这正是「排版太均匀」的来源。模仿原文形状只能靠逐行目标宽度（[plan] 的 ratios 分支）。
     */
    private fun greedyWithOrphanFix(
        units: List<Unit>,
        widths: List<Float>,
        lines: Int,
        maxWidthPx: Float
    ): List<String>? {
        val rows = mutableListOf<MutableList<Int>>()
        var current = mutableListOf<Int>()
        var used = 0f
        units.indices.forEach { index ->
            val width = widths[index]
            if (used > 0f && used + width > maxWidthPx) {
                rows += current
                current = mutableListOf()
                used = 0f
            }
            current += index
            used += width
        }
        if (current.isNotEmpty()) rows += current
        if (rows.size != lines) return null

        val last = rows.last()
        if (rows.size >= 2 && last.size <= 2) {
            val previous = rows[rows.size - 2]
            if (previous.size >= 2) {
                val moved = previous.last()
                val lastWidth = last.sumOf { widths[it].toDouble() }.toFloat() + widths[moved]
                if (lastWidth <= maxWidthPx) {
                    previous.removeAt(previous.size - 1)
                    last.add(0, moved)
                }
            }
        }
        return rows.map { row ->
            buildString {
                row.forEach { index -> append(units[index].text).append(units[index].sepAfter) }
            }.trimEnd()
        }
    }

    /** 单元有效宽度 = 文本宽 + 段后空白宽。 */
    private fun unitText(unit: Unit): String = unit.text + unit.sepAfter

    /** 贪心换行需要几行（调用方用它拿「当前行数」，保证重排前后行数一致）。 */
    fun countGreedyLines(
        text: String,
        maxWidthPx: Float,
        measure: (String) -> Float,
        tokenize: (String) -> List<Unit> = { segmentWithIcu(it) }
    ): Int {
        if (text.isEmpty() || maxWidthPx <= 0f) return 0
        var total = 0
        text.split('\n').forEach { segment ->
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) return@forEach
            val units = mergeEllipsisRuns(tokenize(trimmed))
            if (units.isEmpty()) return@forEach
            val widths = units.map { measure(unitText(it)).coerceAtLeast(0f) }
            var lines = 1
            var used = 0f
            widths.forEach { width ->
                if (used > 0f && used + width > maxWidthPx) {
                    lines += 1
                    used = width
                } else {
                    used += width
                }
            }
            total += lines
        }
        return total
    }

    /** 单个 CJK 单元比一行还宽（长词/无标点长串）时拆成单字，否则 DP 只能让它超宽。 */
    internal fun splitOverwideUnits(
        units: List<Unit>,
        maxWidthPx: Float,
        measure: (String) -> Float
    ): List<Unit> {
        val result = ArrayList<Unit>(units.size)
        units.forEach { unit ->
            val width = measure(unitText(unit))
            if (width <= maxWidthPx || !CJK_CHAR.containsMatchIn(unit.text)) {
                result += unit
                return@forEach
            }
            val chars = unit.text.toList()
            chars.forEachIndexed { index, ch ->
                result += Unit(
                    text = ch.toString(),
                    sepAfter = if (index == chars.size - 1) unit.sepAfter else "",
                    wordLike = false
                )
            }
        }
        return result
    }

    /**
     * DP 主体（与 JS 同权重）：
     * 代价 = Σ(行宽 − 目标行宽)² + 单单元成行罚 + 末行过短罚 + 超宽重罚
     *        − 标点后断行折扣（≥0）+ 行首收尾标点/行尾开括号重罚。
     */
    private fun plan(
        units: List<Unit>,
        widths: List<Float>,
        lines: Int,
        maxWidthPx: Float,
        lineWidthRatios: FloatArray?
    ): List<String>? {
        val n = units.size
        if (n < lines) return null
        val prefix = FloatArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + widths[i]
        val total = prefix[n]
        // 逐行目标宽度（2026-11-04）：给了原文行宽比例就按比例分配，模仿原文形状；
        // 没给仍按等分（老行为，调用方现在只在有比例时走 DP）。
        val ratioSum = lineWidthRatios?.sum()?.takeIf { it > 0f } ?: 0f
        val targets = FloatArray(lines) { index ->
            if (lineWidthRatios == null || ratioSum <= 0f) {
                total / lines.toFloat()
            } else {
                (total * lineWidthRatios[index] / ratioSum).coerceIn(1f, maxWidthPx)
            }
        }
        val inf = Float.MAX_VALUE / 8f

        val cost = Array(lines + 1) { FloatArray(n + 1) { inf } }
        val back = Array(lines + 1) { IntArray(n + 1) { -1 } }
        cost[0][0] = 0f
        for (line in 1..lines) {
            for (end in line..(n - (lines - line))) {
                var best = inf
                var bestStart = -1
                // 标点禁则当作**硬约束**（2026-11-20，真机 issue①）：
                // 软罚分（FORBIDDEN_PENALTY = 600）会被行宽误差盖过去 ——
                // 真机 `'伊瑟尔',我身边的银河啊。` 断成 `'伊瑟尔 / ',我身边的 / 银河啊。`，
                // 行首的直引号与逗号（罚分 600）比「把两行拉平」的收益（>600）更便宜。
                // 现在：同一状态下只要存在不含行首收尾标点的断点，就只在它们中间选；
                // 全都违规时才退回罚分最小者（保证不会因为这条规则变成无解）。
                var forbiddenBest = inf
                var forbiddenStart = -1
                for (start in (line - 1) until end) {
                    val previous = cost[line - 1][start]
                    if (previous >= inf) continue
                    val width = prefix[end] - prefix[start]
                    val target = targets[line - 1]
                    var lineCost = previous + (width - target) * (width - target)
                    if (width > maxWidthPx) {
                        val over = width - maxWidthPx
                        lineCost += over * over * OVERFLOW_WEIGHT + OVERFLOW_FLAT
                    }
                    val unitsOnLine = end - start
                    val firstText = units[start].text
                    val lastText = units[end - 1].text
                    if (unitsOnLine == 1) lineCost += SINGLE_UNIT_PENALTY
                    if (end == n && unitsOnLine <= 2) lineCost += SHORT_LAST_PENALTY
                    var forbidden = false
                    if (firstText.isNotEmpty() && CLOSING_PUNCT.matches(firstText.take(1))) {
                        lineCost += FORBIDDEN_PENALTY
                        forbidden = true
                    }
                    if (lastText.isNotEmpty() && OPENING_PUNCT.matches(lastText.takeLast(1))) {
                        lineCost += FORBIDDEN_PENALTY
                        forbidden = true
                    }
                    if (lastText.isNotEmpty() && CLOSING_PUNCT.matches(lastText.takeLast(1))) {
                        lineCost -= PUNCT_BONUS
                    }
                    if (forbidden) {
                        if (lineCost < forbiddenBest) {
                            forbiddenBest = lineCost
                            forbiddenStart = start
                        }
                    } else if (lineCost < best) {
                        best = lineCost
                        bestStart = start
                    }
                }
                if (bestStart < 0) {
                    best = forbiddenBest
                    bestStart = forbiddenStart
                }
                cost[line][end] = best
                back[line][end] = bestStart
            }
        }
        if (cost[lines][n] >= inf) return null
        val rows = arrayOfNulls<String>(lines)
        var cursor = n
        for (line in lines downTo 1) {
            val start = back[line][cursor]
            if (start < 0) return null
            val builder = StringBuilder()
            for (index in start until cursor) {
                builder.append(units[index].text).append(units[index].sepAfter)
            }
            rows[line - 1] = builder.toString().trimEnd()
            cursor = start
        }
        return rows.map { it ?: "" }
    }

    /**
     * ICU 词典分词（`android.icu.text.BreakIterator`）：CJK 按词切（「讨厌」不被劈开），
     * 标点/空白各自成段（空白挂到前一段的 `sepAfter`）。
     *
     * 纯 JVM 单测里 `android.icu` 不可用（not mocked）→ 捕获后回退到
     * [fallbackSegment]（拉丁按空格、CJK 逐字）；单测请直接用假分词器注入。
     */
    internal fun segmentWithIcu(text: String): List<Unit> {
        return runCatching {
            val iterator = android.icu.text.BreakIterator.getWordInstance(java.util.Locale.getDefault())
            iterator.setText(text)
            val units = ArrayList<Unit>(text.length / 2 + 2)
            var start = iterator.first()
            var end = iterator.next()
            while (end != android.icu.text.BreakIterator.DONE) {
                val segment = text.substring(start, end)
                if (segment.isBlank()) {
                    if (units.isNotEmpty()) {
                        val last = units[units.size - 1]
                        units[units.size - 1] = last.copy(sepAfter = " ")
                    }
                } else {
                    units += Unit(
                        text = segment,
                        sepAfter = "",
                        wordLike = segment.firstOrNull()?.isLetterOrDigit() == true
                    )
                }
                start = end
                end = iterator.next()
            }
            units
        }.getOrElse { fallbackSegment(text) }
    }

    /** 无 ICU 时的退化分词：拉丁按空格切词；CJK/标点逐字。 */
    internal fun fallbackSegment(text: String): List<Unit> {
        val units = ArrayList<Unit>(text.length)
        val buffer = StringBuilder()
        fun flush() {
            if (buffer.isNotEmpty()) {
                units += Unit(text = buffer.toString(), sepAfter = "", wordLike = true)
                buffer.setLength(0)
            }
        }
        text.forEach { ch ->
            when {
                ch.isWhitespace() -> {
                    flush()
                    if (units.isNotEmpty()) {
                        val last = units[units.size - 1]
                        if (last.sepAfter.isEmpty()) units[units.size - 1] = last.copy(sepAfter = " ")
                    }
                }
                else -> {
                    val single = ch.toString()
                    if (CJK_CHAR.matches(single) ||
                        CLOSING_PUNCT.matches(single) ||
                        OPENING_PUNCT.matches(single)
                    ) {
                        flush()
                        units += Unit(text = single, sepAfter = "", wordLike = CJK_CHAR.matches(single))
                    } else {
                        buffer.append(ch)
                    }
                }
            }
        }
        flush()
        return units
    }
}
