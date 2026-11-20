package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 原文「行距 ÷ 字高」的测量（2026-11-20 用户「这个行距不是定值吧」）。
 *
 * 渲染层的行距此前是一个写死的 CSS 常量，整本书一个值；这里量的就是「每个气泡
 * 该用多少」的输入。用例直接用模拟器真机上跑出来的几何：4 行气泡的行框并集高
 * 494、行高中位数 121 → 行距 124.3 → 比例 1.03。
 */
class TextLayoutMetricsLineSpacingTest {

    /** [top, bottom] → ML Kit 行框向量（left/top/right/bottom）。 */
    private fun line(top: Float, bottom: Float, left: Float = 0f, right: Float = 100f) =
        floatArrayOf(left, top, right, bottom)

    @Test
    fun measuresPitchOverInkHeight_forFourTightLines() {
        // 真机（云朵旁白，4 行）：行框 0/121/242/363 起，各高 121 → 并集 484…494
        val boxes = listOf(
            line(807f, 928f),
            line(931f, 1052f),
            line(1055f, 1176f),
            line(1180f, 1301f)
        )
        val ratio = TextLayoutMetrics.lineSpacingRatio(boxes, vertical = false)
        // 行距 124.3 / 字高 121 ≈ 1.03
        assertEquals(1.03f, ratio, 0.02f)
    }

    @Test
    fun measuresLooseSpacing_forAiryDialogue() {
        // 另一条对话泡：字高 79、并集 371 → 行距 97.3 → 1.23
        val boxes = (0 until 4).map { line(500f + it * 97.3f, 500f + it * 97.3f + 79f) }
        val ratio = TextLayoutMetrics.lineSpacingRatio(boxes, vertical = false)
        assertEquals(1.23f, ratio, 0.02f)
    }

    @Test
    fun singleLineHasNoPitch_soReturnsZero() {
        assertEquals(0f, TextLayoutMetrics.lineSpacingRatio(listOf(line(10f, 90f)), false), 0f)
    }

    @Test
    fun emptyOrBrokenBoxesReturnZero() {
        assertEquals(0f, TextLayoutMetrics.lineSpacingRatio(emptyList(), false), 0f)
        assertEquals(0f, TextLayoutMetrics.lineSpacingRatio(listOf(floatArrayOf(1f, 2f)), false), 0f)
        // 两行完全重合（其实是同一行被切碎）→ 行距 0 → 当成没量到
        assertEquals(0f, TextLayoutMetrics.lineSpacingRatio(listOf(line(10f, 90f), line(10f, 90f)), false), 0f)
    }

    @Test
    fun absurdRatioIsRejected_notPassedToTheRenderer() {
        // 行框被辉光撑成 10 倍大、行距却没变 → 比例 0.1，宁可用默认行距
        val boxes = listOf(line(0f, 800f), line(100f, 900f))
        assertEquals(0f, TextLayoutMetrics.lineSpacingRatio(boxes, false), 0f)
        // 反向：行距远大于字高（两行其实隔了两行）→ 2.9，同样拒绝
        val far = listOf(line(0f, 50f), line(500f, 550f))
        assertEquals(0f, TextLayoutMetrics.lineSpacingRatio(far, false), 0f)
    }

    @Test
    fun verticalTextMeasuresColumnsRightToLeft() {
        // 竖排：字高 = 列宽 60，列距 = 80（从右往左）→ 1.33
        val boxes = listOf(
            line(0f, 300f, 240f, 300f),
            line(0f, 300f, 160f, 220f),
            line(0f, 300f, 80f, 140f)
        )
        val ratio = TextLayoutMetrics.lineSpacingRatio(boxes, vertical = true)
        assertTrue("竖排比例应在合理区间内，实测 $ratio", ratio > 1.2f && ratio < 1.5f)
    }
}
