package com.manga.translator.app

import com.manga.translator.translate.TextBlock
import com.manga.translator.translate.TextLineGeometry
import kotlin.math.abs

/**
 * 「被页面分界截断的残行」过滤器（2026-11-20，用户反馈原文：
 * 「这个分开的情况好像都是这个最后一句的一点点点点被截断到下一页了。但是下面已经没有文字了。
 * 有时候甚至没有截断，只是底部紧贴边界。」）。
 *
 * ## 现象
 *
 * 一个气泡的最后一行正好落在拼接图的分界上：字的**下半截**被切掉，OCR 把它单独报成
 * 一个很矮的块。于是同一个气泡变成「主体 + 底部小条」两块 —— 用户看到一段大字、一段小字。
 * 更糟的是这个小条里的文字是**半个字**，译文必然是乱码（历史现场的 `o?`）。
 *
 * ## 为什么是「丢掉」而不是「合并」
 *
 * 这个小条不是独立的一行，它是**上面那一行的下半截**。把它并进气泡只会把半个字的
 * 乱码拼到正常句子里（`볼 생각 있어? o?`），所以这里按 [EdgeCutBubbleFilter] 同一套哲学
 * 处理：**不认、不翻、不画**，原文像素原样留着。用户往下滚一屏，那行完整出现时自然会被
 * 正常翻译 —— 这正是「内容不完整就别动它」的既定约定。
 *
 * ## 判据（全部满足才算残行，宁漏不误杀）
 *
 * 1. **单行**：多行块是正经段落，不碰；
 * 2. **矮**：块高 ≤ 本页行高中位数 × [MAX_HEIGHT_RATIO]（0.6）—— 只截了下半截才会这么矮；
 * 3. **贴缝**：块中心离分界 ≤ [SEAM_WINDOW_LINE_RATIO]（1.5）倍行高；
 * 4. **上方有「同一行剩下那部分」**：存在另一块，比它高 ≥ [MIN_NEIGHBOUR_HEIGHT_RATIO] 倍、
 *    在它上方且间隙 ≤ [NEIGHBOUR_GAP_LINE_RATIO] 倍行高、横向重叠 ≥ [MIN_HORIZONTAL_OVERLAP]。
 *
 * 纯几何、无 Android 依赖，可 JVM 单测。
 */
internal object SeamLineSliver {

    /** 残行高度上限（相对本页行高中位数）。 */
    const val MAX_HEIGHT_RATIO = 0.6f

    /** 残行中心与分界的距离上限（相对行高）。 */
    const val SEAM_WINDOW_LINE_RATIO = 1.5f

    /** 上方那块至少要是残行的这么多倍高（否则两块都像残片，不判）。 */
    const val MIN_NEIGHBOUR_HEIGHT_RATIO = 1.4f

    /** 上方那块与残行的间隙上限（相对行高）。 */
    const val NEIGHBOUR_GAP_LINE_RATIO = 1.0f

    /** 上方那块与残行最多允许的重叠（相对行高）：重叠太多说明本就是一块。 */
    const val MAX_NEIGHBOUR_OVERLAP_LINE_RATIO = 0.5f

    /** 上方那块与残行的横向重叠下限（占较窄块的比例）。 */
    const val MIN_HORIZONTAL_OVERLAP = 0.3f

    data class Result(
        val kept: List<TextBlock>,
        val dropped: List<TextBlock>
    )

    /**
     * @param blocks OCR 原始块（像素坐标）
     * @param seamPx 本图下边界（拼接图里的分界 y，像素）。≤ 0 表示没有分界（单图），直接放行。
     */
    fun dropFragments(blocks: List<TextBlock>, seamPx: Float): Result {
        if (blocks.size < 2 || seamPx <= 0f) return Result(blocks, emptyList())
        val medianLine = medianLineHeight(blocks)
        if (medianLine <= 0f) return Result(blocks, emptyList())
        // 按**下标**判：TextBlock 是 data class，两块内容相同时 equals 为真，
        // 按值做差会把「同一段文字的另一块」一起删掉。
        val droppedIndexes = blocks.indices.filter { index ->
            isClippedLine(blocks[index], blocks, seamPx, medianLine)
        }
        if (droppedIndexes.isEmpty()) return Result(blocks, emptyList())
        val droppedSet = droppedIndexes.toSet()
        return Result(
            kept = blocks.filterIndexed { index, _ -> index !in droppedSet },
            dropped = droppedIndexes.map { blocks[it] }
        )
    }

    /** 本页行高中位数（按「块高 ÷ 行数」算，多行块不会把中位数抬高）。 */
    fun medianLineHeight(blocks: List<TextBlock>): Float {
        val heights = blocks.mapNotNull { block ->
            val lines = TextLineGeometry.lineCount(block)
            val height = block.bottom - block.top
            if (height.isFinite() && height > 0f && lines > 0) height / lines else null
        }.sorted()
        if (heights.isEmpty()) return 0f
        return heights[heights.size / 2]
    }

    private fun isClippedLine(
        candidate: TextBlock,
        blocks: List<TextBlock>,
        seamPx: Float,
        medianLine: Float
    ): Boolean {
        if (TextLineGeometry.lineCount(candidate) > 1) return false
        val height = candidate.bottom - candidate.top
        if (height <= 0f || height > medianLine * MAX_HEIGHT_RATIO) return false
        val center = (candidate.top + candidate.bottom) / 2f
        if (abs(center - seamPx) > medianLine * SEAM_WINDOW_LINE_RATIO) return false
        val narrower = (candidate.right - candidate.left).coerceAtLeast(1f)
        return blocks.any { other ->
            if (other === candidate) return@any false
            val otherHeight = other.bottom - other.top
            if (otherHeight < height * MIN_NEIGHBOUR_HEIGHT_RATIO) return@any false
            val gap = candidate.top - other.bottom
            if (gap > medianLine * NEIGHBOUR_GAP_LINE_RATIO) return@any false
            if (-gap > medianLine * MAX_NEIGHBOUR_OVERLAP_LINE_RATIO) return@any false
            val overlap = minOf(other.right, candidate.right) - maxOf(other.left, candidate.left)
            if (overlap <= 0f) return@any false
            val overlapRatio = overlap / minOf(narrower, (other.right - other.left).coerceAtLeast(1f))
            overlapRatio >= MIN_HORIZONTAL_OVERLAP
        }
    }
}
