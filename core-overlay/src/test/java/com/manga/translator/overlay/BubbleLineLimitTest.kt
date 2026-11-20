package com.manga.translator.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拟合行数上限（2026-11-20）：真机「净化。」渲成「净 / 化。」、「别那么死板嘛。」被排成
 * 「别那么死 / 板嘛。」—— 根因是字号拟合允许的行数由框高推算，跟原文行数无关。
 */
class BubbleLineLimitTest {

    @Test
    fun preferredMaxLines_followsSourceLinesWhenBoxAllows() {
        // 原文 1 行、框高允许 5 行 → 只给 1 行（净化。不许折成两行）
        assertEquals(1, BubbleLineLimit.preferredMaxLines(1, 5, vertical = false))
        // 原文 2 行 → 给 2 行
        assertEquals(2, BubbleLineLimit.preferredMaxLines(2, 5, vertical = false))
    }

    @Test
    fun preferredMaxLines_neverExceedsBoxLimit() {
        // 原文 4 行但框只够 2 行：不能让拟合去追一个画不下的行数
        assertEquals(2, BubbleLineLimit.preferredMaxLines(4, 2, vertical = false))
        // 行数异常（0/负数）也不能给 0 行
        assertEquals(1, BubbleLineLimit.preferredMaxLines(0, 3, vertical = false))
    }

    @Test
    fun preferredMaxLines_leavesVerticalAlone() {
        assertEquals(5, BubbleLineLimit.preferredMaxLines(1, 5, vertical = true))
    }

    @Test
    fun keepsStrictLimit_whenFontBarelyShrinks() {
        // 守住原文行数只损失 10% 字号 → 守住（一行优先）
        assertTrue(BubbleLineLimit.keepsStrictLimit(truncated = false, strictSizeSp = 27f, looseSizeSp = 30f))
    }

    @Test
    fun keepsStrictLimit_whenChineseWiderThanKorean() {
        // 2026-11-20 晚最终口径：**字号优先**。守行数的代价 ≤10% 才让路。
        // 22.5/30 = 0.75、21/30 = 0.70 都超过一成代价 → 放开行数（历史上这里判 true，
        // 代价是字号被砍到七折，用户当场回「但是字号也有问题啊」）。
        assertFalse(BubbleLineLimit.keepsStrictLimit(truncated = false, strictSizeSp = 22.5f, looseSizeSp = 30f))
        assertFalse(BubbleLineLimit.keepsStrictLimit(truncated = false, strictSizeSp = 21f, looseSizeSp = 30f))
        assertFalse(BubbleLineLimit.keepsStrictLimit(truncated = false, strictSizeSp = 18.6f, looseSizeSp = 30f))
        // 27.9/30 = 0.93 ≥ 0.90 → 代价可接受，守行数。
        assertTrue(BubbleLineLimit.keepsStrictLimit(truncated = false, strictSizeSp = 27.9f, looseSizeSp = 30f))
        // 26.9/30 ≈ 0.897 < 0.90 → 差一点点就放开。
        assertFalse(BubbleLineLimit.keepsStrictLimit(truncated = false, strictSizeSp = 26.9f, looseSizeSp = 30f))
    }

    @Test
    fun keepsStrictLimit_whenFontShrinksTooMuch() {
        // 守住要缩到 55%（译文比原文长很多）→ 放开行数，别把字缩成蚂蚁
        assertFalse(BubbleLineLimit.keepsStrictLimit(truncated = false, strictSizeSp = 16.5f, looseSizeSp = 30f))
    }

    @Test
    fun keepsStrictLimit_shortTextUsesSameRatioNow() {
        // 历史：短译文曾容忍缩到一半（0.50）。2026-11-20 晚统一到 0.90 ——
        // 「短句换行难看」不值得用一半的字号去换。
        assertTrue(
            BubbleLineLimit.keepsStrictLimit(
                truncated = false,
                strictSizeSp = 27.5f,
                looseSizeSp = 30f,
                shortText = true
            )
        )
        assertFalse(
            BubbleLineLimit.keepsStrictLimit(
                truncated = false,
                strictSizeSp = 15f,
                looseSizeSp = 30f,
                shortText = true
            )
        )
    }

    @Test
    fun keepsStrictLimit_rejectsTruncated() {
        assertFalse(BubbleLineLimit.keepsStrictLimit(truncated = true, strictSizeSp = 30f, looseSizeSp = 30f))
    }
}
