package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 译文清理（2026-11-12）：未配对括号 / 拒答检测 —— 参考 manga-image-translator
 * chatgpt_2stage 的保守移植，规则在这里钉住。
 */
class TranslationCleanupTest {

    // ---- 未配对符号清理 ----

    @Test
    fun strip_keepsPairedSymbols() {
        // 成对出现（含对话引号）是正常用法，一个字符都不动。
        assertEquals(
            "「你好」他说",
            TranslationCleanup.stripUnpairedSymbols("「你好」他说")
        )
        assertEquals(
            "(笑) 好的",
            TranslationCleanup.stripUnpairedSymbols("(笑) 好的")
        )
        assertEquals("\"Hi\", he said", TranslationCleanup.stripUnpairedSymbols("\"Hi\", he said"))
    }

    @Test
    fun strip_removesUnpairedBrackets() {
        assertEquals("你好", TranslationCleanup.stripUnpairedSymbols("「你好"))
        assertEquals("你好", TranslationCleanup.stripUnpairedSymbols("你好）"))
        assertEquals("好的", TranslationCleanup.stripUnpairedSymbols("(好的"))
        // 中文弯引号只出现一边。
        assertEquals("嗯", TranslationCleanup.stripUnpairedSymbols("“嗯"))
    }

    @Test
    fun strip_removesOddAsciiQuotes() {
        assertEquals("你好", TranslationCleanup.stripUnpairedSymbols("\"你好"))
        // 偶数个（即使语义上是英寸符号之类的误用）不动。
        assertEquals("他身高5\"7\"", TranslationCleanup.stripUnpairedSymbols("他身高5\"7\""))
    }

    @Test
    fun strip_onlyTouchesSymbolsWithMismatchedCounts() {
        // 「」配对、【】缺右：只删【这个符号，文字保留，「」不动。
        assertEquals("「对话」内容旁白", TranslationCleanup.stripUnpairedSymbols("「对话」内容【旁白"))
    }

    @Test
    fun strip_trimsWhitespace() {
        assertEquals("你好", TranslationCleanup.stripUnpairedSymbols("  你好  "))
    }

    // ---- 拒答检测 ----

    @Test
    fun refusal_detectsChineseApologies() {
        assertTrue(TranslationCleanup.looksLikeRefusal("我无法翻译这段内容"))
        assertTrue(TranslationCleanup.looksLikeRefusal("抱歉，我无法处理这个请求。"))
        assertTrue(TranslationCleanup.looksLikeRefusal("作为人工智能，我不能翻译该文本"))
    }

    @Test
    fun refusal_detectsEnglishRefusals() {
        assertTrue(TranslationCleanup.looksLikeRefusal("I can't translate this content."))
        assertTrue(TranslationCleanup.looksLikeRefusal("I cannot translate that."))
        assertTrue(TranslationCleanup.looksLikeRefusal("I'm sorry, but I can't assist with this request."))
    }

    @Test
    fun refusal_doesNotFlagNormalTranslations() {
        // 正常译文里出现「无法/抱歉」不算拒答：长句、且不是拒答句式。
        assertFalse(TranslationCleanup.looksLikeRefusal("他说他无法相信眼前发生的一切，只能呆呆地站在原地。"))
        assertFalse(TranslationCleanup.looksLikeRefusal("对不起，都是我的错，让你担心了这么久，我以后不会再这样了。"))
        assertFalse(TranslationCleanup.looksLikeRefusal("I told him I can't believe we finally made it here."))
        assertFalse(TranslationCleanup.looksLikeRefusal(""))
    }

    @Test
    fun refusal_doesNotFlagApologyDialogueWithoutMetaWord() {
        // 2026-11-12 真机回归：「抱歉，我无法接受」是正常台词，不是拒答 ——
        // 拒答必须带「翻译/处理/提供/协助」等元词，道歉台词一概放行。
        assertFalse(TranslationCleanup.looksLikeRefusal("抱歉，我无法接受你的心意。"))
        assertFalse(TranslationCleanup.looksLikeRefusal("对不起，我现在不能说更多了。"))
        assertFalse(TranslationCleanup.looksLikeRefusal("抱歉，我做不到……"))
        assertFalse(TranslationCleanup.looksLikeRefusal("作为朋友，我无法坐视不管。"))
        // 真拒答（带元词）仍然命中。
        assertTrue(TranslationCleanup.looksLikeRefusal("抱歉，我无法翻译这段内容。"))
        assertTrue(TranslationCleanup.looksLikeRefusal("作为人工智能，我不能处理这个请求。"))
    }

    @Test
    fun refusal_ignoresLongTexts() {
        // 超过上限的长文本按正常译文处理（拒答话术基本一句话）。
        val long = "我无法".repeat(60)
        assertFalse(TranslationCleanup.looksLikeRefusal(long))
    }
}
