package com.manga.translator.app

import com.manga.translator.translate.Bubble
import com.manga.translator.translate.TextBlock
import com.manga.translator.translate.TextLayoutMetrics
import com.manga.translator.translate.TextLineGeometry

/**
 * 「同一气泡的最后一行贴着/越过截图分界」的**气泡级**兜底合并（2026-11-20，issue⑥ 第三轮）。
 *
 * ## 为什么块级合并层拦不住它
 *
 * 用户现场（`혹시 / 입단식은 / 볼 생각 있어?`，紫虚线压在第三行下沿）：OCR 把一个气泡
 * 报成两个块（`혹시 입단식은` + `볼 생각 있어?`），最终变成两个气泡、两份译文、两个字号
 * （「主体 + 底部小段」）。块级合并层（`BubbleFirstRegionPlanner` 的缝屏障 +
 * [SeamSplitLineTail] 例外）只在「两个块进了**同一个分组候选集**」时才生效，而拆分
 * 可以从它看不见的路径存活到气泡列表：
 *
 * 1. **分组归属分家**：块按 `matchScore` 独立匹配气泡区域，主体命中了区域、尾巴那行
 *    没命中（或两者命中了不同区域）→ 分进不同 assignment，两块**从未被两两比较过**；
 *    `mergeOutsideContinuationsIntoBubbles` 只收「以逗号/省略号收尾」的续行，韩文
 *    「입단식은」不满足；
 * 2. **拆散组永不回并**：`MlKitDetachedClusterSplitter` 拆出的碎片带 `splitGroupId`，
 *    `OcrBlockMergeRules` 按设计拒绝把它们合并回去。
 *
 * 所以在**气泡列表**上（翻译/归属之前）再做一道窄口径合并：判据完全复用
 * [SeamSplitLineTail]（单行尾巴 + 上句未完 + 同列 + 同字号 + 挨得近 + 贴缝），
 * 两个真气泡几乎不可能同时满足——尤其「上句没说完 + 下块紧贴分界」这两条。
 *
 * 合并后的气泡 = 一个外框、原文按行拼接、行数相加；translatedText 置空走正常翻译
 * （一份译文、一个字号）；跨缝形态交给归属层的 cross 链路（接缝带盖两半）。
 *
 * 纯几何 + 纯文本，不依赖 android.graphics，可 JVM 单测。
 */
internal object SeamBubbleTailMerger {

    /**
     * 「缝贴着接缝点」的容差（相对尾巴行高，2026-11-20 单测抓到后新增）。
     *
     * [SeamSplitLineTail] 的「贴线」条件（`lower.top − seam ≤ 1 行`）是**单侧**的：
     * 它假设下块在缝下方（条带里）。在气泡列表上做兜底时没有这个前提 —— 缝在很远处、
     * 两个独立气泡上下堆叠（上句没说完 + 下块单行 + 同列同字号）也会全部满足原判据，
     * 正是 2026-10-03「两个气泡台词并成一句」事故的形态。所以这里额外要求：
     * **这条缝必须落在「上块底 − 0.35 行」到「下块底 + 0.35 行」之间** ——
     * 也就是缝贴着/切着这最后一行（用户现场的「贴线未截断」与「截到下一页」两种都覆盖），
     * 缸外的一切不归这条兜底管。
     */
    const val SEAM_ZONE_LINE_RATIO = 0.35f

    /** 一次合并的记录（诊断日志用）。 */
    data class MergedTail(val upperText: String, val lowerText: String)

    data class Result(val bubbles: List<Bubble>, val merged: List<MergedTail>)

    /**
     * @param bubbles 构泡完成后的气泡列表（percent 几何，未翻译）
     * @param canvasWidth 拼接图宽（px）
     * @param canvasHeight 拼接图高（px）
     * @param seamPx 拼接图里本图下边界的 y（px）；≤ 0 = 无分界（单图），不合并
     */
    fun mergeTails(
        bubbles: List<Bubble>,
        canvasWidth: Int,
        canvasHeight: Int,
        seamPx: Float
    ): Result {
        if (bubbles.size < 2 || seamPx <= 0f || canvasWidth <= 0 || canvasHeight <= 0) {
            return Result(bubbles, emptyList())
        }
        val mergedTails = mutableListOf<MergedTail>()
        var current = bubbles
        // 合并一次后框变了，重新扫描；气泡数很小，每轮 O(n²) 可忽略。
        while (true) {
            val outcome = current.indices.firstNotNullOfOrNull { index ->
                mergeOnce(current, index, canvasWidth, canvasHeight, seamPx)
            } ?: break
            mergedTails += outcome.record
            current = outcome.bubbles
        }
        return Result(current, mergedTails)
    }

    private data class MergeOutcome(val bubbles: List<Bubble>, val record: MergedTail)

    /** 尝试以 [upperIndex] 为上块做一次合并；不成返回 null。 */
    private fun mergeOnce(
        bubbles: List<Bubble>,
        upperIndex: Int,
        canvasWidth: Int,
        canvasHeight: Int,
        seamPx: Float
    ): MergeOutcome? {
        val upper = bubbles[upperIndex]
        if (upper.layout.equals("vertical", ignoreCase = true)) return null
        val upperBlock = bubbleToBlock(upper, upperIndex, canvasWidth, canvasHeight)
        // 尾巴必须是**单行**块：多行块是另一个气泡的首段（SeamSplitLineTail 条件 2）。
        fun isTailCandidate(bubble: Bubble): Boolean {
            if (bubble.layout.equals("vertical", ignoreCase = true)) return false
            if (bubble.originalText.indexOf('\n') >= 0) return false
            val block = bubbleToBlock(bubble, 0, canvasWidth, canvasHeight)
            return TextLineGeometry.lineCount(block) <= 1
        }

        for (lowerIndex in bubbles.indices) {
            if (lowerIndex == upperIndex) continue
            val lower = bubbles[lowerIndex]
            if (!isTailCandidate(lower)) continue
            val lowerBlock = bubbleToBlock(lower, lowerIndex, canvasWidth, canvasHeight)
            // 阅读顺序：上块在上（top 更小）；重叠形态交给 SeamSplitLineTail 的间隙/重叠判据。
            if (lowerBlock.top < upperBlock.top) continue
            if (!SeamSplitLineTail.looksLikeSameBubbleTail(upperBlock, lowerBlock, seamPx)) continue
            // 缝必须贴着这个接缝点（见 [SEAM_ZONE_LINE_RATIO]）：这是「这条缝解释了这个拆分」
            // 的唯一证据，没有它两个独立的堆叠气泡会被误并（2026-11-20 单测抓到）。
            val seamGrace = TextLineGeometry.lineHeightPx(lowerBlock).coerceAtLeast(1f) * SEAM_ZONE_LINE_RATIO
            if (seamPx < upperBlock.bottom - seamGrace || seamPx > lowerBlock.bottom + seamGrace) continue
            val merged = mergeBubbles(upper, lower, canvasWidth, canvasHeight)
            val rest = bubbles.filterIndexed { index, _ -> index != upperIndex && index != lowerIndex }
            return MergeOutcome(
                bubbles = rest + merged,
                record = MergedTail(upperText = upper.originalText, lowerText = lower.originalText)
            )
        }
        return null
    }

    /** Bubble（percent）→ 判据用的像素 TextBlock（只要几何 + 文本 + 行数）。 */
    private fun bubbleToBlock(bubble: Bubble, id: Int, canvasWidth: Int, canvasHeight: Int): TextBlock {
        return TextBlock(
            id = id,
            text = bubble.originalText,
            left = bubble.x / 100f * canvasWidth,
            top = bubble.y / 100f * canvasHeight,
            right = (bubble.x + bubble.w) / 100f * canvasWidth,
            bottom = (bubble.y + bubble.h) / 100f * canvasHeight,
            lineCount = bubble.sourceLineCount
        )
    }

    /**
     * 合并上下两块：外框/内容框取并集；原文按行拼接（保住「主体几行 + 尾巴一行」的行结构，
     * 渲染层按它当行数上限）；四边形/倾角只在两块都没有时保留（轴对齐并集框装不下两套
     * 四边形，宁走降级路径也不给错的角度）。
     */
    private fun mergeBubbles(upper: Bubble, lower: Bubble, canvasWidth: Int, canvasHeight: Int): Bubble {
        fun pxToPercentX(value: Float): Float = (value / canvasWidth * 100f).coerceIn(0f, 100f)
        fun pxToPercentY(value: Float): Float = (value / canvasHeight * 100f).coerceIn(0f, 100f)

        val upperOuter = outerBoxPx(upper, canvasWidth, canvasHeight)
        val lowerOuter = outerBoxPx(lower, canvasWidth, canvasHeight)
        val upperContent = contentBoxPx(upper, canvasWidth, canvasHeight)
        val lowerContent = contentBoxPx(lower, canvasWidth, canvasHeight)

        val outer = unionOf(upperOuter, lowerOuter)
        val content = unionOf(upperContent, lowerContent)
        val upperLines = upper.sourceLineCount.coerceAtLeast(1)
        val lowerLines = lower.sourceLineCount.coerceAtLeast(1)
        val bothSolid = upper.bgType.equals("solid", ignoreCase = true) &&
            lower.bgType.equals("solid", ignoreCase = true)
        val lineBoxes = mergeLineBoxes(upper, lower)
        return upper.copy(
            x = pxToPercentX(outer[0]),
            y = pxToPercentY(outer[1]),
            w = pxToPercentX(outer[2]) - pxToPercentX(outer[0]),
            h = pxToPercentY(outer[3]) - pxToPercentY(outer[1]),
            contentX = pxToPercentX(content[0]),
            contentY = pxToPercentY(content[1]),
            contentW = pxToPercentX(content[2]) - pxToPercentX(content[0]),
            contentH = pxToPercentY(content[3]) - pxToPercentY(content[1]),
            bgType = if (bothSolid) "solid" else upper.bgType,
            originalText = upper.originalText.trimEnd() + "\n" + lower.originalText.trim(),
            translatedText = "",
            sourceLineCount = upperLines + lowerLines,
            lineBoxes = lineBoxes,
            polygon = if (upper.polygon == null && lower.polygon == null) upper.polygon else null,
            rotationDeg = if (upper.polygon == null && lower.polygon == null) upper.rotationDeg else null,
            regionId = upper.regionId ?: lower.regionId,
            regionType = upper.regionType ?: lower.regionType,
            confidence = minOf(upper.confidence, lower.confidence)
        )
    }

    private fun outerBoxPx(bubble: Bubble, canvasWidth: Int, canvasHeight: Int): FloatArray = floatArrayOf(
        bubble.x / 100f * canvasWidth,
        bubble.y / 100f * canvasHeight,
        (bubble.x + bubble.w) / 100f * canvasWidth,
        (bubble.y + bubble.h) / 100f * canvasHeight
    )

    private fun contentBoxPx(bubble: Bubble, canvasWidth: Int, canvasHeight: Int): FloatArray = floatArrayOf(
        bubble.contentX / 100f * canvasWidth,
        bubble.contentY / 100f * canvasHeight,
        (bubble.contentX + bubble.contentW) / 100f * canvasWidth,
        (bubble.contentY + bubble.contentH) / 100f * canvasHeight
    )

    private fun unionOf(a: FloatArray, b: FloatArray): FloatArray = floatArrayOf(
        minOf(a[0], b[0]),
        minOf(a[1], b[1]),
        maxOf(a[2], b[2]),
        maxOf(a[3], b[3])
    )

    /** 逐行框都有且行数对得上才合并（按视觉行去重）；否则退回 null（渲染层走「框 ÷ 行数」老路径）。 */
    private fun mergeLineBoxes(upper: Bubble, lower: Bubble): List<FloatArray>? {
        val upperBoxes = upper.lineBoxes ?: return null
        val lowerBoxes = lower.lineBoxes ?: return null
        if (upperBoxes.size != upper.sourceLineCount.coerceAtLeast(1)) return null
        if (lowerBoxes.size != lower.sourceLineCount.coerceAtLeast(1)) return null
        // 接缝重叠区会把同一行报两次：去重后再下发，行数才能和行框条数保持一致。
        val merged = TextLayoutMetrics.dedupeLineBoxes(upperBoxes + lowerBoxes, vertical = false)
        return merged.takeIf { it.size >= 2 }
    }
}
