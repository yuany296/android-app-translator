package com.manga.translator.app

import com.manga.translator.translate.Bubble
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SeamBubbleTailMerger] 单测（2026-11-20，issue⑥ 第三轮）。
 *
 * 用户现场：`혹시 / 입단식은 / 볼 생각 있어?` 一个气泡被 OCR 报成两个块，块级合并层
 * 没接住（区域归属分家 / 拆散组不回并），最终渲成「主体 + 底部小段」两份译文两个字号。
 * 这里在气泡列表上验证：判据内的拆分被并回一个气泡，判据外的两个真气泡不动。
 */
class SeamBubbleTailMergerTest {

    private val canvasW = 600
    private val canvasH = 1200

    /** px → percent 构造气泡（与生产 percentRectToPx 的口径互逆）。 */
    private fun bubble(
        text: String,
        leftPx: Float,
        topPx: Float,
        rightPx: Float,
        bottomPx: Float,
        lines: Int = 1,
        bgType: String = "solid",
        layout: String = "horizontal",
        lineBoxes: List<FloatArray>? = null
    ): Bubble {
        fun pxX(value: Float) = value / canvasW * 100f
        fun pxY(value: Float) = value / canvasH * 100f
        return Bubble(
            x = pxX(leftPx),
            y = pxY(topPx),
            w = pxX(rightPx) - pxX(leftPx),
            h = pxY(bottomPx) - pxY(topPx),
            bgType = bgType,
            originalText = text,
            translatedText = "",
            layout = layout,
            contentX = pxX(leftPx),
            contentY = pxY(topPx),
            contentW = pxX(rightPx) - pxX(leftPx),
            contentH = pxY(bottomPx) - pxY(topPx),
            sourceLineCount = lines,
            lineBoxes = lineBoxes
        )
    }

    // ---- 该合并：真机现场形态 ----

    @Test
    fun mergesBodyAndTailHuggingSeam() {
        // 主体两行（혹시 / 입단식은）+ 单行尾巴（볼 생각 있어?），缝压在尾巴下沿。
        val upper = bubble("혹시\n입단식은", 200f, 300f, 420f, 412f, lines = 2)
        val lower = bubble("볼 생각 있어?", 180f, 432f, 500f, 492f, lines = 1)
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(upper, lower),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 492f
        )
        assertEquals(1, result.bubbles.size)
        assertEquals(1, result.merged.size)
        val merged = result.bubbles.single()
        assertEquals("혹시\n입단식은\n볼 생각 있어?", merged.originalText)
        assertEquals(3, merged.sourceLineCount)
        assertEquals("", merged.translatedText)
        // 外框 = 并集（180..500 × 300..492）。
        assertEquals(180f / canvasW * 100f, merged.x, 0.01f)
        assertEquals(300f / canvasH * 100f, merged.y, 0.01f)
        assertEquals((500f - 180f) / canvasW * 100f, merged.w, 0.01f)
        assertEquals((492f - 300f) / canvasH * 100f, merged.h, 0.01f)
    }

    @Test
    fun mergesWhenTailSitsFullyAboveSeam() {
        // 「有时候甚至没有截断，只是底部紧贴边界」：缝在尾巴下沿之下一点，两块都在缝上方。
        val upper = bubble("…초상화에서", 200f, 300f, 420f, 356f, lines = 1)
        val lower = bubble("쉬고 있어.", 200f, 360f, 420f, 416f, lines = 1)
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(upper, lower),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 420f
        )
        assertEquals(1, result.bubbles.size)
    }

    @Test
    fun mergesOnlyTheSeamAdjacentPairInThreePieceSplit() {
        // 三块都被拆开的极端形态：缝只「解释」贴着它的那个接缝点（입단식은+볼 생각 있어?），
        // 更上面的 혹시 与主体的接缝离缝超过一行，不归这条兜底管（宁拆不误并）。
        val first = bubble("혹시", 220f, 300f, 400f, 356f, lines = 1)
        val second = bubble("입단식은", 200f, 360f, 420f, 416f, lines = 1)
        val third = bubble("볼 생각 있어?", 180f, 420f, 500f, 480f, lines = 1)
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(first, second, third),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 480f
        )
        assertEquals(2, result.bubbles.size)
        assertEquals(1, result.merged.size)
        val texts = result.bubbles.map { it.originalText }
        assertTrue(texts.contains("혹시"))
        assertTrue(texts.contains("입단식은\n볼 생각 있어?"))
    }

    @Test
    fun mergesLineBoxesWhenBothSidesCarryThem() {
        val upperLineBoxes = listOf(floatArrayOf(220f, 300f, 400f, 356f))
        val lowerLineBoxes = listOf(floatArrayOf(180f, 408f, 500f, 468f))
        val upper = bubble("혹시", 220f, 300f, 400f, 356f, lines = 1, lineBoxes = upperLineBoxes)
        val lower = bubble("볼 생각 있어?", 180f, 408f, 500f, 468f, lines = 1, lineBoxes = lowerLineBoxes)
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(upper, lower),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 468f
        )
        val mergedBoxes = result.bubbles.single().lineBoxes
        assertEquals(2, mergedBoxes?.size)
        // 按 top 排序：主体行在前，尾巴行在后。
        assertEquals(300f, mergedBoxes!![0][1], 0.01f)
        assertEquals(408f, mergedBoxes[1][1], 0.01f)
    }

    // ---- 不该合并 ----

    @Test
    fun keepsSeparateWithoutSeam() {
        // 单图（无分界）不做尾巴合并 —— 没有缝证据就不碰「两个紧挨的气泡」。
        val upper = bubble("혹시\n입단식은", 200f, 300f, 420f, 412f, lines = 2)
        val lower = bubble("볼 생각 있어?", 180f, 432f, 500f, 492f, lines = 1)
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(upper, lower),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 0f
        )
        assertEquals(2, result.bubbles.size)
        assertTrue(result.merged.isEmpty())
    }

    @Test
    fun keepsSeparateWhenUpperEndsSentence() {
        // 两句独立台词恰好上下挨着：上句已说完（句号），不并。
        val upper = bubble("그렇구나.", 200f, 300f, 420f, 356f, lines = 1)
        val lower = bubble("볼 생각 있어?", 200f, 380f, 420f, 440f, lines = 1)
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(upper, lower),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 440f
        )
        assertEquals(2, result.bubbles.size)
    }

    @Test
    fun keepsSeparateWhenLowerIsMultiline() {
        // 下方是多行块 = 另一个气泡的首段，不收。
        val upper = bubble("혹시\n입단식은", 200f, 300f, 420f, 412f, lines = 2)
        val lower = bubble("볼 생각 있어?\n내가 데려가겠어", 180f, 432f, 500f, 552f, lines = 2)
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(upper, lower),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 552f
        )
        assertEquals(2, result.bubbles.size)
    }

    @Test
    fun keepsSeparateWhenTailIsFarFromSeam() {
        // 尾巴离缝超过一行 → 它跟这条缝无关，不动。
        val upper = bubble("혹시\n입단식은", 200f, 300f, 420f, 412f, lines = 2)
        val lower = bubble("볼 생각 있어?", 180f, 432f, 500f, 492f, lines = 1)
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(upper, lower),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 1100f
        )
        assertEquals(2, result.bubbles.size)
        assertTrue(result.merged.isEmpty())
    }

    @Test
    fun keepsSeparateWhenEitherSideIsVertical() {
        val upper = bubble("혹시\n입단식은", 200f, 300f, 420f, 412f, lines = 2, layout = "vertical")
        val lower = bubble("볼 생각 있어?", 180f, 432f, 500f, 492f, lines = 1)
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(upper, lower),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 492f
        )
        assertEquals(2, result.bubbles.size)
    }

    @Test
    fun mergedKeepsSolidOnlyWhenBothSolid() {
        val upper = bubble("혹시\n입단식은", 200f, 300f, 420f, 412f, lines = 2, bgType = "none")
        val lower = bubble("볼 생각 있어?", 180f, 432f, 500f, 492f, lines = 1, bgType = "solid")
        val result = SeamBubbleTailMerger.mergeTails(
            bubbles = listOf(upper, lower),
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            seamPx = 492f
        )
        // 上块是 none（旁白/复杂底）时保持 none，不因为尾巴是 solid 就升成 solid。
        assertEquals("none", result.bubbles.single().bgType)
    }
}
