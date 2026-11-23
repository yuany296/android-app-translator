package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * CJK 邻接空白清理单测（2026-11-22）。
 *
 * 钉住用户真机截图「定不久后 海上」「什 么事。」：译文里的行拼接空格要被清掉，
 * 而韩文词间空格（어절 띄어쓰기）和中英混排间隔必须原样保留。
 */
class CjkJoinerWhitespaceTest {

    @Test
    fun stripsSpacesBetweenHan() {
        // 用户截图的两处：行拼接/模型行形残留的空格
        assertEquals("定不久后海上", CjkJoinerWhitespace.strip("定不久后 海上"))
        assertEquals("什么事。", CjkJoinerWhitespace.strip("什 么事。"))
        // 整段截图原文（缓存折叠 + strip 的最终效果）
        assertEquals(
            "说不定不久后海上会出什么事。",
            CjkJoinerWhitespace.strip("说不定不久后 海上会出什 么事。")
        )
        // 连续多个空白一起删
        assertEquals("今天很好", CjkJoinerWhitespace.strip("今天  很　\t好"))
    }

    @Test
    fun keepsLatinWordSpaces() {
        assertEquals("hello world", CjkJoinerWhitespace.strip("hello world"))
        assertEquals("hello  world", CjkJoinerWhitespace.strip("hello  world"))
    }

    @Test
    fun keepsLatinCjkBoundaries() {
        // 中英混排的正常间隔（一侧不是 CJK 邻接字符）保留
        assertEquals("iOS 版", CjkJoinerWhitespace.strip("iOS 版"))
        assertEquals("用 iOS 看", CjkJoinerWhitespace.strip("用 iOS 看"))
        // 两侧都是 CJK 的空格照删（版|试 都是汉字）
        assertEquals("iOS 版试用", CjkJoinerWhitespace.strip("iOS 版 试用"))
        // 数字同样保留（「第 1 章」不能变「第1章」—— 那是另一个口径，这里不动）
        assertEquals("第 1 章", CjkJoinerWhitespace.strip("第 1 章"))
    }

    @Test
    fun keepsKoreanWordSpaces() {
        // 谚文刻意不算 CJK 邻接字符：韩文词间空格有语法意义
        assertEquals("안녕 하세요", CjkJoinerWhitespace.strip("안녕 하세요"))
        // 汉字词与谚文之间也保留（한국 人 形态）
        assertEquals("한국인 이다", CjkJoinerWhitespace.strip("한국인 이다"))
    }

    @Test
    fun stripsSpacesAroundKanaAndCjkPunctuation() {
        // 日文同样不该有词间空格
        assertEquals("こんにちは世界", CjkJoinerWhitespace.strip("こんにちは 世界"))
        // CJK 标点两侧也算邻接（……/—— 是 U+2026/U+2014，落在通用标点区间）
        assertEquals("超越……留下深刻印象", CjkJoinerWhitespace.strip("超越…… 留下深刻印象"))
        // ——（U+2014）也在邻接区间内 → 两侧空格删
        assertEquals("世界——你好", CjkJoinerWhitespace.strip("世界 —— 你好"))
        // 全角标点
        assertEquals("你好，世界", CjkJoinerWhitespace.strip("你好， 世界"))
    }

    @Test
    fun keepsNewlinesIntact() {
        // `\n` 的折叠口径归 collapseStaleCachedBreaks，这里不动换行
        assertEquals("说不\n定不久后", CjkJoinerWhitespace.strip("说不\n定不久后"))
    }

    @Test
    fun handlesEmptyAndNoSpaceText() {
        assertEquals("", CjkJoinerWhitespace.strip(""))
        assertEquals("净化。", CjkJoinerWhitespace.strip("净化。"))
    }
}
