package com.manga.translator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 条带内边界空白行查找（2026-11-04）。
 *
 * 真机场景：条带固定高度，切线可能正好切在气泡中间；这一层负责把那一刀挪到
 * 最近的空白行（对齐 SmartStitch 的「不切过气泡」思路）。
 */
class StripEdgeSnapperTest {

    private val width = 8
    private val blank = 0xFFFFFFFF.toInt()
    private val ink = 0xFF000000.toInt()

    /** 生成 [rows] 行：`textRows` 里的行做成黑白交替（模拟文字），其余纯白。 */
    private fun buffer(rows: Int, textRows: Set<Int>): IntArray {
        val pixels = IntArray(width * rows) { blank }
        textRows.forEach { row ->
            for (x in 0 until width) {
                pixels[row * width + x] = if (x % 2 == 0) ink else blank
            }
        }
        return pixels
    }

    @Test
    fun snapsToTheNearestBlankRow() {
        val pixels = buffer(rows = 12, textRows = setOf(5))

        val snapped = StripEdgeSnapper.snap(
            pixels = pixels,
            width = width,
            rowCount = 12,
            firstRow = 0,
            targetRow = 5,
            maxShift = 4
        )

        assertEquals(6, snapped)
        assertTrue(StripEdgeSnapper.isSafeRow(pixels, width, 12, 0, 6))
        assertFalse(StripEdgeSnapper.isSafeRow(pixels, width, 12, 0, 5))
    }

    @Test
    fun prefersTheCloserSide() {
        val pixels = buffer(rows = 12, textRows = setOf(5, 6, 7))

        val snapped = StripEdgeSnapper.snap(
            pixels = pixels,
            width = width,
            rowCount = 12,
            firstRow = 0,
            targetRow = 6,
            maxShift = 4
        )

        // 6 是文字行 → 先看 +1（7 也是文字）→ 再看 -1（5 也是文字）→ +2（8 空白）
        assertEquals(8, snapped)
    }

    @Test
    fun fallsBackToTargetWhenEveryRowHasInk() {
        val pixels = buffer(rows = 6, textRows = (0 until 6).toSet())

        val snapped = StripEdgeSnapper.snap(
            pixels = pixels,
            width = width,
            rowCount = 6,
            firstRow = 0,
            targetRow = 3,
            maxShift = 2
        )

        assertEquals(3, snapped)
    }

    @Test
    fun respectsTheSearchWindow() {
        val pixels = buffer(rows = 12, textRows = setOf(5))

        val snapped = StripEdgeSnapper.snap(
            pixels = pixels,
            width = width,
            rowCount = 12,
            firstRow = 0,
            targetRow = 5,
            maxShift = 1
        )

        // 6 在 ±1 窗口内 → 仍然能挪；限制到 0 就只能回退目标行。
        assertEquals(6, snapped)
        assertEquals(5, StripEdgeSnapper.snap(pixels, width, 12, 0, 5, 0))
    }

    @Test
    fun handlesOffsetFirstRow() {
        // 只把第 10~19 行放进缓冲，firstRow = 10：行号换算不能错。
        val full = buffer(rows = 20, textRows = setOf(12))
        val offset = 10
        val rowCount = 10
        val slice = full.copyOfRange(offset * width, (offset + rowCount) * width)

        val snapped = StripEdgeSnapper.snap(
            pixels = slice,
            width = width,
            rowCount = rowCount,
            firstRow = offset,
            targetRow = 12,
            maxShift = 3
        )

        // 目标 12 是文字行 → 先试 +1（13，空白）。
        assertEquals(13, snapped)
    }
}
