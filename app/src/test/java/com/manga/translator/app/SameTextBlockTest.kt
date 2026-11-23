package com.manga.translator.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「块框和行框并集是不是同一块字」的判据（[WebtoonImageTranslator.sameTextBlock]）。
 *
 * 背景（2026-11-23 用户截图「红框包含了 ……？，但 OCR 识别里没有，译文却有」）：
 * 遮罩要补的正是「块框里有、行框里没有」的那几个点。旧版要求块框**严格包住**行框并集，
 * 真机 35 条 MTMASK 里 30 条被这一条判死 —— 两侧边界差 1px 就整条跳过，标点一个都没补上。
 *
 * 这里的坐标全部取自真机日志，不是编的。
 */
class SameTextBlockTest {

    private fun rect(l: Float, t: Float, r: Float, b: Float) = floatArrayOf(l, t, r, b)

    @Test
    fun `block wider than the line union on the right is the same text`() {
        // 真机 MTMASK：line=467,1321,778,1582 block=467,1320,809,1582
        // 右侧多 31px = 三个点没被 OCR 认出来，正是要补的形状。
        assertTrue(
            WebtoonImageTranslator.sameTextBlock(
                rect(467f, 1321f, 778f, 1582f),
                rect(467f, 1320f, 809f, 1582f)
            )
        )
    }

    @Test
    fun `block smaller than the line union on one side is still the same text`() {
        // 真机 MTMASK：line=330,1065,834,1419 block=313,1045,834,1403
        // 块框上/左更大，下/右反而小 16px —— 严格包含判据在这里必死。
        assertTrue(
            WebtoonImageTranslator.sameTextBlock(
                rect(330f, 1065f, 834f, 1419f),
                rect(313f, 1045f, 834f, 1403f)
            )
        )
    }

    @Test
    fun `sub-pixel difference must not disqualify the block`() {
        // 真机 MTMASK：line=368,693,904,726 block=368,687,904,724（差 2px 就整条跳过）
        assertTrue(
            WebtoonImageTranslator.sameTextBlock(
                rect(368f, 693f, 904f, 726f),
                rect(368f, 687f, 904f, 724f)
            )
        )
    }

    @Test
    fun `neighbour block overlapping less than the threshold is rejected`() {
        // 行框 100x100，块框只压住左下角 60%（60x100）→ 不是同一块字，不能拿它量墨迹。
        assertFalse(
            WebtoonImageTranslator.sameTextBlock(
                rect(100f, 100f, 200f, 200f),
                rect(140f, 100f, 240f, 200f)
            )
        )
    }

    @Test
    fun `disjoint block is rejected`() {
        assertFalse(
            WebtoonImageTranslator.sameTextBlock(
                rect(100f, 100f, 200f, 200f),
                rect(210f, 100f, 300f, 200f)
            )
        )
    }

    @Test
    fun `degenerate line union is rejected`() {
        assertFalse(WebtoonImageTranslator.sameTextBlock(rect(10f, 10f, 10f, 10f), rect(0f, 0f, 50f, 50f)))
    }
}
