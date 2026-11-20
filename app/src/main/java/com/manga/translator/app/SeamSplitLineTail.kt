package com.manga.translator.app

import com.manga.translator.translate.TextBlock
import com.manga.translator.translate.TextLineGeometry

/**
 * 「同一气泡的最后一行被截图分界切开」的兜底判据（2026-11-20，用户截图：
 * 「入团仪式 / 你打算去看吗？」与「…就在肖像画里 / 休息着吧。」两段两字号）。
 *
 * 现场（真机 logcat）：
 * - 一个气泡的两行被 OCR 报成**两个块**（`혹시 입단식은` + `볼 생각 있어?`）；
 * - 两块分处拼接图的下切缝两侧 → 分组层 `crossesSeamBoundary` 判定「缝两侧不是同一段」
 *   → 不合并 → 两个气泡、两套字号（用户看到的就是一段大字 + 一段小字）；
 * - 同一页滚动到别的位置（缝落到行间之外）时又能正常合并 —— 所以这个毛病**时有时无**。
 *
 * 缝感知分组本身是对的（两个气泡的台词确实不能并成一句，历史事故）。这里只补一条
 * **很窄的**兜底：下方那块像「同一句的尾巴」才合并。
 *
 * 判据（全部满足才合并，任何一条不满足都维持「缝两侧不合并」）：
 * 1. **句子没说完**：上方块的文本不以句末标点/收尾引号结尾（`。！？.!?…」』`）——
 *    真句尾断开的两个气泡，上面那句通常带着标点；
 * 2. **下方是单行小块**：行数 ≤ 1（多行块是另一个气泡的首段，不碰）；
 * 3. **同列**：水平重叠 ≥ [MIN_HORIZONTAL_OVERLAP]（按较窄块算）；
 * 4. **同字号**：两块单行字高比 ≥ [MIN_LINE_HEIGHT_RATIO]；
 * 5. **贴线**：下方块顶边离缝不超过一行（它本来紧挨着缝）；
 * 6. **挨得近**：两块间隙 ≤ 一倍行高（允许半行高的框重叠，检测框有 pad）。
 *
 * 纯几何 + 纯文本，不依赖 android.graphics，可 JVM 单测。
 */
internal object SeamSplitLineTail {

    /** 水平重叠下限（占较窄块的比例）。 */
    const val MIN_HORIZONTAL_OVERLAP = 0.5f

    /** 两块单行字高比下限。 */
    const val MIN_LINE_HEIGHT_RATIO = 0.75f

    /** 两块间隙上限（相对平均行高）。 */
    const val MAX_GAP_LINE_RATIO = 1.0f

    /** 两块框**重叠**上限（相对平均行高）：切开的行两半框常有几 px 交叠。 */
    const val MAX_VERTICAL_OVERLAP_LINE_RATIO = 0.5f

    /** 下方块顶边离缝的距离上限（相对平均行高）。 */
    const val SEAM_PROXIMITY_LINE_RATIO = 1.0f

    /** 句末标点/收尾引号：出现这些说明这句话已经说完，不该再往下接。 */
    private val SENTENCE_END = setOf(
        '。', '．', '！', '？', '!', '?', '…', '‥', '.',
        '」', '』', '”', '’', ')', '）', '"', '\''
    )

    /**
     * @param upper 缝上方那块（阅读顺序在前）
     * @param lower 缝下方那块
     * @param seamPx 下切缝的 y（像素）
     */
    fun looksLikeSameBubbleTail(
        upper: TextBlock,
        lower: TextBlock,
        seamPx: Float
    ): Boolean {
        // 2. 下方必须是单行小块：多行块是另一个气泡的首段，不能碰。
        if (TextLineGeometry.lineCount(lower) > 1) return false
        if (upper.bottom <= upper.top || lower.bottom <= lower.top) return false
        // 1. 上方那句没说完。
        if (endsSentence(upper.text)) return false

        val upperLineHeight = TextLineGeometry.lineHeightPx(upper)
        val lowerLineHeight = TextLineGeometry.lineHeightPx(lower)
        val average = (upperLineHeight + lowerLineHeight) / 2f
        if (average <= 0f) return false

        // 4. 同字号：两半本是一行字，字高必然接近。
        val smaller = minOf(upperLineHeight, lowerLineHeight)
        val larger = maxOf(upperLineHeight, lowerLineHeight)
        if (smaller / larger < MIN_LINE_HEIGHT_RATIO) return false

        // 3. 同列：同一段话的上下两行，横向必然大量重叠。
        val overlapWidth = minOf(upper.right, lower.right) - maxOf(upper.left, lower.left)
        val narrower = minOf(upper.right - upper.left, lower.right - lower.left)
        if (narrower <= 0f) return false
        if (overlapWidth <= 0f || overlapWidth / narrower < MIN_HORIZONTAL_OVERLAP) return false

        // 6. 挨得近：不能是隔着一段空白的下一个气泡。
        val gap = lower.top - upper.bottom
        if (gap > average * MAX_GAP_LINE_RATIO) return false
        if (-gap > average * MAX_VERTICAL_OVERLAP_LINE_RATIO) return false

        // 5. 贴线：下方块顶边不该离缝太远（太远说明它跟这条缝没关系）。
        if (lower.top - seamPx > average * SEAM_PROXIMITY_LINE_RATIO) return false
        return true
    }

    /** 文本是否以句末标点/收尾引号结尾（忽略尾部空白与零宽字符）。 */
    fun endsSentence(text: String): Boolean {
        val trimmed = text.trimEnd { it.isWhitespace() || it == '\u200B' }
        val last = trimmed.lastOrNull() ?: return false
        return last in SENTENCE_END
    }
}
