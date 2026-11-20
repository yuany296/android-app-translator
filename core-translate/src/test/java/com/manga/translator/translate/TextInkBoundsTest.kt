package com.manga.translator.translate

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [TextInkBounds] 发光字收紧回归（2026-11-20 修「旁白文字偏左 + 字号偏大」）。
 *
 * 真机形态：紫色发光字旁白，辉光 + 贴着文字的背景暗纹把 ML Kit 行框撑大且不对称
 * （真实字形 x107..540，行框并集左边界伸到 x≈40）→ 排版框锚在偏宽框中心（偏左 32px）、
 * 行高中位数被辉光撑大 30%（译文字号 1.3 倍）。
 */
class TextInkBoundsTest {

    /** base 亮度打底，按 (xRange, yRange, luma) 涂块。 */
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

    /** 背景暗纹（暗色）不该被算进亮墨迹的包围盒 —— 偏左锚点的直接来源。 */
    @Test
    fun darkPatternBesideGlyphsIsExcluded() {
        val width = 200
        val height = 40
        val luma = makeLuma(
            width, height, base = 15,
            paint = listOf(
                Triple(0..59, 0..height - 1, 28),      // 左侧背景暗纹（仍属暗色）
                Triple(100..160, 8..32, 230)           // 真实字形
            )
        )
        val bounds = TextInkBounds.findInLuma(luma, width, height)!!
        // 收紧后左边界必须落在暗纹（右端 59）之外、贴住字形（左端 100）± 余量。
        assertTrue("left=${bounds[0]}", bounds[0] in 70..105)
        assertTrue("right=${bounds[2]}", bounds[2] in 155..175)
    }

    /** 辉光占比大（OTSU 切在 背景|辉光 之间）时，阈值上抬收进字核 —— 字号不再被辉光放大。 */
    @Test
    fun glowHeavyBoxTightensToGlyphCores() {
        val width = 200
        val height = 20
        val luma = makeLuma(
            width, height, base = 15,
            paint = listOf(
                Triple(10..179, 4..15, 80),            // 大片辉光（51%）
                Triple(60..75, 8..11, 230)             // 字核（1.6%，亮 minority）
            )
        )
        val bounds = TextInkBounds.findInLuma(luma, width, height)!!
        // 不收紧时左边界 ≈ 10 - 余量；收紧到字核后必须落在辉光带内部、贴住字核。
        assertTrue("left=${bounds[0]}", bounds[0] in 40..66)
        assertTrue("right=${bounds[2]}", bounds[2] in 66..90)
    }

    /** 字核像素太少（< MIN_INK_PIXELS）时不收紧：宁可保持原阈值，不可收过头。 */
    @Test
    fun glowWithTooFewCorePixelsKeepsOriginalBounds() {
        val width = 200
        val height = 20
        val luma = makeLuma(
            width, height, base = 15,
            paint = listOf(
                Triple(10..179, 4..15, 80),
                Triple(60..74, 8..9, 230)              // 30 像素 < MIN_INK_PIXELS
            )
        )
        val bounds = TextInkBounds.findInLuma(luma, width, height)!!
        // 回退到原 OTSU 口径：包围盒仍盖住整条辉光带。
        assertTrue("left=${bounds[0]}", bounds[0] <= 20)
        assertTrue("right=${bounds[2]}", bounds[2] >= 170)
    }

    /** 暗字（黑字白底，占内容大多数）完全不走发光收紧 —— 回归面为零。 */
    @Test
    fun darkTextBoundsHugGlyphs() {
        val width = 200
        val height = 40
        val luma = makeLuma(
            width, height, base = 220,
            paint = listOf(Triple(50..150, 8..32, 30))
        )
        val bounds = TextInkBounds.findInLuma(luma, width, height)!!
        assertTrue("left=${bounds[0]}", bounds[0] in 40..55)
        assertTrue("right=${bounds[2]}", bounds[2] in 145..161)
    }
}
