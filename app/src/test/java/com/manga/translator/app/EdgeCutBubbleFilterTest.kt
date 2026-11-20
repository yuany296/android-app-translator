package com.manga.translator.app

import com.manga.translator.translate.Bubble
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 屏幕边缘截断气泡延后（2026-11-04）。
 *
 * 实时截图没有完整原图可重切：跨出屏幕上下边缘的气泡只翻出半句，比「暂时保留原文」更糟。
 */
class EdgeCutBubbleFilterTest {

    @Test
    fun defersBubblesTouchingTopOrBottomEdge() {
        val middle = bubble(contentY = 40f, contentH = 20f)
        val top = bubble(contentY = 0.2f, contentH = 10f)
        val bottom = bubble(contentY = 90f, contentH = 9.8f)

        val result = EdgeCutBubbleFilter.filter(listOf(middle, top, bottom))

        assertEquals(listOf(middle), result.kept)
        assertEquals(setOf(top, bottom), result.deferred.toSet())
    }

    @Test
    fun keepsBubbleThatEndsJustInsideTheEdge() {
        val complete = bubble(contentY = 80f, contentH = 19f)

        assertFalse(EdgeCutBubbleFilter.isEdgeCut(complete))
    }

    @Test
    fun usesContentBoxNotTheOuterBox() {
        // 盖板/排版框贴着边缘，但字形区还在里面 → 不算截断。
        val bubble = Bubble(
            x = 10f, y = 0f, w = 50f, h = 100f,
            bgType = "solid", originalText = "x", translatedText = "y",
            contentX = 12f, contentY = 30f, contentW = 46f, contentH = 30f
        )

        assertFalse(EdgeCutBubbleFilter.isEdgeCut(bubble))
    }

    @Test
    fun emptyInputStaysEmpty() {
        val result = EdgeCutBubbleFilter.filter(emptyList())

        assertTrue(result.kept.isEmpty())
        assertTrue(result.deferred.isEmpty())
    }

    private fun bubble(contentY: Float, contentH: Float) = Bubble(
        x = 10f,
        y = contentY,
        w = 50f,
        h = contentH,
        bgType = "solid",
        originalText = "원문",
        translatedText = "译文",
        contentY = contentY,
        contentH = contentH
    )
}
