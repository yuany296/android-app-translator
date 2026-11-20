package com.manga.translator.translate

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 竖列误读判别（2026-11-11）。
 *
 * 现场：对齐夹具左对齐组被 ML Kit 读成「첫두셋 / 번번 / 째째줄줄」三个竖列。
 */
class OcrColumnMisreadDetectorTest {

    @Test
    fun flagsAlignedColumnsNextToHorizontalText() {
        val blocks = listOf(
            block("첫두셋", 151f, 524f, 225f, 804f),
            block("번번", 310f, 522f, 380f, 760f),
            block("째째줄줄", 420f, 526f, 500f, 780f),
            block("첫 번째 줄입니다 두 번째 줄 셋", 432f, 1117f, 1068f, 1205f)
        )

        assertTrue(OcrColumnMisreadDetector.looksLikeVerticalMisread(blocks))
    }

    @Test
    fun genuineVerticalPageIsNotFlagged() {
        // 全页都是竖列、没有横排块 → 真竖排，不触发。
        val blocks = listOf(
            block("こんにちは", 800f, 100f, 860f, 600f),
            block("世界", 700f, 100f, 760f, 400f),
            block("テスト", 600f, 100f, 660f, 500f)
        )

        assertFalse(OcrColumnMisreadDetector.looksLikeVerticalMisread(blocks))
    }

    @Test
    fun normalHorizontalPageIsNotFlagged() {
        val blocks = listOf(
            block("첫 번째 줄입니다", 110f, 130f, 520f, 190f),
            block("두 번째 줄", 110f, 205f, 400f, 265f),
            block("셋", 110f, 280f, 170f, 340f)
        )

        assertFalse(OcrColumnMisreadDetector.looksLikeVerticalMisread(blocks))
    }

    @Test
    fun stackedColumnsWithoutVerticalOverlapAreNotFlagged() {
        // 两个竖块上下堆叠、纵向不重叠：更像正常的竖排分栏，不触发。
        val blocks = listOf(
            block("첫두셋", 150f, 100f, 220f, 380f),
            block("번번", 150f, 420f, 220f, 700f),
            block("横排的一句话在这里", 400f, 900f, 1000f, 960f)
        )

        assertFalse(OcrColumnMisreadDetector.looksLikeVerticalMisread(blocks))
    }

    @Test
    fun singleColumnIsNotEnough() {
        val blocks = listOf(
            block("첫두셋", 150f, 100f, 220f, 380f),
            block("横排的一句话在这里", 400f, 900f, 1000f, 960f)
        )

        assertFalse(OcrColumnMisreadDetector.looksLikeVerticalMisread(blocks))
    }

    private fun block(text: String, left: Float, top: Float, right: Float, bottom: Float) =
        TextBlock(id = 0, text = text, left = left, top = top, right = right, bottom = bottom)
}
