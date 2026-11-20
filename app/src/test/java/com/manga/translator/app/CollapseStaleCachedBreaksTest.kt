package com.manga.translator.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** 缓存旧行结构硬换行的折叠（2026-11-20，「净/化。」两行回潮的缓存侧修复）。 */
class CollapseStaleCachedBreaksTest {

    @Test
    fun collapsesWhenCacheHasMoreLinesThanSource() {
        // 当年源头误读两行（정/화.），译文带 \n 存缓存；现在源头是 1 行
        assertEquals("净化。", collapseStaleCachedBreaks("净\n化。", "정화"))
    }

    @Test
    fun keepsBreaksWhenLineCountsMatch() {
        // 引擎按当前原文（2 行）分行的译文是合法形态，不动
        assertEquals("别说搏斗的痕迹，\n就连逃跑的痕迹都没有。", collapseStaleCachedBreaks(
            "别说搏斗的痕迹，\n就连逃跑的痕迹都没有。", "전무홍적은고사하고,\n도주의 흔직조차\n없다."
        ))
    }

    @Test
    fun nonCjkJoinsWithSpace() {
        assertEquals("Hello world", collapseStaleCachedBreaks("Hello\nworld", "안녕"))
    }

    @Test
    fun fewerLinesThanSourceUntouched() {
        assertEquals("净化。", collapseStaleCachedBreaks("净化。", "전무홍적은고사하고,\n도주의 흔직조차\n없다."))
    }
}
