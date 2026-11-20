package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 跨气泡连句检测（2026-11-19）。
 *
 * 真机案例（用户报告「翻译得烂」的页面）：一句话拆进两个气泡，
 * 「태양의 신전에서도, 언론에서도」+「이 사제의 실종 경우를 모른다니.」。
 * cont 标记必须命中前者、不命中后者，云端模型才能整句翻译再按气泡拆回。
 */
class CrossBubbleContinuationTest {

    @Test
    fun koreanSentenceSplitAcrossBubbles_isMarked() {
        val flags = CrossBubbleContinuation.continuationFlags(
            listOf(
                "태양의 신전에서도, 언론에서도",
                "이 사제의 실종 경우를 모른다니."
            ),
            sourceLanguageId = "ko"
        )
        assertEquals(listOf(true, false), flags)
    }

    @Test
    fun koreanConnectiveEndingWithoutPunctuation_isMarked() {
        // 用户案例原文实际是换行分行的，行尾没有标点，靠连接语尾「도」识别。
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("태양의\n신전에서도,\n언론에서도", "ko"))
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("그렇게 말하고", "ko"))
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("사실을 알지만", "ko"))
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("학교에서", "ko"))
    }

    @Test
    fun koreanCompleteSentences_areNotMarked() {
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("알았어.", "ko"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("그렇게 하자", "ko"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("조용히 가", "ko"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("이 사제의 실종 경우를 모른다니.", "ko"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("……", "ko"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("", "ko"))
    }

    @Test
    fun japaneseContinuationEndings_areMarked() {
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("それで、", "ja"))
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("学校で", "ja"))
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("時間がないから", "ja"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("わかった", "ja"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("そうですね。", "ja"))
    }

    @Test
    fun englishContinuationWords_areMarked() {
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("and then the", "en"))
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("because", "en"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("I knew it.", "en"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("Stop it", "en"))
    }

    @Test
    fun unsupportedLanguage_fallsBackToPunctuationOnly() {
        assertTrue(CrossBubbleContinuation.isSentenceIncomplete("然后，", "zh-cn"))
        assertFalse(CrossBubbleContinuation.isSentenceIncomplete("然后", "zh-cn"))
    }

    @Test
    fun lastLineIsNeverMarked_evenIfIncomplete() {
        // 「다음으로」若不是末行会命中「로」被标 true，作为末行必须强制 false。
        val flags = CrossBubbleContinuation.continuationFlags(
            listOf("먼저,", "다음으로"),
            sourceLanguageId = "ko"
        )
        assertEquals(listOf(true, false), flags)
    }
}
