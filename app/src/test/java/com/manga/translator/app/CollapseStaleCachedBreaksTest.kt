package com.manga.translator.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 缓存旧行结构的折叠（2026-11-20「净/化。」回潮修复 → 2026-11-22 口径收紧）。
 *
 * 2026-11-22 用户截图「说不 / 定不久后 海上 / 会出 / 什 么事。」证明：渲染层对含 `\n`
 * 的译文**原样硬换行、不重排**（三条链路都放弃含 `\n` 文本的重排），所以旧行结构
 * 只要还在缓存里就会原封不动上屏 —— 「行数不多于原文就保留」的分支已废除：
 * **只要有 `\n` 就折叠**，再把 CJK 邻接的行拼接空格清掉。
 */
class CollapseStaleCachedBreaksTest {

    @Test
    fun collapsesWhenCacheHasMoreLinesThanSource() {
        // 当年源头误读两行（정/화.），译文带 \n 存缓存；现在源头是 1 行
        assertEquals("净化。", collapseStaleCachedBreaks("净\n化。", "정화"))
    }

    @Test
    fun foldsLegacyBreaksEvenWhenLineCountsMatch() {
        // 2026-11-22 口径：译文带 \n 就是旧行结构残留（现行链路送翻前已折成一行，
        // 引擎不可能返回 \n），行数 ≤ 原文行数也不再保留 —— 保留分支会把旧排版
        // 原样搬上屏（真机截图「别说搏斗的痕迹，/就连逃跑的痕迹都没有。」）。
        assertEquals(
            "别说搏斗的痕迹，就连逃跑的痕迹都没有。",
            collapseStaleCachedBreaks(
                "别说搏斗的痕迹，\n就连逃跑的痕迹都没有。",
                "전무홍적은고사하고,\n도주의 흔직조차\n없다."
            )
        )
    }

    @Test
    fun nonCjkJoinsWithSpace() {
        assertEquals("Hello world", collapseStaleCachedBreaks("Hello\nworld", "안녕"))
    }

    @Test
    fun fewerLinesThanSourceStillFolded() {
        // 原「≤ 保留」用例：2 行译文对 3 行原文。旧口径原样返回，现口径照折叠。
        assertEquals("净化。", collapseStaleCachedBreaks("净\n化。", "전무홍적은고사하고,\n도주의 흔직조차\n없다."))
    }

    @Test
    fun foldsLinesAndStripsCjkJoinerSpacesTogether() {
        // 2026-11-22 真机截图整例：旧缓存的行界 + 行拼接空格一起清掉
        assertEquals(
            "说不定不久后海上会出什么事。",
            collapseStaleCachedBreaks(
                "说不\n定不久后 海上\n会出\n什 么事。",
                "近いうちに\n海で何かが\n起こる\nかもしれない。"
            )
        )
    }
}
