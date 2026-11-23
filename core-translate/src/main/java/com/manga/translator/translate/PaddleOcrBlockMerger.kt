package com.manga.translator.translate

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 参考 C:\homework\translator 中 ocr-lines / ocr-cluster-geometry 的聚合思路，
 * 把 PaddleOCR 检测出的碎片按「同一行 → 同一段落/气泡」合并为完整句子。
 *
 * 与之前固定像素阈值相比，这里全部使用相对于字体高度的比例阈值，
 * 在大屏手机截图上也能把同一句话（包括跨行的对白）合并到一起。
 */
object PaddleOcrBlockMerger {

    fun mergeBlocks(
        blocks: List<TextBlock>,
        imageWidth: Int,
        imageHeight: Int,
        seamTopPx: Int = 0,
        seamBottomPx: Int = 0
    ): List<TextBlock> {
        if (blocks.size <= 1) return blocks.map { withSelfLineBox(it) }
        // 拼接图内部的切缝（2026-11-01）：段落合并不能跨缝，贴缝的半行单独成组，
        // 交给接缝配对。纯几何，不增加 OCR 次数。
        val seams = buildList {
            if (seamTopPx in 1 until imageHeight) add(seamTopPx.toFloat())
            if (seamBottomPx in 1 until imageHeight) add(seamBottomPx.toFloat())
        }
        // 同一句被两次检测/识别成近似变体时先只留一份（2026-11-01，pageHash ca9603cd…）：
        // 两版都进段落合并会被拼成「正确句 + 错字句」，译文重复两遍。
        // 只对「文本高相似 + 框在横纵方向都高度重叠」生效，不碰两个独立气泡。
        val deduped = dedupeNearDuplicateBlocks(blocks)
        if (deduped.size <= 1) return deduped
        val lines = mergeIntoLines(deduped)
        val paragraphs = mergeIntoParagraphs(lines, imageWidth, imageHeight, seams)
        return paragraphs.mapIndexed { index, group ->
            mergeGroupToBlock(group, index, imageWidth, imageHeight)
        }.filter { it.text.isNotBlank() }
    }

    /**
     * 近似重复块去重：几何先挡（便宜），再做 Levenshtein（贵）。
     * 保留更可信的一份：行数更多 > 置信度更高 > 文本更长 > 面积更大。
     */
    private fun dedupeNearDuplicateBlocks(blocks: List<TextBlock>): List<TextBlock> {
        val kept = mutableListOf<TextBlock>()
        for (block in blocks) {
            val index = kept.indexOfFirst { existing -> isNearDuplicateBlock(existing, block) }
            if (index < 0) {
                kept += block
            } else if (isBetterDuplicate(block, kept[index])) {
                kept[index] = block
            }
        }
        return kept
    }

    private fun isNearDuplicateBlock(a: TextBlock, b: TextBlock): Boolean {
        val verticalOverlap = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f) /
            min(a.heightPx(), b.heightPx()).coerceAtLeast(1f)
        val horizontalOverlap = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f) /
            min(a.widthPx(), b.widthPx()).coerceAtLeast(1f)
        if (verticalOverlap < 0.55f || horizontalOverlap < 0.50f) return false
        val aText = OcrTextSimilarity.normalize(a.text)
        val bText = OcrTextSimilarity.normalize(b.text)
        return OcrTextSimilarity.isNearDuplicate(aText, bText)
    }

    private fun isBetterDuplicate(candidate: TextBlock, existing: TextBlock): Boolean {
        val candidateLines = TextLineGeometry.lineCount(candidate)
        val existingLines = TextLineGeometry.lineCount(existing)
        if (candidateLines != existingLines) return candidateLines > existingLines
        // 行数相同再比「文本换行结构与行数是否一致」：近似变体里常有一份是单行合并块
        // （文本无 \n 但 lineCount=2），正确识别的多行块会带 \n。
        val candidateConsistency = kotlin.math.abs(
            (candidate.text.count { it == '\n' } + 1) - candidateLines
        )
        val existingConsistency = kotlin.math.abs(
            (existing.text.count { it == '\n' } + 1) - existingLines
        )
        if (candidateConsistency != existingConsistency) {
            return candidateConsistency < existingConsistency
        }
        if (candidate.confidence != existing.confidence) return candidate.confidence > existing.confidence
        val candidateText = OcrTextSimilarity.normalize(candidate.text).length
        val existingText = OcrTextSimilarity.normalize(existing.text).length
        if (candidateText != existingText) return candidateText > existingText
        return candidate.areaPx() > existing.areaPx()
    }

    private fun mergeIntoLines(blocks: List<TextBlock>): List<List<TextBlock>> {
        val sorted = blocks.sortedWith(compareBy<TextBlock> { it.top }.thenBy { it.left })
        val groups = mutableListOf<MutableList<TextBlock>>()
        for (block in sorted) {
            var placed = false
            for (group in groups) {
                if (group.any { shouldJoinSameLine(it, block) }) {
                    group += block
                    placed = true
                    break
                }
            }
            if (!placed) {
                groups += mutableListOf(block)
            }
        }
        return groups
    }

    private fun shouldJoinSameLine(a: TextBlock, b: TextBlock): Boolean {
        val aVertical = isVerticalBlock(a)
        val bVertical = isVerticalBlock(b)
        // 竖排「同行」= 同一列里上下接续，所以只对**都像竖列**的块按竖排语义判定。
        //
        // ⚠️ 2026-09-30 修正：原来这里是 `if (aVertical != bVertical) return false`，
        // 只用一个**很弱的宽高比**（`height >= width * 1.15`）就给块定方向 ——
        // 横排三行文本的大框很容易被误判成「竖块」，后面 `mergeGroupToBlock` 便按
        // 列序（centerX 降序）+ 无分隔符拼接，**原文在翻译前就已经乱了**
        // （用户反馈：译文「捕, 追术教导技将它NPC唯一的那」）。
        // 现在用 [looksLikeColumnPair] 的排布判据兜底：一对块必须**横向几乎不重叠、
        // 纵向高度重叠**才算「并排的列」。
        val columnPair = looksLikeColumnPair(a, b)
        if (!columnPair && aVertical != bVertical) return false

        val hA = a.heightPx()
        val hB = b.heightPx()
        val wA = a.widthPx()
        val wB = b.widthPx()
        val maxH = max(hA, hB)
        val minH = min(hA, hB)
        val maxW = max(wA, wB)
        val minW = min(wA, wB)
        if (minH <= 0f || minW <= 0f) return false
        if (maxH / minH > HEIGHT_RATIO_LIMIT) return false

        return if (columnPair) {
            // 竖排「同一行」= 同一横排里**并排的列**（右列在前、左列在后）。
            //
            // 2026-09-30 修正：这里原来（在 `aVertical` 语义下）要求
            // `overlapX >= minW * MIN_OVERLAP_RATIO`（水平重叠 ≥55%）——
            // 那是「同一列内上下接续」的判据，与 **columnPair 的前提（横向分开）
            // 自相矛盾**：并排的列按定义就没有水平重叠，所以真竖排的两列永远合不起来。
            // 实测：两个窄列并排时 `xOverlap=-10, minW=40` → 该条件恒假（回归测试抓到）。
            //
            // 并排成列的判据改为：纵向确实并排（垂直重叠）+ 水平相邻（间隔不超过一个字高量级）。
            val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
            val gapX = max(0f, max(a.left, b.left) - min(a.right, b.right))
            overlapY >= minH * MIN_OVERLAP_RATIO &&
                gapX <= maxH * INLINE_GAP_RATIO
        } else {
            // 横排：按行左右相邻，要求垂直重叠、垂直中心（基线）接近
            val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
            val centerYDist = abs(a.centerY() - b.centerY())
            val gapX = max(0f, max(a.left, b.left) - min(a.right, b.right))
            val sameRow = overlapY >= minH * MIN_OVERLAP_RATIO &&
                centerYDist <= maxH * BASELINE_DIST_RATIO &&
                gapX <= maxH * INLINE_GAP_RATIO
            if (sameRow) return true
            // 倾斜行的楼梯式碎片：基线随行斜率逐级偏移，垂直重叠可能很小甚至为负，
            // 但只要高度一致、中心连线斜率落在合理倾斜角内、水平间隔合理，仍视为同一行。
            val dx = abs(a.centerX() - b.centerX())
            val dy = abs(a.centerY() - b.centerY())
            val slope = if (dx <= 1f) 0f else dy / dx
            // 2026-08-27 收紧：倾斜楼梯碎片必须高度一致，防止不同字号/不同行误合并。
            val heightConsistent = max(hA, hB) / min(hA, hB) <= SLANT_HEIGHT_RATIO_LIMIT
            val slanted = heightConsistent &&
                slope in SLANT_SLOPE_MIN..SLANT_SLOPE_MAX &&
                gapX <= maxH * SLANT_INLINE_GAP_RATIO &&
                overlapY >= -maxH * SLANT_NEG_OVERLAP_LIMIT
            slanted
        }
    }

    private fun mergeIntoParagraphs(
        lines: List<List<TextBlock>>,
        imageWidth: Int,
        imageHeight: Int,
        seams: List<Float>
    ): List<List<TextBlock>> {
        if (lines.size <= 1) return lines
        val lineBlocks = lines.map { mergeGroupToBlock(it, -1, imageWidth, imageHeight) }
        val groups = mutableListOf<MutableList<TextBlock>>()
        for (block in lineBlocks) {
            // 贴图像上/下边或拼接图内部切缝的行很可能是被切开的半行（2026-11-01）：
            // 不并进上一段，留给接缝配对逻辑单独处理；否则这一行会被算进本页译文，
            // 下一张图又认领一次 → 接缝处重复/漏翻。纯几何，不增加 OCR 次数。
            if (isEdgeCutLine(block, imageHeight, seams)) {
                groups += mutableListOf(block)
                continue
            }
            var placed = false
            for (group in groups) {
                // 已单独成组的贴边行不能再吸收普通行。
                if (group.any { isEdgeCutLine(it, imageHeight, seams) }) continue
                if (group.any {
                        shouldJoinParagraph(it, block) && !crossesSeam(it, block, seams)
                    }
                ) {
                    group += block
                    placed = true
                    break
                }
            }
            if (!placed) {
                groups += mutableListOf(block)
            }
        }
        // 把代表行的小块再展开回原始碎片，避免行边界信息丢失
        val lineToOriginals = lines.mapIndexed { index, members -> lineBlocks[index] to members }.toMap()
        return groups.map { group ->
            group.flatMap { lineToOriginals[it] ?: listOf(it) }
        }
    }

    /**
     * 这一行是不是「被图像上/下边或拼接图内部切缝切开的半行」。
     *
     * 图像边：容差 = max(2px, 6% 行高)，上限 4px。
     * 内部切缝：跨线、或框的上/下沿贴线（在容差内）都算 —— 完整行离缝几个像素就不算。
     */
    private fun isEdgeCutLine(block: TextBlock, imageHeight: Int, seams: List<Float>): Boolean {
        if (imageHeight <= 0) return false
        val tolerance = edgeCutTolerance(block)
        if (block.top <= tolerance || block.bottom >= imageHeight - tolerance) return true
        return seams.any { seam ->
            val crosses = block.top < seam && block.bottom > seam
            val touchesBottom = kotlin.math.abs(block.bottom - seam) <= tolerance
            val touchesTop = kotlin.math.abs(block.top - seam) <= tolerance
            crosses || touchesBottom || touchesTop
        }
    }

    /** 两块是否分处切缝两侧：段落合并必须断开，否则跨缝两句会被并成一段。 */
    private fun crossesSeam(a: TextBlock, b: TextBlock, seams: List<Float>): Boolean {
        if (seams.isEmpty()) return false
        val aCenter = (a.top + a.bottom) / 2f
        val bCenter = (b.top + b.bottom) / 2f
        return seams.any { seam -> (aCenter < seam) != (bCenter < seam) }
    }

    private fun edgeCutTolerance(block: TextBlock): Float =
        max(2f, min(EDGE_CUT_MAX_TOLERANCE_PX, block.heightPx() * EDGE_CUT_LINE_HEIGHT_RATIO))

    private fun shouldJoinParagraph(a: TextBlock, b: TextBlock): Boolean {
        val aVertical = isVerticalBlock(a)
        val bVertical = isVerticalBlock(b)
        // 同 [shouldJoinSameLine]：这一对到底走「竖排列之间」还是「横排行之间」，
        // 由**排布关系**决定，而不是由两个块各自的宽高比决定。
        val columnPair = looksLikeColumnPair(a, b)
        if (!columnPair && aVertical != bVertical) return false

        val hA = a.heightPx()
        val hB = b.heightPx()
        val wA = a.widthPx()
        val wB = b.widthPx()
        val avgH = (hA + hB) / 2f
        val minW = min(wA, wB)
        val overlapX = min(a.right, b.right) - max(a.left, b.left)
        val hGap = max(0f, max(a.left, b.left) - min(a.right, b.right))
        val vGap = max(0f, max(a.top, b.top) - min(a.bottom, b.bottom))
        val centerDist = hypot(
            (a.centerX() - b.centerX()).toDouble(),
            (a.centerY() - b.centerY()).toDouble()
        ).toFloat()

        // 2026-08-27 收紧：段落合并首先要求主轴中心距不超过严格阈值，防止跨列/跨气泡误合并。
        // 横排看垂直中心距，竖排看水平中心距。
        val axisCenterDist = if (columnPair) abs(a.centerX() - b.centerX()) else abs(a.centerY() - b.centerY())
        if (axisCenterDist > avgH * PARAGRAPH_MAX_AXIS_DIST_RATIO) return false

        return if (columnPair) {
            // 并排的列之间：水平相邻（间隔小）+ 纵向并排。
            // 同 [shouldJoinSameLine]：**不要求水平重叠** —— 并排的列按定义就没有重叠，
            // 旧条件 `overlapX >= minW * PARAGRAPH_OVERLAP_RATIO` 会让它们永不合并。
            val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
            hGap <= avgH * PARAGRAPH_INLINE_GAP_RATIO &&
                overlapY >= min(hA, hB) * PARAGRAPH_OVERLAP_RATIO
        } else {
            // 横排行之间：要求同一列有实质重叠，或短行居中缩进对齐（两条都满足才算）
            val columnAligned = overlapX >= minW * PARAGRAPH_OVERLAP_RATIO
            val centeredIndent = hGap <= minW * PARAGRAPH_ALIGN_GAP_RATIO &&
                centerDist <= avgH * PARAGRAPH_CENTER_DIST_RATIO
            vGap <= avgH * PARAGRAPH_LINE_GAP_RATIO && (columnAligned || centeredIndent)
        }
    }

    private fun mergeGroupToBlock(group: List<TextBlock>, id: Int, imageWidth: Int, imageHeight: Int): TextBlock {
        val sorted = group.sortedWith(compareBy<TextBlock> { it.top }.thenBy { it.left })
        // 倾角一致的多框合并组：留下一个「最小外接矩形」四边形，斜排段才不会在合并后丢掉倾角。
        val mergedTiltQuad = mergedTiltQuadOf(sorted)
        val left = sorted.minOf { it.left }.coerceIn(0f, imageWidth.toFloat())
        val top = sorted.minOf { it.top }.coerceIn(0f, imageHeight.toFloat())
        val right = sorted.maxOf { it.right }.coerceIn(left + 1f, imageWidth.toFloat())
        val bottom = sorted.maxOf { it.bottom }.coerceIn(top + 1f, imageHeight.toFloat())
        // ⚠️ 这里决定**原文的拼接顺序**，也是最容易静默搞坏输出的地方（2026-09-30）。
        //
        // 原来只看 `isVerticalBlock(sorted.first())` —— 一个**很弱的宽高比**。
        // 横排三行文本合成的大框满足 `height >= width * 1.15`，于是被判成竖排，
        // 接着按 **centerX 降序、无分隔符** 拼接：
        //     「그 용을 사냥하는 기술을 / 가르칠 수 있는 유일한 NPC가 / 눈 앞의 여자야이라고 했다」
        // 就变成了「...기술을...NPC가...여자야」按列错乱的形式，**翻译前原文就已经坏了**。
        //
        // 现在要求「组内确实构成并排的列」才按竖排拼接 —— 用排布关系（横向几乎不重叠、
        // 纵向高度重叠）判断，与语言无关：韩文竖排、日文竖排都会正确识别。
        val vertical = groupIsVerticalColumns(sorted)
        // 行分组是**行数与逐行框的共同来源**（2026-11-21）：两者必须同源，否则下游
        // 「块高 ÷ 行数」（字号兜底）与「行框中位数」（字号主口径）会互相矛盾。
        val rows = if (vertical) emptyList() else groupByRows(sorted)
        // 行数随块带出（2026-10-03）：合并后的文本用空格连接、**没有换行符**，
        // 下游（planner / orchestrator）要算「行高 = 框高 ÷ 行数」就只能靠这个字段，
        // 否则行高会退化成整块高度 → 合并阈值放大数倍（两个独立气泡并成一句的真机事故）。
        // 竖排按 1 行处理，与 `BubbleFirstRegionPlanner` 的 `sourceLineCount = 1` 同口径。
        val lineCount = if (vertical) 1 else rows.size
        val text = if (vertical) {
            sorted.sortedWith(compareByDescending<TextBlock> { it.centerX() }.thenBy { it.top })
                .joinToString("") { it.text.trim() }
        } else {
            // 同行用空格连接，跨行（段内）也用空格连接成完整句子。
            // 之前用 \n 连接跨行会把换行符带进 originalText，导致译文也残留 \n
            // （如「超越……留下深刻印象\n以至于」），翻译与显示都很怪；
            // 译文排版交给渲染侧按气泡宽度自动换行。
            rows.joinToString(" ") { row ->
                row.sortedBy { it.left }.joinToString(" ") { it.text.trim() }
            }
        }.trim()
        return TextBlock(
            id = id,
            text = text,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            confidence = sorted.maxOf { it.confidence },
            // 四边形：单框直接透传；**倾角一致的多框**给出「最小外接矩形」+ 公共倾角
            // （2026-10-14 修，见 [mergedTiltQuadOf] 的注释）；其余一律 null（保持轴对齐）。
            // 注意 `TextBlock` 没有 rotationDeg 字段：倾角由消费端从四边形本身算
            // （`TextQuadGeometry.rotationDeg`），所以这里只要把四边形留下就够了。
            polygon = mergedTiltQuad ?: group.singleOrNull()?.polygon,
            lineCount = lineCount,
            lineBoxes = rowLineBoxes(rows, imageWidth, imageHeight)
        )
    }

    /**
     * 合并组的**逐行框**（图片像素，`[left, top, right, bottom]`，自上而下）。
     *
     * ## 为什么 Paddle 也必须带出（2026-11-21，用户「paddle 这个排版」）
     *
     * 在此之前只有 ML Kit 有 `lineBoxes`（`Text.Line.boundingBox`），Paddle 合并块只有
     * `lineCount` —— 下游只能用「块框高 ÷ 行数」当原文单行字高。可那个高度里**含行距**：
     * 3 行块 `(2×行距 + 字高) ÷ 3`，行距越大偏得越多。真机实测的后果是译文比原文大
     * 约 1/4（同一气泡原文字号 ~22px、译文 27.7px），整块变高顶到气泡上沿；行距测不到
     * 也退回渲染层默认值，断行更没有「原文每行多宽」可用。
     *
     * 逐行框给出后，下游四件事同时回到与 ML Kit 同一口径：
     * 1. 行高中位数 → 译文字号基线（不再含行距）；
     * 2. 行框中心距 ÷ 行高 → `line_spacing_ratio`（原文行距）；
     * 3. 行框宽比例 → 均衡断行（`source_line_widths`）；
     * 4. 逐行倾角/透视（`estimateLineTiltQuadPx`）—— 合并块丢了四边形时仍有一条路。
     *
     * 口径与 ML Kit 的「逐行 boundingBox」一致：**同一行的多个碎片取并集**。
     * 单行合并块也产出一条行框（= 块框，见 [withSelfLineBox]）—— 必须**每个**块都有行框：
     * 气泡常常由多个单行块拼成（每行一个 quad），缺了它们就等于「气泡没有行框」，
     * 下游又退回「块框高 ÷ 行数」（含行距 → 字号偏大 1/4~1/3，模拟器实测）。
     *
     * 竖排不产出（列方向由 `lineCount = 1` 的老路径处理）。
     */
    private fun rowLineBoxes(
        rows: List<List<TextBlock>>,
        imageWidth: Int,
        imageHeight: Int
    ): List<FloatArray>? {
        if (rows.isEmpty()) return null
        return rows.map { row ->
            floatArrayOf(
                row.minOf { it.left }.coerceIn(0f, imageWidth.toFloat()),
                row.minOf { it.top }.coerceIn(0f, imageHeight.toFloat()),
                row.maxOf { it.right }.coerceIn(0f, imageWidth.toFloat()),
                row.maxOf { it.bottom }.coerceIn(0f, imageHeight.toFloat())
            )
        }
    }

    /**
     * 单块（`blocks.size <= 1`）也补一条行框 = 自己的框（2026-11-21）。
     *
     * 为什么必须补：Paddle 常把**每一行**识别成一个独立 quad，气泡是「多个单行块」拼出来的；
     * 如果只给多行合并块补行框，这类气泡（绝大多数）仍然拿不到行框，字号继续按
     * 「块框 ÷ 行数」算 —— 行距被算进字高，译文比原文大 1/4~1/3。
     *
     * 三个条件（任一不满足就保持老路径，宁可不给也不要给错）：
     * 1. 块自带四边形（Paddle 紧贴字形的检测框；远程 OCR 没有，块框偏松）；
     * 2. 不是单列竖排（竖排的「行」是列，口径不同）；
     * 3. 还没有行框（避免覆盖上游给的）。
     */
    private fun withSelfLineBox(block: TextBlock): TextBlock {
        if (block.lineBoxes != null) return block
        if (block.polygon == null) return block
        if (TextLineGeometry.isVerticalColumn(block)) return block
        return block.copy(
            lineBoxes = listOf(floatArrayOf(block.left, block.top, block.right, block.bottom))
        )
    }

    /**
     * 合并组的**共同倾角**（像素空间）：组内每个框都带四边形、倾角都在
     * [MIN_MERGED_TILT_DEG]..[MAX_MERGED_TILT_DEG] 内、且互相相差不超过
     * [MERGED_TILT_SPREAD_DEG] 时，返回「所有框顶点绕公共角转正后的外接矩形」与那个角。
     *
     * 为什么要它（2026-10-14 真机，47 话报纸页）：斜排的报纸标题被合并成一块后，
     * 原来只保留「单框」的四边形（`group.singleOrNull()?.polygon`，理由见 2026-09-29 的注释），
     * 于是 `polygon`/`rotationDeg` 双双为 null → 渲染层拿不到倾角，把 12° 斜排的标题按
     * **水平大块**画出来（盖板 = 整条接缝带 97.5% × 93.4%，横着盖住原图，用户截图就是这个）。
     *
     * ⚠️ 2026-11-22 **回退**了当天上午试过的「倾角渐变(8~14°)拼透视梯形」分支——
     * 用户当晚反馈「好多地方都被误认为是有倾斜，图上又没有倾斜」：Paddle 对**水平文字**
     * 的检测框自带 ±2~5° 角度噪声，两行的噪声差落进 8~14° 是常事，该分支让水平块
     * 也拿到斜四边形。参考项目（BallonsTranslator / manga-image-translator）对倾斜一律
     * **单角度 + 3° 死区**、不做逐行透视；透视梯形只留给宿主的墨迹行带路径
     * （`estimateLineTiltQuadPx`，有块级投影角 + 基线角 + 3° 死区三道闸）。
     *
     * 反向的顾虑（原来保留单框口径的理由）依然成立：**倾角不一致**时（例如横排一行 +
     * 误并进来的斜排一行）不能拿其中一个框的角度歪掉整块 —— 这种情况返回 null，
     * 让下游退回轴对齐。竖排（|倾角| ≥ 60°）也返回 null：那是书写方向，由竖排链路处理。
     */
    private fun mergedTiltQuadOf(blocks: List<TextBlock>): List<QuadPoint>? {
        if (blocks.size < 2) return null
        val polygons = ArrayList<List<QuadPoint>>(blocks.size)
        for (block in blocks) {
            val polygon = block.polygon ?: return null
            if (polygon.size != 4) return null
            polygons += polygon
        }
        val angles = polygons.map { polygon ->
            PaddleQuadGeometry.rotationDeg(polygon.map { PaddleQuadGeometry.Point(it.x, it.y) })
        }
        if (angles.any { !it.isFinite() || abs(it) < MIN_MERGED_TILT_DEG || abs(it) > MAX_MERGED_TILT_DEG }) {
            return null
        }
        val median = angles.sorted()[angles.size / 2]
        if (angles.any { abs(it - median) > MERGED_TILT_SPREAD_DEG }) return null
        return rotatedBoundsQuad(polygons.flatten(), median)
    }

    /** 把一组顶点绕原点转 `-angleDeg` 后取 AABB、再转回去 —— 即该组的「最小外接矩形」。 */
    private fun rotatedBoundsQuad(points: List<QuadPoint>, angleDeg: Float): List<QuadPoint> {
        val toRectified = Math.toRadians(-angleDeg.toDouble())
        val cosA = kotlin.math.cos(toRectified)
        val sinA = kotlin.math.sin(toRectified)
        val rectified = points.map { point ->
            QuadPoint(
                (point.x * cosA - point.y * sinA).toFloat(),
                (point.x * sinA + point.y * cosA).toFloat()
            )
        }
        val left = rectified.minOf { it.x }
        val top = rectified.minOf { it.y }
        val right = rectified.maxOf { it.x }
        val bottom = rectified.maxOf { it.y }
        val back = Math.toRadians(angleDeg.toDouble())
        val cosB = kotlin.math.cos(back)
        val sinB = kotlin.math.sin(back)
        return listOf(
            QuadPoint(left, top), QuadPoint(right, top),
            QuadPoint(right, bottom), QuadPoint(left, bottom)
        ).map { point ->
            QuadPoint(
                (point.x * cosB - point.y * sinB).toFloat(),
                (point.x * sinB + point.y * cosB).toFloat()
            )
        }
    }

    /**
     * 把已经按行分好的块再按垂直位置分成行，避免把不同行硬用空格连起来。
     */
    private fun groupByRows(blocks: List<TextBlock>): List<List<TextBlock>> {
        if (blocks.isEmpty()) return emptyList()
        val sorted = blocks.sortedBy { it.top }
        val rows = mutableListOf<MutableList<TextBlock>>()
        for (block in sorted) {
            val placedRow = rows.firstOrNull { row ->
                row.any { abs(it.centerY() - block.centerY()) <= max(it.heightPx(), block.heightPx()) * ROW_SPLIT_CENTER_RATIO }
            }
            if (placedRow != null) {
                placedRow += block
            } else {
                rows += mutableListOf(block)
            }
        }
        return rows
    }

    /**
     * 单个块是否「**高瘦的窄列**」。
     *
     * 仅按宽高比判断方向；短词（如韩文助词）在横排里也经常是 1~2 个字，
     * 若按字数误判为竖排会导致同行碎片无法合并。
     *
     * ⚠️ 阈值 `1.15 → 2.0`（2026-09-30）：1.15 太松，横排三行的大框就能满足，
     * 而**只有这个函数**在过去决定了原文拼接顺序（见 [mergeGroupToBlock]），
     * 误判的代价是整段原文错乱。真竖排一列通常 ≥ 2.0。
     *
     * 该函数现在只作为**辅助信号**；方向的主判据是 [looksLikeColumnPair] /
     * [groupIsVerticalColumns] 的排布关系。
     */
    private fun isVerticalBlock(block: TextBlock): Boolean {
        return block.heightPx() >= block.widthPx() * VERTICAL_BLOCK_MIN_ASPECT
    }

    /**
     * 这一对块是否构成「**并排的竖列**」—— 用于选择竖排语义（按列）还是横排语义（按行）。
     *
     * 两个条件同时成立：
     * 1. **横向分开**：`xOverlap < minW * COLUMN_X_OVERLAP_MAX`；
     * 2. **合起来竖长**：这一对的外接框 `height >= width * GROUP_VERTICAL_ASPECT`。
     *
     * 第 2 条是关键，它一次性把「同一行的左右碎片」排除掉：
     *
     * | 这一对 | 合起来的框 | 判断 |
     * |---|---|---|
     * | 同一行的两个碎片 | 200×60 | 宽 ≫ 高 → 横排 |
     * | 横排的第 1、2 行 | 500×160 | 宽 > 高 → 横排 |
     * | 真竖排相邻两列 | 90×200 | 高 ≫ 宽 → **竖排** |
     *
     * 只看「有没有横向间隔」不够：真竖排相邻两列可能只隔 10px，而横排同一行的
     * 碎片也可能隔 20px，按间隔分不开（实测会把一行拆成 4 块，回归测试守住这点）。
     *
     * 判据**纯几何、与语言无关** —— 韩文竖排、日文竖排都会被正确识别。
     */
    private fun looksLikeColumnPair(a: TextBlock, b: TextBlock): Boolean {
        val minW = min(a.widthPx(), b.widthPx()).coerceAtLeast(1f)
        val xOverlap = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f)
        if (xOverlap >= minW * COLUMN_X_OVERLAP_MAX) return false
        // 合起来必须竖长 —— 这一条一次性排除「同一行的左右碎片」（它们合起来是宽的）。
        val unionWidth = (max(a.right, b.right) - min(a.left, b.left)).coerceAtLeast(1f)
        val unionHeight = (max(a.bottom, b.bottom) - min(a.top, b.top)).coerceAtLeast(1f)
        return unionHeight >= unionWidth * GROUP_VERTICAL_ASPECT
    }

    /**
     * 这一组块整体是否构成「并排的竖列」。
     *
     * ## 判据：组的整体形状，而不是单个块或单对块
     *
     * 真竖排一列 = 一列字，整体**竖长**：`height >= width * GROUP_VERTICAL_ASPECT`。
     *
     * 为什么不能用「单对块之间有没有间隔」来判：**真竖排相邻两列可能只隔 10px**
     * （单字框之间本来就近），而横排同一行的左右碎片也可能隔 20px —— 两者按间隔
     * 根本分不开（实测：按间隔判会把一行拆成 4 块）。但**组的整体形状**分得很开：
     *
     * | 情形 | 组合框 | 判断 |
     * |---|---|---|
     * | 横排一行碎片 | 440×60 | 宽 ≫ 高 → 横排 |
     * | 横排三行（用户那个 bug） | 500×250 | 宽 > 高 → 横排 |
     * | 竖排两列 | 90×200 | 高 ≫ 宽 → 竖排 |
     *
     * 这个判据是**纯几何、与语言无关**的 —— 韩文竖排、日文竖排都会正确识别，
     * 不靠「按语言关掉竖排」那种会误伤真竖排的做法。
     */
    private fun groupIsVerticalColumns(group: List<TextBlock>): Boolean {
        if (group.size < 2) return false
        val width = (group.maxOf { it.right } - group.minOf { it.left }).coerceAtLeast(1f)
        val height = (group.maxOf { it.bottom } - group.minOf { it.top }).coerceAtLeast(1f)
        return height >= width * GROUP_VERTICAL_ASPECT
    }

    private fun TextBlock.widthPx(): Float = (right - left).coerceAtLeast(1f)
    private fun TextBlock.heightPx(): Float = (bottom - top).coerceAtLeast(1f)
    private fun TextBlock.areaPx(): Float = widthPx() * heightPx()
    private fun TextBlock.centerX(): Float = (left + right) / 2f
    private fun TextBlock.centerY(): Float = (top + bottom) / 2f

    // 阈值全部基于字体高度/宽度比例，参考 translator 的 ocr-lines.js
    // 2026-08-26 收紧：此前段落级过松（中心距可达 2 倍字高、行距 1.3 倍字高），
    // 会把上下相邻的不同气泡/旁白误合并成一个句子。
    // 2026-08-27 再次收紧：用户反馈仍太宽松，减少跨气泡/跨行误合并。
    private const val HEIGHT_RATIO_LIMIT = 1 / 0.72f // 高度差异不超过 ~1.39 倍

    /** 合并组「共同倾角」的生效区间（度，像素空间）：小于它是噪声、大于等于 60° 是竖排书写方向。 */
    private const val MIN_MERGED_TILT_DEG = 2f
    private const val MAX_MERGED_TILT_DEG = 60f

    /** 组内各框倾角互相允许的最大偏差（度）：超过就认为不是同一段斜排，退回轴对齐。 */
    private const val MERGED_TILT_SPREAD_DEG = 8f

    /**
     * 单块判竖排的最小高宽比（真竖排一列通常 ≥ 2.0）。
     *
     * 2026-09-30：`1.15 → 2.0`。1.15 太松 —— 横排三行合成的大框就能满足，
     * 而本函数过去**独自决定**了原文拼接顺序，误判代价是整段原文错乱。
     */
    private const val VERTICAL_BLOCK_MIN_ASPECT = 2.0f

    /**
     * 一组块判为「竖排」的最小整体高宽比。
     *
     * 取 1.15：真竖排一列的高宽比通常很大（一列字），而横排多行即使行数多、
     * 组合框也偏宽（三行横排约 2:1 宽）。1.15 留出检测框抖动余量，
     * 同时不会把「两行且第二行很短」的横排误判成竖排。
     */
    private const val GROUP_VERTICAL_ASPECT = 1.15f

    /**
     * 「横向分开」判据：一对块的横向重叠不得超过较窄块的这个比例。
     *
     * 只用于**选择语义**（见 [looksLikeColumnPair]），不用于判定整组方向。
     */
    private const val COLUMN_X_OVERLAP_MAX = 0.25f

    /**
     * 「并排成列」判据：一对块的纵向重叠至少达到较矮块的这个比例。
     *
     * 用于 [shouldJoinSameLine] / [shouldJoinParagraph] 选择「按列」还是「按行」的语义。
     */
    private const val COLUMN_Y_OVERLAP_MIN = 0.5f

    private const val MIN_OVERLAP_RATIO = 0.55f
    private const val BASELINE_DIST_RATIO = 0.24f
    private const val CENTER_DIST_RATIO = 0.24f
    private const val INLINE_GAP_RATIO = 0.65f

    private const val PARAGRAPH_LINE_GAP_RATIO = 0.65f // 行间距不超过 0.65 倍字高
    private const val PARAGRAPH_INLINE_GAP_RATIO = 0.65f
    private const val PARAGRAPH_OVERLAP_RATIO = 0.45f
    private const val PARAGRAPH_ALIGN_GAP_RATIO = 0.22f
    private const val PARAGRAPH_CENTER_DIST_RATIO = 0.85f
    private const val PARAGRAPH_MAX_AXIS_DIST_RATIO = 1.5f // 段落合并前主轴中心距上限（横排看 Y、竖排看 X）
    private const val ROW_SPLIT_CENTER_RATIO = 0.30f

    /** 贴边半行判据：行高比例与最大容差（像素）。 */
    private const val EDGE_CUT_LINE_HEIGHT_RATIO = 0.06f
    private const val EDGE_CUT_MAX_TOLERANCE_PX = 4f

    // 倾斜行楼梯碎片合并：中心连线斜率范围（tan，约 2°~19°）
    private const val SLANT_SLOPE_MIN = 0.03f
    private const val SLANT_SLOPE_MAX = 0.35f
    private const val SLANT_INLINE_GAP_RATIO = 0.70f
    private const val SLANT_NEG_OVERLAP_LIMIT = 0.15f
    private const val SLANT_HEIGHT_RATIO_LIMIT = 1 / 0.80f // 倾斜碎片高度差异不超过 1.25 倍
}

