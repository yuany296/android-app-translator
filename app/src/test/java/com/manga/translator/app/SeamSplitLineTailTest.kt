package com.manga.translator.app

import com.manga.translator.translate.TextBlock
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SeamSplitLineTail] 的判据单测（2026-11-20）。
 *
 * 现场背景见类注释：一个气泡的最后一行被拼接图的下切缝切成两块，
 * 分组层据此拆成两个气泡 → 用户看到「一段大字 + 一段小字」。
 */
class SeamSplitLineTailTest {

    private fun block(
        text: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        lines: Int = 1
    ) = TextBlock(
        id = 0,
        text = text,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        lineCount = lines
    )

    // ---- 该合并：同一句被切开 ----

    @Test
    fun mergesSingleLineTailRightBelowSeam() {
        // 现场形态：`혹시 입단식은` 在缝上方、`볼 생각 있어?` 在缝下方，同一列、同字高。
        val seam = 1000f
        val upper = block("혹시 입단식은", left = 300f, top = 940f, right = 700f, bottom = 1000f)
        val lower = block("볼 생각 있어?", left = 320f, top = 1002f, right = 690f, bottom = 1062f)
        assertTrue(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    @Test
    fun mergesWhenCutHalvesOverlapSlightly() {
        // 检测框有 pad：切开的行两半会交叠几像素（不能因此判「不是同一句」）。
        val seam = 1000f
        val upper = block("…초상화에서", left = 300f, top = 935f, right = 700f, bottom = 1005f)
        val lower = block("쉬고 있어.", left = 300f, top = 995f, right = 690f, bottom = 1055f)
        assertTrue(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    @Test
    fun mergesWithMultilineUpperBlock() {
        val seam = 1200f
        val upper = block(
            "현재 태양신교의\n사제가 되었습니다",
            left = 200f, top = 1080f, right = 760f, bottom = 1200f, lines = 2
        )
        val lower = block("정말이야?", left = 260f, top = 1202f, right = 700f, bottom = 1262f)
        assertTrue(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    // ---- 不该合并：句子已说完 / 下方不是尾巴 / 几何不符 ----

    @Test
    fun keepsSeparateWhenUpperEndsSentence() {
        val seam = 1000f
        val upper = block("그렇구나.", left = 300f, top = 940f, right = 700f, bottom = 1000f)
        val lower = block("볼 생각 있어?", left = 300f, top = 1004f, right = 690f, bottom = 1064f)
        assertFalse(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    @Test
    fun keepsSeparateWhenUpperEndsWithClosingQuote() {
        val seam = 1000f
        val upper = block("'신성'까지 쓸수 있다니?!」", left = 300f, top = 940f, right = 700f, bottom = 1000f)
        val lower = block("어떻게??", left = 300f, top = 1004f, right = 690f, bottom = 1064f)
        assertFalse(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    @Test
    fun keepsSeparateWhenLowerIsMultiline() {
        // 下方多行 = 另一个气泡的首段，不能收进来。
        val seam = 1000f
        val upper = block("혹시 입단식은", left = 300f, top = 940f, right = 700f, bottom = 1000f)
        val lower = block(
            "볼 생각 있어?\n내가 데려가겠어",
            left = 300f, top = 1004f, right = 700f, bottom = 1124f, lines = 2
        )
        assertFalse(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    @Test
    fun keepsSeparateWhenNotSameColumn() {
        val seam = 1000f
        val upper = block("혹시 입단식은", left = 100f, top = 940f, right = 500f, bottom = 1000f)
        val lower = block("볼 생각 있어?", left = 620f, top = 1004f, right = 900f, bottom = 1064f)
        assertFalse(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    @Test
    fun keepsSeparateWhenLineHeightsDiffer() {
        // 一大一小两段字（正是用户看到的现象），不该当成被切开的同一行。
        val seam = 1000f
        val upper = block("혹시 입단식은", left = 300f, top = 910f, right = 700f, bottom = 1000f)
        val lower = block("볼 생각 있어?", left = 300f, top = 1004f, right = 500f, bottom = 1044f)
        assertFalse(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    @Test
    fun keepsSeparateWhenGapIsTooLarge() {
        // 隔着一段空白 = 下一个气泡。
        val seam = 1000f
        val upper = block("혹시 입단식은", left = 300f, top = 940f, right = 700f, bottom = 1000f)
        val lower = block("볼 생각 있어?", left = 300f, top = 1200f, right = 690f, bottom = 1260f)
        assertFalse(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    @Test
    fun keepsSeparateWhenLowerIsFarFromSeam() {
        // 下方块离缝太远 → 它跟这条缝无关（缝只是恰好从它上面经过）。
        val seam = 1000f
        val upper = block("혹시 입단식은", left = 300f, top = 900f, right = 700f, bottom = 955f)
        val lower = block("볼 생각 있어?", left = 300f, top = 1080f, right = 690f, bottom = 1135f)
        assertFalse(SeamSplitLineTail.looksLikeSameBubbleTail(upper, lower, seam))
    }

    // ---- endsSentence ----

    @Test
    fun endsSentenceRecognisesSentenceEnders() {
        assertTrue(SeamSplitLineTail.endsSentence("그렇구나."))
        assertTrue(SeamSplitLineTail.endsSentence("정말?"))
        assertTrue(SeamSplitLineTail.endsSentence("뭐야…"))
        assertTrue(SeamSplitLineTail.endsSentence("그랬어」"))
        assertTrue(SeamSplitLineTail.endsSentence("정말이야!  ")) // 尾部空白不影响
    }

    @Test
    fun endsSentenceRejectsUnfinishedText() {
        assertFalse(SeamSplitLineTail.endsSentence("혹시 입단식은"))
        assertFalse(SeamSplitLineTail.endsSentence("…초상화에서"))
        assertFalse(SeamSplitLineTail.endsSentence("그리고,"))
        assertFalse(SeamSplitLineTail.endsSentence(""))
        assertFalse(SeamSplitLineTail.endsSentence("   "))
    }
}
