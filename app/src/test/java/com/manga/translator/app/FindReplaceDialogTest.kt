package com.manga.translator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「查找并替换译文」预览侧的纯逻辑单测（2026-12-06）。
 *
 * 钉两条：预览高亮段拼起来必须还原整句（一个字都不能少）；
 * 预览文本的归一化和落库（SentenceTranslationRepository）同一口径。
 */
class FindReplaceDialogTest {

    private fun joined(segments: List<ReplacePreviewSegment>): String =
        segments.joinToString("") { it.text }

    @Test
    fun `替换词逐处高亮且文本完整还原`() {
        // 与弹层同一步骤：先按落库规则算出新译文，再在新译文里标出换上的词。
        val newText = "王立魔法学院与魔法学院的学生。".replace("魔法学院", "魔导学院")
        val segments = buildReplacementSegments(newText, "魔导学院")
        assertEquals(newText, joined(segments))
        val highlighted = segments.filter { it.isReplacement }
        assertEquals(2, highlighted.size)
        assertTrue(highlighted.all { it.text == "魔导学院" })
    }

    @Test
    fun `替换词为空时整句不高亮`() {
        val text = "无尽的深渊。"
        val segments = buildReplacementSegments(text, "")
        assertEquals(1, segments.size)
        assertFalse(segments[0].isReplacement)
        assertEquals(text, segments[0].text)
    }

    @Test
    fun `替换词不在文本里时不高亮`() {
        val text = "请前往我们的舞台。"
        val segments = buildReplacementSegments(text, "魔导学院")
        assertEquals(1, segments.size)
        assertFalse(segments[0].isReplacement)
        assertEquals(text, segments[0].text)
    }

    @Test
    fun `高亮处数封顶后文本仍然完整`() {
        val newText = "错".repeat(22).replace("错", "对") // 22 处「对」
        val segments = buildReplacementSegments(newText, "对", maxHighlights = 20)
        assertEquals(newText, joined(segments))
        assertEquals(20, segments.count { it.isReplacement })
    }

    @Test
    fun `替换词开头或结尾时也有高亮段`() {
        val head = buildReplacementSegments("替换开头的词", "替换开头的词")
        assertEquals(listOf("替换开头的词"), head.filter { it.isReplacement }.map { it.text })

        val tail = buildReplacementSegments("结尾的词", "的词")
        assertEquals(tail.last().text, "的词")
        assertTrue(tail.last().isReplacement)
    }

    @Test
    fun `预览归一化与落库同口径`() {
        // SentenceTranslationRepository 落库前会做同样的归一化（去首尾空白 + 压缩空白），
        // 预览展示什么，替换后就真的是什么。store 侧规则由 core-store 单测钉住。
        assertEquals("替换 成多行 术语 表", normalizeForPreview("替换 成多行   术语\n表  "))
        assertEquals("旧术语", normalizeForPreview("  旧术语 "))
        assertEquals("", normalizeForPreview("   \n  "))
    }

    // --- 原译文行的命中高亮（2026-12-06 用户反馈后加的） -------------------

    @Test
    fun `原译文命中词高亮且文本完整还原`() {
        val segments = buildQuerySegments("Gene Pixiv 里也有 En", "en")
        assertEquals("Gene Pixiv 里也有 En", joined(segments))
        val highlighted = segments.filter { it.isReplacement }
        // 不区分大小写：Gene 的 en + 结尾的 En 都要标。
        assertEquals(listOf("en", "En"), highlighted.map { it.text })
    }

    @Test
    fun `原译文没有命中词时不高亮`() {
        val segments = buildQuerySegments("シーンピクシブ", "en")
        assertEquals(1, segments.size)
        assertFalse(segments[0].isReplacement)
    }

    @Test
    fun `查找词为空时原译文整句不高亮`() {
        val segments = buildQuerySegments("Gene Pixiv", "")
        assertEquals(1, segments.size)
        assertFalse(segments[0].isReplacement)
        assertEquals("Gene Pixiv", segments[0].text)
    }

    @Test
    fun `原译文高亮处数封顶后文本仍然完整`() {
        val text = "enen".repeat(15) // 30 处 en
        val segments = buildQuerySegments(text, "en", maxHighlights = 20)
        assertEquals(text, joined(segments))
        assertEquals(20, segments.count { it.isReplacement })
    }
}
