package com.manga.translator.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「查找并替换译文」单条判决的纯逻辑单测（2026-12-06）。
 *
 * 背景：用户不想让错误的术语留在翻译历史里，需要一次把全部译文里的错词换掉。
 * 这里钉的是替换规则本身（界面预览和落库共用同一套口径）：
 * 1. 只匹配译文、不区分大小写、按字面替换（不是正则）；
 * 2. 改过的句子落 `manual` 指纹，术语表以后不再覆盖；
 * 3. 替换后整句为空的跳过不改 —— 宁可留着旧译文也不能存一条空句。
 */
class SentenceReplaceInTranslationsTest {

    private fun entry(
        original: String = "저희 무대로 이동하시겠습니다.",
        translated: String,
        hitCount: Int = 3,
        glossary: String = "g1-abc"
    ) = SentenceTranslation(
        sourceLanguage = "ko",
        targetLanguage = "zh-cn",
        originalText = original,
        translatedText = translated,
        hitCount = hitCount,
        glossaryFingerprint = glossary
    )

    // --- 匹配口径 ---------------------------------------------------------

    @Test
    fun `只匹配译文 原文命中不算`() {
        val e = entry(translated = "请前往我们的舞台。")
        val outcome = SentenceTranslationRepository.replacedTranslation(e, "무대", "舞台")
        assertTrue(outcome is SentenceReplaceOutcome.NotMatched)
    }

    @Test
    fun `不区分大小写命中`() {
        val e = entry(translated = "The Countless army awaits.")
        val outcome = SentenceTranslationRepository.replacedTranslation(e, "countless", "无尽")
        assertTrue(outcome is SentenceReplaceOutcome.Updated)
        assertEquals("The 无尽 army awaits.", (outcome as SentenceReplaceOutcome.Updated).entry.translatedText)
    }

    @Test
    fun `一处译文里多次命中全部替换`() {
        val e = entry(translated = "王立魔法学院与魔法学院的学生。")
        val outcome = SentenceTranslationRepository.replacedTranslation(e, "魔法学院", "魔导学院")
        assertEquals(
            "王立魔导学院与魔导学院的学生。",
            (outcome as SentenceReplaceOutcome.Updated).entry.translatedText
        )
    }

    @Test
    fun `正则元字符按字面匹配`() {
        val e = entry(translated = "价值 (错误) 的判断。")
        val outcome = SentenceTranslationRepository.replacedTranslation(e, "(错误)", "正确")
        assertEquals("价值 正确 的判断。", (outcome as SentenceReplaceOutcome.Updated).entry.translatedText)
    }

    @Test
    fun `查找词为空白时不算命中`() {
        val e = entry(translated = "请前往我们的舞台。")
        assertTrue(
            SentenceTranslationRepository.replacedTranslation(e, "   ", "x")
                is SentenceReplaceOutcome.NotMatched
        )
    }

    // --- 改写规则 ---------------------------------------------------------

    @Test
    fun `改过的句子落 manual 指纹且保留命中统计`() {
        val e = entry(translated = "无尽的深渊。", hitCount = 7)
        val updated = (SentenceTranslationRepository.replacedTranslation(e, "深渊", "裂隙")
            as SentenceReplaceOutcome.Updated).entry
        assertEquals(SentenceTranslationRepository.MANUAL_FINGERPRINT, updated.glossaryFingerprint)
        assertEquals(7, updated.hitCount)
        assertEquals("저희 무대로 이동하시겠습니다.", updated.originalText)
    }

    @Test
    fun `替换后整句为空时跳过`() {
        // 整句就是要删掉的词、替换为空 → 归一化后什么都不剩，不改。
        val e = entry(translated = "COUNTLESS")
        assertTrue(
            SentenceTranslationRepository.replacedTranslation(e, "COUNTLESS", "")
                is SentenceReplaceOutcome.BlankResult
        )
    }

    @Test
    fun `替换成纯空白同样按空句跳过`() {
        // 整句被替换成纯空白 → 归一化后什么都不剩，不改。
        val e = entry(translated = "旧术语")
        assertTrue(
            SentenceTranslationRepository.replacedTranslation(e, "旧术语", "  \n ")
                is SentenceReplaceOutcome.BlankResult
        )
    }

    @Test
    fun `替换前后一模一样时按未命中处理`() {
        val e = entry(translated = "无尽的深渊。", glossary = SentenceTranslationRepository.MANUAL_FINGERPRINT)
        // 查找 = 替换：就算字面命中也不能改（否则空转落盘 + 指纹被动过）。
        assertTrue(
            SentenceTranslationRepository.replacedTranslation(e, "深渊", "深渊")
                is SentenceReplaceOutcome.NotMatched
        )
        // 只差大小写也一样：ignoreCase 命中但换回去还是同一句。
        val e2 = entry(translated = "The Countless army.")
        assertTrue(
            SentenceTranslationRepository.replacedTranslation(e2, "countless", "Countless")
                is SentenceReplaceOutcome.NotMatched
        )
    }

    @Test
    fun `替换后的空白会归一化`() {
        val e = entry(translated = "无尽的   深渊。")
        val updated = (SentenceTranslationRepository.replacedTranslation(e, "深渊", " 裂隙 之底 ")
            as SentenceReplaceOutcome.Updated).entry
        assertEquals("无尽的 裂隙 之底 。", updated.translatedText)
    }
}
