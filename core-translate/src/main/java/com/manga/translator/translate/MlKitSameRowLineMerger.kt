package com.manga.translator.translate

import kotlin.math.max
import kotlin.math.min

/**
 * ML Kit 块内「同一视觉行被拆成多个 lineBox」的归并（2026-11-20，issue② 终修的源头层）。
 *
 * 现场：爆炸泡（정화.）被切片接缝横切，拼接图里字形完整但带着一条水平缝合痕迹，
 * ML Kit 把这一行报成 **两个 lineBox**（`정` / `화.`，y 范围几乎完全重叠）→
 * 块的 lineCount=2、text 带 `\n` → 下游所有「守原文行数」的逻辑都开始守一个
 * 不存在的第 2 行，短译文被格式化 DP 拆成「净 / 化。」。
 *
 * 判据（逐对相邻 lineBox，全部满足才归并成同一行）：
 * 1. **纵向重叠 ≥ 较小高度的 50%** —— 真正的上下两行绝不重叠；
 * 2. 横向间隙 ≤ 平均行高 × [MAX_HORIZONTAL_GAP_LINE_RATIO] —— 同一行被痕迹
 *    剪开的两个片段是紧挨着的；隔着大空白的两个独立词不归并。
 *
 * 归并后的行文本按 x 序拼接（间隙 ≤ 0.3×行高直接连字，否则补空格）；
 * 行框取并集；行数 = 归并后的行数。文本行数与 lineBoxes 数对不上时整块跳过
 * （绝不猜文本）。
 *
 * 纯函数、无 Android 依赖，可 JVM 单测。
 */
internal object MlKitSameRowLineMerger {

    /** 同一行判定：纵向重叠 ≥ 较小行高的这个比例。 */
    const val SAME_ROW_OVERLAP_RATIO = 0.5f

    /** 同一行片段的横向间隙上限（× 行高）。 */
    const val MAX_HORIZONTAL_GAP_LINE_RATIO = 1.2f

    /** 拼接时补空格的间隙下限（× 行高）：再大就是两个词了。 */
    const val SPACE_GAP_LINE_RATIO = 0.3f

    fun merge(blocks: List<TextBlock>): List<TextBlock> {
        var changed = false
        val merged = blocks.map { block ->
            val result = mergeBlock(block)
            if (result != null) {
                changed = true
                result
            } else {
                block
            }
        }
        return if (changed) merged else blocks
    }

    /** 返回 null = 该块没有同片段行，保持原样。 */
    private fun mergeBlock(block: TextBlock): TextBlock? {
        val boxes = block.lineBoxes ?: return null
        if (boxes.size < 2) return null
        val lineTexts = block.text.split('\n')
        if (lineTexts.size != boxes.size) return null

        // 行下标按 top、left 排序后做邻接归并（同片段行在列表里 y 相同、按 x 相邻）。
        val order = boxes.indices.sortedWith(compareBy({ boxes[it][1] }, { boxes[it][0] }))
        val rows = mutableListOf<MutableList<Int>>(mutableListOf(order[0]))
        for (k in 1 until order.size) {
            val index = order[k]
            val previous = rows.last().last()
            if (isSameRow(boxes[previous], boxes[index])) {
                rows.last().add(index)
            } else {
                rows.add(mutableListOf(index))
            }
        }
        if (rows.all { it.size == 1 }) return null

        val mergedBoxes = rows.map { members ->
            val memberBoxes = members.map { boxes[it] }
            floatArrayOf(
                memberBoxes.minOf { it[0] },
                memberBoxes.minOf { it[1] },
                memberBoxes.maxOf { it[2] },
                memberBoxes.maxOf { it[3] }
            )
        }
        val mergedTexts = rows.map { members ->
            val sorted = members.sortedBy { boxes[it][0] }
            val builder = StringBuilder()
            var previousBox: FloatArray? = null
            for (index in sorted) {
                val text = lineTexts.getOrNull(index)?.trim().orEmpty()
                if (text.isEmpty()) continue
                val box = boxes[index]
                if (previousBox != null) {
                    val gap = box[0] - previousBox[2]
                    val height = min(box[3] - box[1], previousBox[3] - previousBox[1]).coerceAtLeast(1f)
                    if (gap > height * SPACE_GAP_LINE_RATIO) builder.append(' ')
                }
                builder.append(text)
                previousBox = box
            }
            builder.toString()
        }
        return block.copy(
            text = mergedTexts.filter { it.isNotBlank() }.joinToString("\n"),
            lineCount = mergedBoxes.size,
            lineBoxes = mergedBoxes,
            // 同行归并后行集合变了，源块四边形不再对应（2026-11-21）。
            polygon = null
        )
    }

    private fun isSameRow(first: FloatArray, second: FloatArray): Boolean {
        val overlap = min(first[3], second[3]) - max(first[1], second[1])
        if (overlap <= 0f) return false
        val smallerHeight = min(first[3] - first[1], second[3] - second[1]).coerceAtLeast(1f)
        if (overlap < smallerHeight * SAME_ROW_OVERLAP_RATIO) return false
        val gap = max(first[0], second[0]) - min(first[2], second[2])
        val lineHeight = (first[3] - first[1] + second[3] - second[1]) / 2f
        return gap <= lineHeight * MAX_HORIZONTAL_GAP_LINE_RATIO
    }
}
