package com.manga.translator.translate

/**
 * ML Kit 段落块跨拼接图内部切缝时的**后处理拆分**（2026-11-01）。
 *
 * ML Kit 返回的是段落级块，一个块可能同时包含切缝上方和下方的两行；这种块交给
 * 气泡归属层后只能整体落到一侧，另一侧的同句又会再翻一遍（接缝重复/漏翻）。
 *
 * 这里不重新 OCR，只利用 ML Kit 自带的 `lineBoxes` 和 `text` 的行结构，把跨缝块
 * 按行中心拆成缝上/缝下两个 `TextBlock`。拆不了就原样保留（绝不猜文本）：
 * - 没有 `lineBoxes`；
 * - `text.lines()` 的行数与 `lineBoxes` 不一致；
 * - 所有行都在同一侧。
 *
 * 纯函数、无 Android 依赖，可 JVM 单测。
 */
internal object MlKitSeamSplitter {

    /**
     * @param blocks ML Kit 原始块（像素坐标，与 [seams] 同一坐标系）
     * @param seams 拼接图内部切缝 y（像素；0/越界由调用方先过滤）
     */
    fun split(blocks: List<TextBlock>, seams: List<Float>): List<TextBlock> {
        if (seams.isEmpty() || blocks.isEmpty()) return blocks
        val sortedSeams = seams.filter { it > 0f }.sorted()
        if (sortedSeams.isEmpty()) return blocks
        return blocks.flatMap { block -> splitBlock(block, sortedSeams) }
    }

    private fun splitBlock(block: TextBlock, seams: List<Float>): List<TextBlock> {
        val lineBoxes = block.lineBoxes ?: return listOf(block)
        if (lineBoxes.any { it.size < 4 }) return listOf(block)
        val textLines = block.text.lines()
        if (lineBoxes.size < 2 || textLines.size != lineBoxes.size) return listOf(block)
        // 只在「落在两行之间空隙里」的缝上拆（2026-11-20 修 issue⑥）：
        // 缝穿过某一个**行框内部**时，说明它切开的是同一行（截图分界恰好压在这行字上，
        // 同一页的内容），拆出来的下半块仍然跨缝 → 归属层照样按 cross 整块认领 →
        // 同一个气泡被拆成「主体 + 底部小段」两块，译文分成两段、字号还不同。
        // 这种缝对本块不产生拆分，整块交给归属层（它会按 cross 处理，只出一份译文）。
        val usableSeams = seams.filterNot { seam ->
            lineBoxes.any { box -> seam > box[1] + SPLIT_EDGE_TOLERANCE_PX && seam < box[3] - SPLIT_EDGE_TOLERANCE_PX }
        }
        if (usableSeams.isEmpty()) return listOf(block)
        // 按「行中心落在第几个缝区间」分组；行本身跨缝时归到下方（与 reading order 一致）。
        val groups = linkedMapOf<Int, MutableList<Int>>()
        lineBoxes.forEachIndexed { index, box ->
            val centerY = (box[1] + box[3]) / 2f
            val segment = usableSeams.count { centerY >= it }
            groups.getOrPut(segment) { mutableListOf() }.add(index)
        }
        if (groups.size <= 1) return listOf(block)
        return groups.values.map { indices ->
            val boxes = indices.map { lineBoxes[it] }
            block.copy(
                text = indices.joinToString("\n") { textLines[it] },
                left = boxes.minOf { it[0] },
                top = boxes.minOf { it[1] },
                right = boxes.maxOf { it[2] },
                bottom = boxes.maxOf { it[3] },
                lineCount = boxes.size,
                lineBoxes = boxes,
                // 拆出来的子块只覆盖部分行，源块四边形不再成立（2026-11-21）。
                polygon = null
            )
        }
    }

    /**
     * 「缝在行框内部」的容差（像素）：ML Kit 的行框是按字形收紧的，分界常常正好压在
     * 行框的下边缘（截图像素与缩放取整都会差几个 px）。容差内的不算「穿过这一行」，
     * 否则真正的行间拆分都会被误判成「同一行」而放弃拆分。
     */
    private const val SPLIT_EDGE_TOLERANCE_PX = 1.5f
}
