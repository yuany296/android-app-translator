package com.manga.translator.translate

import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 墨迹行投影倾角估计（2026-11-21，ML Kit 没给四边形时的兜底）。
 *
 * 用「已知倾角的合成文字块」验证：角度还原、水平不转、置信闸、噪声不误判。
 */
class TextSkewEstimatorTest {

    /** 合成文字块：白字（220）黑底（30），3 行「字块」，整体旋转 [thetaDeg] 度。 */
    private fun syntheticText(
        thetaDeg: Float,
        width: Int = 320,
        height: Int = 220
    ): IntArray {
        val pixels = IntArray(width * height) { 30 }
        val theta = Math.toRadians(thetaDeg.toDouble())
        val cosT = cos(theta)
        val sinT = sin(theta)
        val cx = width / 2.0
        val cy = height / 2.0
        val lineTops = listOf(40f, 90f, 140f)
        val glyphHeight = 24
        for (y in 0 until height) {
            for (x in 0 until width) {
                // 反旋转到「未旋转」坐标系判断是否落在字块上。
                val dx = x - cx
                val dy = y - cy
                val sx = dx * cosT + dy * sinT + cx
                val sy = -dx * sinT + dy * cosT + cy
                var inked = false
                for (top in lineTops) {
                    if (sy < top || sy > top + glyphHeight) continue
                    if (sx < 24 || sx > width - 24) continue
                    // 字块留缝（模拟字间空隙），避免整行变成实心条。
                    val cell = ((sx - 24) / 14).toInt()
                    val within = (sx - 24) % 14
                    if (cell % 2 == 0 && within < 10) inked = true
                    break
                }
                if (inked) pixels[y * width + x] = 220
            }
        }
        return pixels
    }

    @Test
    fun `recovers a clockwise tilt`() {
        val estimate = TextSkewEstimator.estimateFromLuma(syntheticText(6f), 320, 220)
        assertTrue("estimate should exist", estimate != null)
        assertTrue("expected ~6 deg, got $estimate", abs(estimate!! - 6f) <= 1.0f)
    }

    @Test
    fun `recovers a counter-clockwise tilt with negative sign`() {
        val estimate = TextSkewEstimator.estimateFromLuma(syntheticText(-8f), 320, 220)
        assertTrue("estimate should exist", estimate != null)
        assertTrue("expected ~-8 deg, got $estimate", abs(estimate!! + 8f) <= 1.0f)
    }

    @Test
    fun `flat text stays flat`() {
        assertNull(TextSkewEstimator.estimateFromLuma(syntheticText(0f), 320, 220))
    }

    @Test
    fun `near-vertical tilt is rejected`() {
        assertNull(TextSkewEstimator.estimateFromLuma(syntheticText(30f), 320, 220))
    }

    @Test
    fun `random noise does not produce an angle`() {
        val random = Random(7)
        val noise = IntArray(320 * 220) { if (random.nextFloat() < 0.12f) 220 else 30 }
        assertNull(TextSkewEstimator.estimateFromLuma(noise, 320, 220))
    }

    @Test
    fun `tiny or malformed input is ignored`() {
        assertNull(TextSkewEstimator.estimateFromLuma(IntArray(10), 2, 5))
        assertNull(TextSkewEstimator.estimateFromLuma(IntArray(0), 0, 0))
    }
}
