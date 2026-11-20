package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 视觉行读序（2026-11-04）。
 *
 * 真机现场（Ridi 韩漫，ML Kit）：同一视觉行里「더 늘겠지.」比「일만」高几个像素，
 * 旧的 `(top, left)` 排序把它排到前面，原文被拼成「더 늘겠지. 일만」。
 */
class ReadingOrderTest {

    @Test
    fun `same visual row orders by left even when tops differ`() {
        val left = block("일만", left = 100f, top = 104f, right = 160f, bottom = 130f)
        val right = block("더 늘겠지.", left = 165f, top = 100f, right = 260f, bottom = 126f)

        val ordered = ReadingOrder.horizontalBlocks(listOf(right, left))

        assertEquals(listOf("일만", "더 늘겠지."), ordered.map { it.text })
    }

    @Test
    fun `lines are ordered top to bottom`() {
        val line2 = block("둘째 줄", left = 100f, top = 160f, right = 250f, bottom = 186f)
        val line1 = block("첫째 줄", left = 100f, top = 100f, right = 260f, bottom = 126f)

        val ordered = ReadingOrder.horizontalBlocks(listOf(line2, line1))

        assertEquals(listOf("첫째 줄", "둘째 줄"), ordered.map { it.text })
    }

    @Test
    fun `tall sfx does not absorb the next line`() {
        // 高拟声词（90px）与相邻行（26px）的容差必须按**较小**行高算，
        // 否则拟声词会把下一行吞进同一行。
        val sfx = block("쾅", left = 300f, top = 90f, right = 390f, bottom = 180f)
        val line1 = block("첫째 줄", left = 80f, top = 110f, right = 260f, bottom = 136f)
        val line2 = block("둘째 줄", left = 80f, top = 150f, right = 260f, bottom = 176f)

        val ordered = ReadingOrder.horizontalBlocks(listOf(sfx, line2, line1))

        assertEquals("둘째 줄", ordered.last().text)
    }

    @Test
    fun `vertical columns go right to left`() {
        val rightColumn = block("右", left = 300f, top = 100f, right = 326f, bottom = 300f)
        val leftColumn = block("左", left = 200f, top = 100f, right = 226f, bottom = 280f)

        val ordered = ReadingOrder.verticalBlocks(listOf(leftColumn, rightColumn))

        assertEquals(listOf("右", "左"), ordered.map { it.text })
    }

    @Test
    fun `single item is returned unchanged`() {
        val only = block("只有一块", left = 10f, top = 20f, right = 110f, bottom = 46f)

        assertEquals(listOf(only), ReadingOrder.horizontalBlocks(listOf(only)))
    }

    private fun block(text: String, left: Float, top: Float, right: Float, bottom: Float) =
        TextBlock(
            id = 0,
            text = text,
            left = left,
            top = top,
            right = right,
            bottom = bottom
        )
}
