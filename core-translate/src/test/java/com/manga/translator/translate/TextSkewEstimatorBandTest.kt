package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

/**
 * [TextSkewEstimator.inkRowBands] 单测（2026-11-22，倾斜文本透视梯形的行带重切）。
 *
 * 现场复刻：斜置面板上的多行文字被 OCR 合并成跨行大框，宿主需要在并集窗口里
 * 自己按投影角重新切出「每一条墨迹行带」，取首末两条拼透视梯形。
 */
class TextSkewEstimatorBandTest {

    /** 在 (0, yAtX0) 起画一条 [angleDeg] 倾斜的实心黑带（白底黑墨迹）。 */
    private fun drawBand(
        luma: IntArray,
        width: Int,
        height: Int,
        yAtX0: Int,
        lengthPx: Int,
        thicknessPx: Int,
        angleDeg: Double
    ) {
        val slope = tan(Math.toRadians(angleDeg))
        for (dx in 0 until lengthPx) {
            for (dy in 0 until thicknessPx) {
                val x = dx
                val y = yAtX0 + (dx * slope).toInt() + dy
                if (x in 0 until width && y in 0 until height) luma[y * width + x] = 0
            }
        }
    }

    private fun canvas(): IntArray = IntArray(480 * 360) { 255 }

    @Test
    fun splitsThreeTiltedLinesIntoBands() {
        val luma = canvas()
        drawBand(luma, 480, 360, yAtX0 = 30, lengthPx = 420, thicknessPx = 14, angleDeg = 9.0)
        drawBand(luma, 480, 360, yAtX0 = 150, lengthPx = 420, thicknessPx = 14, angleDeg = 9.0)
        drawBand(luma, 480, 360, yAtX0 = 270, lengthPx = 420, thicknessPx = 14, angleDeg = 9.0)

        val bands = TextSkewEstimator.inkRowBands(luma, 480, 360, angleDeg = 9f)
        assertEquals("三条行带都应被切出来（实际 ${bands.size}）", 3, bands.size)
        // 自上而下
        assertTrue(bands[0].rect[1] < bands[1].rect[1])
        assertTrue(bands[1].rect[1] < bands[2].rect[1])
        // 首带在顶部、末带在底部（倾斜 → 越往右越往下）
        assertTrue("首带 top 应在窗口上部（实际 ${bands[0].rect[1]}）", bands[0].rect[1] < 80)
        assertTrue("末带 bottom 应在窗口下部（实际 ${bands[2].rect[3]}）", bands[2].rect[3] > 280)
        // 每条带的 AABB 高度 = 墨厚 + 倾斜跨度（420×sin9°≈66 + 14×cos9°≈14 ≈ 80）
        for (band in bands) {
            val height = band.rect[3] - band.rect[1]
            assertTrue("行带 AABB 高度应贴近墨厚+倾斜跨度（实际 $height）", height in 55f..110f)
            // ry 区间要覆盖这条带（非退化），供调用方屏蔽相邻行墨迹
            assertTrue("ry 区间应非退化", band.ryHi > band.ryLo)
        }
    }

    @Test
    fun estimatesSkewOfTheSameCanvas() {
        // inkRowBands 依赖块级投影角：同一张图 estimateFromLuma 也应给出 ~9°（重构回归闸）。
        val luma = canvas()
        drawBand(luma, 480, 360, yAtX0 = 30, lengthPx = 420, thicknessPx = 14, angleDeg = 9.0)
        drawBand(luma, 480, 360, yAtX0 = 150, lengthPx = 420, thicknessPx = 14, angleDeg = 9.0)
        drawBand(luma, 480, 360, yAtX0 = 270, lengthPx = 420, thicknessPx = 14, angleDeg = 9.0)
        val skew = TextSkewEstimator.estimateFromLuma(luma, 480, 360)
        assertNotNull(skew)
        assertEquals(9f, skew!!, 1.0f)
    }

    @Test
    fun tooFewInkReturnsNoBands() {
        val luma = canvas()
        // 只有一个小墨点 → 不该分出任何行带
        drawBand(luma, 480, 360, yAtX0 = 100, lengthPx = 12, thicknessPx = 4, angleDeg = 9.0)
        val bands = TextSkewEstimator.inkRowBands(luma, 480, 360, angleDeg = 9f)
        assertTrue("墨迹太少应返回空表（实际 ${bands.size}）", bands.isEmpty())
    }

    @Test
    fun baselineAngleFollowsTheBand() {
        // 2026-11-22（用户「底边应该取底边的角度」）：基线（每列墨迹最低点）是直的，
        // 对字形形状不敏感——投影锐度在真值附近是宽平台，基线拟合才是底边角度的正解。
        val luma = canvas()
        drawBand(luma, 480, 360, yAtX0 = 120, lengthPx = 430, thicknessPx = 12, angleDeg = 8.0)
        val angle = TextSkewEstimator.baselineAngleFromLuma(luma, 480, 360, angleDeg = 8f)
        assertNotNull("有墨迹的行带应能拟合出基线角", angle)
        assertEquals("基线角应贴近带的方向角", 8.0f, angle!!, 0.75f)
    }

    @Test
    fun baselineAngleRejectsSparseInk() {
        val luma = canvas()
        // 一条短墨迹：列覆盖不足 → 不给角度（调用方退回投影口径）
        drawBand(luma, 480, 360, yAtX0 = 150, lengthPx = 30, thicknessPx = 6, angleDeg = 8.0)
        val angle = TextSkewEstimator.baselineAngleFromLuma(luma, 480, 360, angleDeg = 8f)
        assertTrue("稀疏墨迹应返回 null（实际 $angle）", angle == null)
    }
}
