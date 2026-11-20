package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 原文对齐推断单测（2026-09-28，对齐 C:\homework\translator `inferTextAlignmentFromBoxes`）。
 *
 * 用户要求「左对齐、右对齐和居中需要区分」。
 */
class TextAlignmentTest {

    private fun line(left: Float, top: Float, right: Float, bottom: Float, text: String = "x"): TextBlock {
        return TextBlock(id = 0, text = text, left = left, top = top, right = right, bottom = bottom)
    }

    @Test
    fun shortSingleLineIsCentered() {
        assertEquals(TextAlignment.CENTER, TextAlignment.infer(listOf(line(100f, 100f, 300f, 160f)), 800f))
    }

    @Test
    fun equalLeftEdgesWithDifferentWidthsAreLeftAligned() {
        // 典型左对齐：左边缘齐，右边缘参差
        val blocks = listOf(
            line(80f, 100f, 500f, 160f),
            line(80f, 170f, 300f, 230f)
        )
        assertEquals(TextAlignment.LEFT, TextAlignment.infer(blocks, 800f))
    }

    @Test
    fun equalRightEdgesWithDifferentLeftsAreRightAligned() {
        val blocks = listOf(
            line(200f, 100f, 700f, 160f),
            line(400f, 170f, 700f, 230f)
        )
        assertEquals(TextAlignment.RIGHT, TextAlignment.infer(blocks, 800f))
    }

    @Test
    fun measuredAlignFixtureRightBubbleIsRight() {
        // `.verify/web/align.png` 右组实测行框（2026-11-11 重新生成）：
        // 右边缘 787/785/783（差 4px），左边缘 343/518/735（参差）。
        val blocks = listOf(
            line(343f, 583f, 787f, 638f),
            line(518f, 658f, 785f, 713f),
            line(735f, 734f, 783f, 788f)
        )
        assertEquals(TextAlignment.RIGHT, TextAlignment.infer(blocks, 900f))
    }

    @Test
    fun measuredAlignFixtureCenterBubbleIsCenter() {
        // `.verify/web/align.png` 居中组实测行框：中心线 450.5/449.5/452（差 2.5px）。
        val blocks = listOf(
            line(228f, 1023f, 673f, 1078f),
            line(355f, 1098f, 544f, 1152f),
            line(369f, 1173f, 535f, 1228f)
        )
        assertEquals(TextAlignment.CENTER, TextAlignment.infer(blocks, 900f))
    }

    @Test
    fun shortLineCenteredInsideLongLineIsCenterAligned() {
        // 参考项目特别强调的排版：长行 + 居中短行；左右边缘都不齐但中心线很稳
        val blocks = listOf(
            line(100f, 100f, 700f, 160f),
            line(320f, 170f, 480f, 230f)
        )
        assertEquals(TextAlignment.CENTER, TextAlignment.infer(blocks, 800f))
    }

    @Test
    fun bothEdgesStableWithWidthDifferenceIsCenterNotLeft() {
        // 2026-11-12 用户报「居中被判成左右对齐」：两侧边缘都在容差内（OCR 行框略松时
        // 居中/满宽文本就是这样），旧版仅凭行宽差 > 0.75×行高就判左对齐。
        // 新口径：判左右对齐必须对侧边缘确实不齐；两侧都齐 → 居中。
        val blocks = listOf(
            line(80f, 100f, 700f, 160f),
            line(80f, 170f, 645f, 230f)
        )
        assertEquals(TextAlignment.CENTER, TextAlignment.infer(blocks, 800f))
    }

    @Test
    fun bothEdgesStableMirroredIsCenterNotRight() {
        // 镜像场景：右边缘齐、左边缘也基本齐（容差内）→ 居中，不再判右对齐。
        val blocks = listOf(
            line(155f, 100f, 700f, 160f),
            line(100f, 170f, 700f, 230f)
        )
        assertEquals(TextAlignment.CENTER, TextAlignment.infer(blocks, 800f))
    }

    @Test
    fun chatRegionIsAlwaysLeftAligned() {
        val blocks = listOf(
            line(100f, 100f, 300f, 150f),
            line(140f, 160f, 340f, 210f)
        )
        assertEquals(TextAlignment.LEFT, TextAlignment.infer(blocks, 800f, regionType = "chat"))
    }

    @Test
    fun normalizeUnknownToCenter() {
        assertEquals(TextAlignment.CENTER, TextAlignment.normalize(null))
        assertEquals(TextAlignment.CENTER, TextAlignment.normalize(""))
        assertEquals(TextAlignment.CENTER, TextAlignment.normalize("justify"))
        assertEquals(TextAlignment.LEFT, TextAlignment.normalize("LEFT"))
        assertEquals(TextAlignment.RIGHT, TextAlignment.normalize(" Right "))
    }

    @Test
    fun referenceSpreadRuleIsMirrored() {
        // 参考项目同口径校验：左边缘齐、右边缘散 + 行宽差大 → 左对齐
        assertEquals(
            TextAlignment.LEFT,
            TextAlignment.infer(
                listOf(line(50f, 0f, 700f, 60f), line(50f, 70f, 200f, 130f)),
                800f
            )
        )
        // 2026-11-20 收紧（用户复测「有些地方文字偏左」）：左右中心都不齐时，老兜底
        // 「取分布最稳的那个」会把 OCR 行框噪声放大成对齐决定；现在边缘不在容差内
        // 一律保守判居中。
        assertEquals(
            TextAlignment.CENTER,
            TextAlignment.infer(
                listOf(line(50f, 0f, 200f, 60f), line(500f, 70f, 700f, 130f)),
                800f
            )
        )
    }

    @Test
    fun degenerateBoxesAreIgnored() {
        val blocks = listOf(
            line(80f, 100f, 500f, 160f),
            line(80f, 170f, 300f, 230f),
            line(10f, 10f, 10f, 10f) // 退化框
        )
        assertEquals(TextAlignment.LEFT, TextAlignment.infer(blocks, 800f))
    }

    @Test
    fun verticalTextProducesLeftOrRightNotCrash() {
        // 竖排（逐行框竖着排）不应抛异常，结果必须是三种之一
        val blocks = listOf(
            line(300f, 100f, 380f, 300f),
            line(300f, 320f, 380f, 520f)
        )
        val result = TextAlignment.infer(blocks, 800f)
        assertTrue(result in setOf(TextAlignment.LEFT, TextAlignment.CENTER, TextAlignment.RIGHT))
    }

    @Test
    fun bubbleDefaultAlignmentIsCenter() {
        val bubble = Bubble(
            x = 0f, y = 0f, w = 10f, h = 10f,
            bgType = "solid", originalText = "a", translatedText = "b"
        )
        assertEquals(TextAlignment.CENTER, bubble.alignment)
    }
}
