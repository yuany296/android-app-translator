package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LineBoxInkTightener] 行列投影收紧回归（2026-11-20 修「旁白文字偏左 + 字号偏大」）。
 *
 * v1（OTSU）在发光字旁白上真机 6 个气泡一次都没触发：辉光占大半面积，少数派判成
 * 辉光/背景，收紧框≈原框被 92% 闸拒绝。v2 用取色极性 + 行列投影，以下场景必须成立。
 */
class LineBoxInkTightenerTest {

    private fun makeLuma(
        width: Int,
        height: Int,
        base: Int,
        paint: List<Triple<IntRange, IntRange, Int>>
    ): IntArray {
        val luma = IntArray(width * height) { base }
        for ((xRange, yRange, value) in paint) {
            for (y in yRange) {
                for (x in xRange) {
                    if (x in 0 until width && y in 0 until height) luma[y * width + x] = value
                }
            }
        }
        return luma
    }

    /** 发光旁白行框：左侧暗纹 + 大片辉光都不算字形，边界收进亮字核。 */
    @Test
    fun glowLineTrimsDarkNoiseAndGlow() {
        val width = 300
        val height = 60
        val luma = makeLuma(
            width, height, base = 20,
            paint = listOf(
                Triple(0..49, 0..height - 1, 30),      // 左侧暗纹（把 ML Kit 行框撑到左边）
                Triple(30..250, 5..55, 90),            // 辉光（亮度居中，不得算字形）
                Triple(80..240, 15..45, 240)           // 亮字核
            )
        )
        val bounds = LineBoxInkTightener.tighten(
            luma, width, height, textLuma = 245, bgLuma = 20
        )!!
        assertTrue("left=${bounds[0]}", bounds[0] in 70..84)
        assertTrue("right=${bounds[2]}", bounds[2] in 234..250)
        assertTrue("top=${bounds[1]}", bounds[1] in 8..18)
        assertTrue("bottom=${bounds[3]}", bounds[3] in 40..52)
    }

    /** 黑字白底（普通气泡）：同样收紧到字形，暗字极性不出回归。 */
    @Test
    fun darkTextOnWhiteTrimsToGlyphs() {
        val width = 200
        val height = 40
        val luma = makeLuma(
            width, height, base = 230,
            paint = listOf(Triple(50..150, 10..30, 30))
        )
        val bounds = LineBoxInkTightener.tighten(
            luma, width, height, textLuma = 30, bgLuma = 230
        )!!
        assertTrue("left=${bounds[0]}", bounds[0] in 40..56)
        assertTrue("right=${bounds[2]}", bounds[2] in 145..161)
    }

    /** 边缘散噪（孤列上的几个亮点）投影数不过峰值闸 → 裁掉，不撑边界。 */
    @Test
    fun sparseNoiseColumnIsTrimmed() {
        val width = 260
        val height = 50
        val luma = makeLuma(
            width, height, base = 20,
            paint = listOf(
                Triple(10..10, 0..3, 240),             // 孤列散噪（4 像素）
                Triple(60..200, 8..42, 240)            // 正文
            )
        )
        val bounds = LineBoxInkTightener.tighten(
            luma, width, height, textLuma = 245, bgLuma = 20
        )!!
        assertTrue("left=${bounds[0]}", bounds[0] >= 40)
        assertTrue("left=${bounds[0]}", bounds[0] in 50..66)
    }

    /** 文字与背景亮度接近（对比度不足）→ 判据不可靠，放弃。 */
    @Test
    fun lowContrastGivesUp() {
        val width = 100
        val height = 40
        val luma = IntArray(width * height) { 80 }
        assertNull(
            LineBoxInkTightener.tighten(luma, width, height, textLuma = 100, bgLuma = 80)
        )
    }

    /** 只有一些散亮斑（峰值列不足 / 总量不足 / 收紧面积过小）→ 放弃，不产框。 */
    @Test
    fun specksOnlyGivesUp() {
        val width = 100
        val height = 40
        val luma = makeLuma(
            width, height, base = 20,
            paint = listOf(
                Triple(5..5, 3..4, 240),
                Triple(40..40, 10..11, 240),
                Triple(80..80, 30..31, 240)
            )
        )
        assertNull(
            LineBoxInkTightener.tighten(luma, width, height, textLuma = 245, bgLuma = 20)
        )
    }

    /**
     * 取色对比不足（|240−220| = 20 < 40）但框内分布清楚 → 用局部分布定阈值，仍然收紧。
     *
     * 这是「字号随机」的核心回归：上一版在这里直接放弃，回退 OTSU 又失效，于是辉光行框
     * 原样进入字高中位数，字号被放大 ~1.3 倍；而对比度够的气泡正常 —— 同页两种结果。
     */
    @Test
    fun lowColorContrastFallsBackToLocalDistribution() {
        val width = 300
        val height = 60
        val luma = makeLuma(
            width, height, base = 210,
            paint = listOf(
                Triple(20..280, 4..56, 228),            // 辉光（把取色两色拉近）
                Triple(70..250, 16..44, 250)            // 亮字核（本轮真正的字形）
            )
        )
        val outcome = LineBoxInkTightener.tightenDetailed(
            luma, width, height, textLuma = 240, bgLuma = 220
        )
        assertEquals(LineBoxInkTightener.Reason.OK, outcome.reason)
        val bounds = outcome.bounds!!
        assertTrue("left=${bounds[0]}", bounds[0] in 60..72)
        assertTrue("right=${bounds[2]}", bounds[2] in 248..258)
        assertTrue("top=${bounds[1]}", bounds[1] in 8..18)
        assertTrue("bottom=${bounds[3]}", bounds[3] in 42..52)
    }

    /** 取色对比不足且框内一片平坦（没有字/底两极）→ 放弃，并带出 contrast 原因码。 */
    @Test
    fun flatBoxReportsContrastReason() {
        val width = 100
        val height = 40
        val luma = IntArray(width * height) { 80 }
        val outcome = LineBoxInkTightener.tightenDetailed(
            luma, width, height, textLuma = 100, bgLuma = 80
        )
        assertNull(outcome.bounds)
        assertEquals(LineBoxInkTightener.Reason.NO_CONTRAST, outcome.reason)
    }

    /** 取色两色完全相等（连极性都没有）→ 放弃，不自作主张猜方向。 */
    @Test
    fun equalColorsGiveUpWithoutGuessingPolarity() {
        val width = 120
        val height = 40
        val luma = makeLuma(
            width, height, base = 200,
            paint = listOf(Triple(30..80, 10..30, 250))
        )
        val outcome = LineBoxInkTightener.tightenDetailed(
            luma, width, height, textLuma = 200, bgLuma = 200
        )
        assertNull(outcome.bounds)
        assertEquals(LineBoxInkTightener.Reason.NO_CONTRAST, outcome.reason)
    }
}
