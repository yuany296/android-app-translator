package com.manga.translator.translate

import kotlin.math.abs

/**
 * 视觉行读序（2026-11-04）。
 *
 * ## 为什么
 *
 * 以前块文字按 `(top, left)` 排序。同一视觉行里**字形高度不同**的块 `top` 会差几个像素，
 * 矮的字（`더` / `늘겠지.`）`top` 更小，会被排到同一行里更靠左的块（`일만`）前面。
 * 真机现场（Ridi 韩漫，ML Kit）：原文被拼成
 * `파고들어봐야, 더 늘겠지. 일만`，正确读序是 `파고들어봐야, 내 일만 더 늘겠지.`。
 *
 * ## 做法
 *
 * 先按**视觉行**分组：纵向中心差 ≤ [ROW_TOLERANCE_RATIO] × 较小行高即视为同一行
 * （与行距、字号无关）；行内按 `left`，行间按 `top`。竖排反之：按列分组、
 * 列内按 `top`、列间从右到左。
 *
 * 只依赖 [TextBlock] / [TextElement]（纯几何），可 JVM 单测。
 */
object ReadingOrder {

    /** 同一视觉行的纵向中心容差（× 较小行高）。正常行距约 1.2~1.4 倍行高。 */
    const val ROW_TOLERANCE_RATIO = 0.5f

    /** 同一竖排列的横向中心容差（× 较小列宽）。 */
    const val COLUMN_TOLERANCE_RATIO = 0.5f

    /**
     * 通用矩形：让 [TextBlock]（块级）和 [TextElement]（ML Kit 元素级）共用同一套
     * 读序实现，避免两处逻辑各写一遍后再次分叉。
     */
    data class Rect<T>(
        val value: T,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
        val width: Float get() = (right - left).coerceAtLeast(1f)
        val height: Float get() = (bottom - top).coerceAtLeast(1f)
    }

    fun of(block: TextBlock): Rect<TextBlock> =
        Rect(block, block.left, block.top, block.right, block.bottom)

    fun of(element: TextElement): Rect<TextElement> =
        Rect(element, element.left, element.top, element.right, element.bottom)

    /**
     * 横排视觉行分组：[ROW_TOLERANCE_RATIO] × 较小行高。行内按 `left` 排好、行间按 `top`。
     *
     * 调用方需要「逐行框」时用它（例如重建 ML Kit 元素块的 `lineBoxes`）；
     * 只要读序用 [horizontal] 即可。
     */
    fun <T> horizontalRows(items: List<Rect<T>>): List<List<T>> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedBy { it.centerY }
        val rows = mutableListOf<MutableList<Rect<T>>>()
        for (item in sorted) {
            // 只跟行首（anchor）比较：跟行内最后一个比较会沿行内高低差逐块「漂移」，
            // 最后把下一行也吞进来。
            val anchor = rows.lastOrNull()?.firstOrNull()
            if (anchor != null && sameRow(anchor, item)) {
                rows.last().add(item)
            } else {
                rows.add(mutableListOf(item))
            }
        }
        return rows.map { row -> row.sortedBy { it.left }.map { it.value } }
    }

    /**
     * 横排读序：先按视觉行分组（[ROW_TOLERANCE_RATIO] × 较小行高），行内按 `left`，
     * 行间按 `top`。
     */
    fun <T> horizontal(items: List<Rect<T>>): List<T> = horizontalRows(items).flatten()

    /**
     * 竖排读序：先按视觉列分组（[COLUMN_TOLERANCE_RATIO] × 较小列宽），列内按 `top`，
     * 列间从右到左。
     */
    fun <T> vertical(items: List<Rect<T>>): List<T> {
        if (items.size <= 1) return items.map { it.value }
        val sorted = items.sortedByDescending { it.centerX }
        val columns = mutableListOf<MutableList<Rect<T>>>()
        for (item in sorted) {
            val anchor = columns.lastOrNull()?.firstOrNull()
            val sameColumn = anchor != null &&
                abs(anchor.centerX - item.centerX) <= COLUMN_TOLERANCE_RATIO *
                minOf(anchor.width, item.width)
            if (sameColumn) {
                columns.last().add(item)
            } else {
                columns.add(mutableListOf(item))
            }
        }
        return columns.flatMap { column -> column.sortedBy { it.top }.map { it.value } }
    }

    fun horizontalBlocks(blocks: List<TextBlock>): List<TextBlock> =
        horizontal(blocks.map { of(it) })

    fun verticalBlocks(blocks: List<TextBlock>): List<TextBlock> =
        vertical(blocks.map { of(it) })

    fun horizontalElements(elements: List<TextElement>): List<TextElement> =
        horizontal(elements.map { of(it) })

    private fun <T> sameRow(a: Rect<T>, b: Rect<T>): Boolean =
        abs(a.centerY - b.centerY) <= ROW_TOLERANCE_RATIO * minOf(a.height, b.height)
}
