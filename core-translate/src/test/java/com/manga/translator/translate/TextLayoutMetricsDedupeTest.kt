package com.manga.translator.translate

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 逐行框按视觉行去重（2026-11-21，Paddle 逐行框接入）。
 *
 * 背景：一个气泡的文字常被切成多块（Paddle 同一行分两段、接缝重叠区把同一行报两次），
 * 各块都带自己的逐行框。摊平后「行框条数」会大于真实行数 → 行高中位数被拉低、
 * 行距比失真；更糟的是行数与行框条数对不上，下游只按其中几条算字号/盖板 → 行尾露原文。
 */
class TextLayoutMetricsDedupeTest {

    @Test
    fun keepsDistinctRowsInReadingOrder() {
        val boxes = listOf(
            box(100f, 200f, 400f, 260f),
            box(100f, 100f, 400f, 160f),
            box(100f, 300f, 400f, 360f)
        )
        val out = TextLayoutMetrics.dedupeLineBoxes(boxes, vertical = false)
        assertEquals(3, out.size)
        // 自上而下
        assertEquals(100f, out[0][1], 0.01f)
        assertEquals(200f, out[1][1], 0.01f)
        assertEquals(300f, out[2][1], 0.01f)
    }

    @Test
    fun unionsFragmentsOnTheSameRow() {
        // 同一行被切成左右两段（中心同高）→ 一条行框，取并集。
        val boxes = listOf(
            box(100f, 100f, 200f, 150f),
            box(210f, 102f, 400f, 152f)
        )
        val out = TextLayoutMetrics.dedupeLineBoxes(boxes, vertical = false)
        assertEquals(1, out.size)
        assertArrayEquals(floatArrayOf(100f, 100f, 400f, 152f), out[0], 0.01f)
    }

    @Test
    fun collapsesDuplicateSeamRows() {
        // 接缝重叠区把同一行报两次（框略有偏移）→ 只算一行，不能把行数翻倍。
        val boxes = listOf(
            box(100f, 100f, 400f, 160f),
            box(104f, 103f, 402f, 162f),
            box(100f, 200f, 400f, 260f)
        )
        val out = TextLayoutMetrics.dedupeLineBoxes(boxes, vertical = false)
        assertEquals(2, out.size)
    }

    @Test
    fun verticalColumnsAreDedupedByColumnWidth() {
        val boxes = listOf(
            box(300f, 100f, 360f, 400f),
            box(100f, 100f, 160f, 400f),
            box(200f, 100f, 260f, 400f)
        )
        val out = TextLayoutMetrics.dedupeLineBoxes(boxes, vertical = true)
        assertEquals(3, out.size)
        // 竖排右 → 左
        assertEquals(300f, out[0][0], 0.01f)
        assertEquals(100f, out[2][0], 0.01f)
    }

    @Test
    fun ignoresDegenerateInput() {
        assertTrue(TextLayoutMetrics.dedupeLineBoxes(emptyList(), vertical = false).isEmpty())
        assertTrue(TextLayoutMetrics.dedupeLineBoxes(listOf(floatArrayOf(1f, 2f)), vertical = false).isEmpty())
    }

    @Test
    fun dedupedCountMatchesLineSpacingMeasurement() {
        // 两行 + 一条重复行：去重后 2 行，行距比按真实行高算（不能因为重复行变得忽大忽小）。
        val boxes = listOf(
            box(100f, 100f, 400f, 150f),
            box(100f, 100f, 400f, 150f),
            box(100f, 165f, 400f, 215f)
        )
        val deduped = TextLayoutMetrics.dedupeLineBoxes(boxes, vertical = false)
        assertEquals(2, deduped.size)
        assertEquals(50f, TextLayoutMetrics.medianLineBoxDimPx(deduped, false), 0.01f)
        assertEquals(1.3f, TextLayoutMetrics.lineSpacingRatio(deduped, false), 0.001f)
    }

    private fun box(left: Float, top: Float, right: Float, bottom: Float) =
        floatArrayOf(left, top, right, bottom)
}
