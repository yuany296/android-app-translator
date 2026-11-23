package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File
import kotlin.math.atan2

/**
 * 用真机现场数据（匾额原图的原始 luma 转储，`.verify/orig_luma.bin`，仅本地排查用）
 * 直接跑 [TextSkewEstimator.baselineAngleFromLuma]，钉「设备 9.17° vs 离线 7.75°」的分歧。
 * 数据文件缺失时跳过（CI 环境无该文件）。
 */
class TextSkewBaselineRealDataTest {

    private fun loadLuma(): Triple<IntArray, Int, Int> {
        // Gradle 测试的工作目录 = 模块目录；数据在仓库根的 .verify 下。
        val file = File(".verify/orig_luma.bin").takeIf { it.exists() }
            ?: File("../.verify/orig_luma.bin").takeIf { it.exists() }
        Assume.assumeTrue("本地数据缺失，跳过（不挡 CI）", file != null)
        val bytes = file!!.readBytes()
        val w = ((bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8) or
            ((bytes[2].toInt() and 0xFF) shl 16) or ((bytes[3].toInt() and 0xFF) shl 24))
        val h = ((bytes[4].toInt() and 0xFF) or ((bytes[5].toInt() and 0xFF) shl 8) or
            ((bytes[6].toInt() and 0xFF) shl 16) or ((bytes[7].toInt() and 0xFF) shl 24))
        val luma = IntArray(w * h)
        for (i in 0 until w * h) luma[i] = bytes[8 + i].toInt() and 0xFF
        return Triple(luma, w, h)
    }

    @Test
    fun fullTiltChainOnUserScreenshot() {
        // 用户 2026-11-22 提供的匾额原图（555×616，未翻译）。
        // 三行真值（金墨迹基线拟合/投影，.verify/user_plaque_truth.py）：
        //   line1 ≈ 11.3~11.6°、line2 ≈ 9.5°、line3 ≈ 7.3~8.2°（投影平台 7.25~8.5）。
        // 这条用例钉「块级投影角 → 行带重切 → 首末行基线角 → 透视梯形」整条链在
        // 真实数据上的行为；历史上它暴露过两个 bug：
        //   a) 行带边界误删本行字缘 → 基线 8.05 被测成 9.63（双向掩膜）；
        //   b) 水平文字的行框噪声角差落进 8~14° → 水平块拿到斜四边形（Paddle 分支，已回退）。
        val bin = File(".verify/user_plaque_luma.bin").takeIf { it.exists() }
            ?: File("../.verify/user_plaque_luma.bin").takeIf { it.exists() }
        Assume.assumeTrue("本地数据缺失，跳过（不挡 CI）", bin != null)
        val bytes = bin!!.readBytes()
        fun leInt(i: Int) = (bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8) or
            ((bytes[i + 2].toInt() and 0xFF) shl 16) or ((bytes[i + 3].toInt() and 0xFF) shl 24)
        val w = leInt(0)
        val h = leInt(4)
        val luma = IntArray(w * h) { i -> bytes[8 + i].toInt() and 0xFF }

        // 并集窗口 = 三行文字区（避开页面边缘的亮色噪声：上缘拱门/右缘白墙/下缘斜线）
        val x0 = 50
        val y0 = 140
        val uw = 440 - x0
        val uh = 390 - y0
        val win = IntArray(uw * uh)
        for (y in 0 until uh) {
            for (x in 0 until uw) {
                win[y * uw + x] = luma[(y0 + y) * w + x0 + x]
            }
        }

        val skew = TextSkewEstimator.estimateFromLuma(win, uw, uh)
        assertNotNull("匾额应给出块级投影角", skew)
        assertTrue("块级投影角 ≈9.8°（实际 $skew）", kotlin.math.abs(skew!! - 9.8f) < 1.6f)

        val bands = TextSkewEstimator.inkRowBands(win, uw, uh, angleDeg = skew)
        assertEquals("行带应切出 3 条（实际 ${bands.size}）", 3, bands.size)

        fun bandBaseline(band: TextSkewEstimator.InkBand): Float? {
            val bw = (band.rect[2] - band.rect[0]).toInt() + 1
            val bh = (band.rect[3] - band.rect[1]).toInt() + 1
            val crop = IntArray(bw * bh)
            for (y in 0 until bh) {
                for (x in 0 until bw) {
                    crop[y * bw + x] = win[(band.rect[1].toInt() + y) * uw + band.rect[0].toInt() + x]
                }
            }
            return TextSkewEstimator.baselineAngleFromLuma(crop, bw, bh, skew)
        }
        val firstAngle = bandBaseline(bands.first())
        val lastAngle = bandBaseline(bands.last())
        assertNotNull(firstAngle)
        assertNotNull(lastAngle)
        assertTrue("首行基线角应 ≈11.4°（实际 $firstAngle）", firstAngle!! in 10.2f..12.6f)
        assertTrue(
            "末行基线角应 ≈7.8°（实际 $lastAngle；≥9 说明退回了「邻行混合」的旧行为）",
            lastAngle!! in 6.9f..8.8f
        )

        // 透视梯形：上边贴首行、下边贴末行，且两端都过 3° 死区（isPerspectiveQuad）
        fun rebuild(band: TextSkewEstimator.InkBand, angle: Float): List<QuadPoint> {
            val bw = (band.rect[2] - band.rect[0]).toInt() + 1
            val bh = (band.rect[3] - band.rect[1]).toInt() + 1
            val crop = IntArray(bw * bh)
            for (y in 0 until bh) {
                for (x in 0 until bw) {
                    crop[y * bw + x] = win[(band.rect[1].toInt() + y) * uw + band.rect[0].toInt() + x]
                }
            }
            val rect = TextTiltEstimator.estimateRectFromLuma(crop, bw, bh, minAbsDeg = 0f)
                ?: error("行带最小外接矩形估计失败")
            val cx = (rect.corners[0].x + rect.corners[1].x + rect.corners[2].x + rect.corners[3].x) / 4f
            val cy = (rect.corners[0].y + rect.corners[1].y + rect.corners[2].y + rect.corners[3].y) / 4f
            val longSide = kotlin.math.hypot(rect.corners[1].x - rect.corners[0].x, rect.corners[1].y - rect.corners[0].y)
            val shortSide = kotlin.math.hypot(rect.corners[3].x - rect.corners[0].x, rect.corners[3].y - rect.corners[0].y)
            return TextTiltEstimator.rotateBoxCorners(
                cx - longSide / 2, cy - shortSide / 2,
                cx + longSide / 2, cy + shortSide / 2,
                angle
            ).map { p -> QuadPoint(p.x + band.rect[0], p.y + band.rect[1]) }
        }
        val merged = TextQuadGeometry.mergeLineQuads(
            listOf(rebuild(bands.first(), firstAngle), rebuild(bands.last(), lastAngle))
        )
        assertNotNull("首末行带应拼出透视梯形", merged)
        assertTrue("梯形应过 3° 死区（isPerspectiveQuad）", TextQuadGeometry.isPerspectiveQuad(merged!!))
        val topDeg = Math.toDegrees(atan2((merged[1].y - merged[0].y).toDouble(), (merged[1].x - merged[0].x).toDouble()))
        val bottomDeg = Math.toDegrees(atan2((merged[2].y - merged[3].y).toDouble(), (merged[2].x - merged[3].x).toDouble()))
        assertTrue("梯形上边 ≈11.4°（实际 $topDeg）", topDeg in 10.2..12.8)
        assertTrue("梯形下边 ≈7.9°（实际 $bottomDeg，≥9 = 旧「两行混合」回归）", bottomDeg in 6.9..8.8)
    }
}
