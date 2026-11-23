package com.manga.translator.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 文字块的**视觉行数**统计（2026-09-28）。
 *
 * 背景：译文字号要「和原文一样大」，而字号原文字高 = 内容框高 ÷ 行数。
 * 直接用「OCR 文字块个数」当行数是错的 —— 检测器经常把**同一行**切成两块
 * （空格/标点/气泡分配切分），行数被数大 → 字高估小 → 译文明显偏小。
 * 这里按纵向重叠把块合并成视觉行：同一行的碎片算一行。
 *
 * 纯逻辑（只用 [TextBlock] 几何），便于 JVM 单测。
 */
object TextLayoutMetrics {

    /** 同一行的判定：纵向重叠比例 ≥ [SAME_LINE_OVERLAP] 或中心距 < 平均字高 ×[SAME_LINE_CENTER_RATIO]。 */
    private const val SAME_LINE_OVERLAP = 0.45f
    private const val SAME_LINE_CENTER_RATIO = 0.55f

    /**
     * 逐行框**按视觉行去重**（2026-11-21，Paddle 逐行框接入时新增）。
     *
     * 为什么需要：一个气泡的文字常常被切成多块（Paddle 同一行分两段、ML Kit 分块、
     * 接缝重叠区把同一行报两次），各块都带自己的逐行框。直接摊平会有两个问题：
     * 1. **行框数 ≠ 行数** —— 下游「行高中位数」「字形区 = 行框并集」「盖板」都按这几条算，
     *    行数却按视觉行算（`countVisualLines`）→ 两边对不上：字号量偏、盖板只盖住部分行，
     *    其余行的字从盖板两侧露出来（模拟器实测 4 行泡只拿到 2 行框，行尾露韩文）；
     * 2. 同一行的两条框重复计入 → 行高中位数被拉低、行距比失真。
     *
     * 判据与 [countVisualLines] 同口径：**中心距 < 0.55×行高 = 同一行**，取并集；
     * 竖排按列宽（横坐标）比较。返回**自上而下**（竖排右→左）有序的列表。
     */
    fun dedupeLineBoxes(lineBoxes: List<FloatArray>, vertical: Boolean): List<FloatArray> {
        val usable = lineBoxes.filter { it.size >= 4 }
            .sortedBy { if (vertical) -it[2] else it[1] }
        if (usable.size <= 1) return usable
        val out = mutableListOf<FloatArray>()
        for (box in usable) {
            val last = out.lastOrNull()
            if (last != null) {
                val thickness = if (vertical) {
                    max(last[2] - last[0], box[2] - box[0])
                } else {
                    max(last[3] - last[1], box[3] - box[1])
                }
                val centerA = if (vertical) (last[0] + last[2]) / 2f else (last[1] + last[3]) / 2f
                val centerB = if (vertical) (box[0] + box[2]) / 2f else (box[1] + box[3]) / 2f
                if (abs(centerA - centerB) < thickness * SAME_LINE_CENTER_RATIO) {
                    out[out.size - 1] = floatArrayOf(
                        min(last[0], box[0]),
                        min(last[1], box[1]),
                        max(last[2], box[2]),
                        max(last[3], box[3])
                    )
                    continue
                }
            }
            out += box
        }
        return out
    }

    /** 排版框外扩：默认每侧各扩 15%（内容框 → 至多 1.3 倍），但不得侵入气泡描边 [OUTER_INSET_RATIO]。 */
    const val LAYOUT_GROW_RATIO = 0.30f
    const val LAYOUT_OUTER_INSET_RATIO = 0.04f

    /**
     * 把气泡的**内容框**朝外框方向扩一圈（不侵入外框 4% 描边），返回扩后的气泡副本。
     *
     * 为什么要扩：OCR 内容框贴着字，译文比原文长时很快就放不下 → 字号被压小（用户反馈
     * 「字号感觉小了」）。真实排版（参考项目）是把文字铺满整个气泡框，必要时还会
     * `expandBubbleForTextOverflow` 撑大框；这里做等价的事：在气泡内部给译文更多空间。
     * 扩不动（旁白这种外框≈内容框）时原样返回。
     */
    fun expandContentRect(
        bubble: Bubble,
        growRatio: Float = LAYOUT_GROW_RATIO,
        outerInsetRatio: Float = LAYOUT_OUTER_INSET_RATIO
    ): Bubble {
        val content = BubbleGeometry.contentRect(bubble)
        val outer = BubbleGeometry.outerRect(bubble)
        if (content.width <= 0f || content.height <= 0f) return bubble
        val growPerSideX = content.width * growRatio / 2f
        val growPerSideY = content.height * growRatio / 2f
        val insetX = outer.width * outerInsetRatio
        val insetY = outer.height * outerInsetRatio
        val left = maxOf(outer.left + insetX, content.left - growPerSideX)
        val top = maxOf(outer.top + insetY, content.top - growPerSideY)
        val right = minOf(outer.right - insetX, content.right + growPerSideX)
        val bottom = minOf(outer.bottom - insetY, content.bottom + growPerSideY)
        val width = right - left
        val height = bottom - top
        if (width <= content.width || height <= content.height) return bubble
        return bubble.copy(contentX = left, contentY = top, contentW = width, contentH = height)
    }

    /**
     * 逐行框的**行高中位数**（像素）：横排取每行框的高、竖排取每行框的宽（列宽）。
     *
     * 为什么不用「块框高 ÷ 行数」：块级框偏松（含行距/内边距；粘到气泡描边时 OTSU
     * 墨迹收紧也收不回来——描边被当成墨迹），行高被系统性放大（2026-10-14 真机实测：
     * 同一张图上 4 行泡 lineH=45.3、5 行泡 lineH=34.9，前者译文比原文大 1/3、
     * 白盖板戳出气泡）。ML Kit 自带的逐行框紧贴字形，中位数抗单行离群。
     *
     * 返回 0f = 输入不可用（空 / 维度非法），调用方退回老口径。
     */
    fun medianLineBoxDimPx(lineBoxes: List<FloatArray>, vertical: Boolean): Float {
        val dims = lineBoxes.mapNotNull { lb ->
            when {
                lb.size < 4 -> null
                vertical -> (lb[2] - lb[0]).takeIf { it > 1f }
                else -> (lb[3] - lb[1]).takeIf { it > 1f }
            }
        }.sorted()
        if (dims.isEmpty()) return 0f
        return dims[dims.size / 2]
    }

    /**
     * 原文**行距 ÷ 单行字高**（2026-11-20 用户「这个行距不是定值吧」）。
     *
     * 背景：渲染层的行距一直是写死的 CSS 常量（`.mt-bubble-content{line-height:1.48}`），
     * 对每一页、每一条气泡都用同一个值。用户看出来了 —— 原文的行距/字高比例本来就
     * 因作品、字号、行框高而不同，写死一个值必然「有的地方对、有的地方太挤/太松」。
     *
     * 口径：
     * - 行距 = 相邻**行框中心**的纵向距离的中位数（用中心而不是顶边，行框高不等时不会漂）；
     * - 字高 = [medianLineBoxDimPx]（同一批行框的行高中位数）；
     * - 竖排取横向，方向反过来（从右往左）也没关系，取的是绝对距离。
     *
     * 为什么用「行框中位数」而不是「块框高 ÷ 行数」：块框含内边距与最后一行下方的
     * 空白，两者都会被算进行距（见 [medianLineBoxDimPx] 的同款理由）。
     *
     * @return 比例（正常 1.1~1.9）；行框不足 2 个、字高量不到、结果离谱时返回 0f
     *         = 调用方用渲染层默认值。
     */
    fun lineSpacingRatio(lineBoxes: List<FloatArray>, vertical: Boolean): Float {
        val usable = lineBoxes.filter { it.size >= 4 }
        if (usable.size < 2) return 0f
        val centers = usable
            .sortedBy { if (vertical) -it[2] else it[1] }
            .map { if (vertical) (it[0] + it[2]) / 2f else (it[1] + it[3]) / 2f }
        val pitches = (1 until centers.size)
            .map { abs(centers[it] - centers[it - 1]) }
            .filter { it > 1f }
            .sorted()
        if (pitches.isEmpty()) return 0f
        val pitch = pitches[pitches.size / 2]
        val ink = medianLineBoxDimPx(usable, vertical)
        if (ink <= 1f) return 0f
        val ratio = pitch / ink
        // 离谱值一律当「没量到」：行框被辉光/贴边撑开、或两行其实是一行被切碎，
        // 会算出 1.0 以下或 2.5 以上的数；宁可用默认行距，也不要排出一坨。
        if (ratio < MIN_LINE_SPACING_RATIO || ratio > MAX_LINE_SPACING_RATIO) return 0f
        return ratio
    }

    /** [lineSpacingRatio] 的可信区间（超出即视为测量失败）。 */
    const val MIN_LINE_SPACING_RATIO = 1.02f
    const val MAX_LINE_SPACING_RATIO = 2.30f

    /**
     * 横向 em 口径（2026-11-20 第十一轮，修「旁白译文还能再收紧一点」）：
     * 行墨迹宽 ÷ 该行**全宽字元数** = 一个字元的排版宽度（em）。
     *
     * 为什么需要：字号基线用的「墨迹行高」是一行里**所有字形上下极端的跨度**，
     * 韩文/假名的字形充满度低，跨度和 em 差得远（진투 泡实测：行墨迹跨 120px、
     * 横向 em 只有 ~90px → 译文字号被系统性放大 1.35 倍，用户「还能再收紧一点」；
     * 中文方块字充满度 ~0.9，没有这个问题）。全宽字元（韩文/汉字/假名/全角标点）
     * 横向宽度均匀，这个口径对它们是稳的；拉丁/数字宽度差异大，会翻车，
     * 所以全宽字元不占多数时返回 null（调用方保留高度口径）。
     *
     * @return em 像素；字元太少 / 全宽字元不占多数 / 结果离谱时返回 null。
     */
    fun emFromLineInkWidth(lineWidthPx: Float, lineText: String): Float? {
        if (lineWidthPx < 8f) return null
        var units = 0f
        var fullWidth = 0
        var visible = 0
        for (ch in lineText) {
            when (ch.code) {
                in 0xAC00..0xD7A3, in 0x3400..0x9FFF, in 0xF900..0xFAFF,
                in 0x3040..0x30FF, in 0x31F0..0x31FF,
                in 0x3000..0x303F, in 0xFF01..0xFF60 -> {
                    if (!ch.isWhitespace()) {
                        fullWidth++
                        visible++
                    }
                    units += 1f
                }
                0x20 -> units += 0.5f
                else -> {
                    if (!ch.isWhitespace()) visible++
                    units += 0.5f
                }
            }
        }
        if (units < 2f || visible < 2) return null
        if (visible > 0 && fullWidth.toFloat() < visible * 0.6f) return null
        val em = lineWidthPx / units
        return if (em in 4f..400f) em else null
    }

    /**
     * 原文**没有换行符**（或换行数与行框数不等）时，按行框宽度比例把整段文字近似分到各行，
     * 再逐行量 em（2026-11-20，用户「字号尽量和原图一样」）。
     *
     * 为什么需要：逐行 em 矫正的旧前提是「`originalText` 按 `\\n` 切出的行数 == 行框数」，
     * 而 OCR 经常给多行框却不给换行（ML Kit 块内换行未必写进 text）。条件一不满足，
     * 矫正整段跳过，字号只剩「行墨迹跨度」口径 —— 韩文跨度能到 1.3~1.4×em，译文因此
     * 系统性偏大。**同页里带换行的气泡正常、不带偏大**，观感就是「字号很随机」。
     *
     * 分配是近似的（每行字符数 ∝ 行框宽），只在**没有更好信息**时兜底：
     * 单行、字太少（< 行数×2）、宽度非法都返回空表，调用方保留高度口径。
     * 调用方仍要求「估出的 em 必须小于高度口径」才采用（只收不放），量偏也只会偏保守。
     */
    fun estimateLineEmsByWidth(text: String, lineWidthsPx: List<Float>): List<Float> {
        if (lineWidthsPx.size < 2) return emptyList()
        val compact = text.filterNot { it == '\n' || it == '\r' }.trim()
        if (compact.length < lineWidthsPx.size * 2) return emptyList()
        val totalWidth = lineWidthsPx.sum()
        if (!totalWidth.isFinite() || totalWidth <= 0f) return emptyList()
        val ems = ArrayList<Float>(lineWidthsPx.size)
        var consumed = 0
        lineWidthsPx.forEachIndexed { index, width ->
            val remainingLines = lineWidthsPx.size - index
            val remainingChars = compact.length - consumed
            if (remainingChars <= 0) return@forEachIndexed
            val share = if (remainingLines <= 1) {
                remainingChars
            } else {
                val byWidth = kotlin.math.round(compact.length * width / totalWidth).toInt()
                byWidth.coerceIn(1, (remainingChars - (remainingLines - 1)).coerceAtLeast(1))
            }
            if (share <= 0) return@forEachIndexed
            val chunk = compact.substring(consumed, (consumed + share).coerceAtMost(compact.length))
            consumed += share
            emFromLineInkWidth(width, chunk)?.let { ems += it }
        }
        return ems
    }

    /**
     * 统计视觉行数；空输入返回 1。
     *
     * ⚠️ 2026-10-14 修：**同一个块里的多行**以前被算成 1 行 —— 而 ML Kit 返回的是块级框，
     * 「两行并成一个块」是常态（真机夹具：4 行韩文只给 3 个块）。行数少算一行，
     * 「框高 ÷ 行数」就翻倍 → `font_height_percent` 翻倍 → 译文比原文大一大截、整块戳出气泡
     * （用户 2026-10-14：「超出太多了吧」）。
     *
     * 现在的口径：块按行分组（同一行被切成多块时只算一行），**每组的行数取组内块 `lineCount`
     * 的最大值**再求和 —— `lineCount` 来自检测器本身（ML Kit = `block.lines`；Paddle 单框 = 1，
     * 合并块 = 组内行数）。检测器没给行数的老数据 `lineCount` 默认 1，行为与改动前一致。
     */
    fun countVisualLines(blocks: List<TextBlock>): Int {
        val usable = blocks.filter { it.bottom > it.top }
        if (usable.isEmpty()) return 1
        val sorted = usable.sortedBy { it.top }
        var lines = 0
        var currentTop = 0f
        var currentBottom = 0f
        var currentCount = 0
        var currentLineSpan = 1
        val heights = mutableListOf<Float>()
        sorted.forEach { block ->
            val blockLineSpan = block.lineCount.coerceAtLeast(1)
            if (currentCount == 0) {
                currentTop = block.top
                currentBottom = block.bottom
                currentCount = 1
                currentLineSpan = blockLineSpan
                heights += block.bottom - block.top
                return@forEach
            }
            val averageHeight = (heights.sum() / heights.size).coerceAtLeast(1f)
            val overlap = min(currentBottom, block.bottom) - max(currentTop, block.top)
            val shorter = min(currentBottom - currentTop, block.bottom - block.top).coerceAtLeast(1f)
            val overlapRatio = overlap / shorter
            val centerDistance = abs(((currentTop + currentBottom) / 2f) - ((block.top + block.bottom) / 2f))
            val sameLine = overlapRatio >= SAME_LINE_OVERLAP ||
                centerDistance < averageHeight * SAME_LINE_CENTER_RATIO
            if (sameLine) {
                currentTop = min(currentTop, block.top)
                currentBottom = max(currentBottom, block.bottom)
                currentCount += 1
                currentLineSpan = maxOf(currentLineSpan, blockLineSpan)
                heights += block.bottom - block.top
            } else {
                lines += currentLineSpan
                currentTop = block.top
                currentBottom = block.bottom
                currentCount = 1
                currentLineSpan = blockLineSpan
                heights += block.bottom - block.top
            }
        }
        if (currentCount > 0) lines += currentLineSpan
        return lines.coerceAtLeast(1)
    }
}
