package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 横向 em 口径回归（2026-11-20 第十一轮，修「旁白译文还能再收紧一点」）。
 *
 * 진투 泡真机实测：韩文行墨迹上下极端跨度 120px，横向 em 只有 ~90px ——
 * 墨迹行高当字号基线会把译文放大 1.35 倍（中文按 em 铺满，视觉明显偏大）。
 */
class TextLayoutMetricsEmPitchTest {

    @Test
    fun hangulLineWithComma() {
        // "전무홍적은고사하고," = 9 音节 + ASCII 逗号(0.5) = 9.5 单元
        val em = TextLayoutMetrics.emFromLineInkWidth(877f, "전무홍적은고사하고,")
        assertNotNull(em)
        assertEquals(92.3f, em!!, 1.5f)
    }

    @Test
    fun hangulLineWithSpace() {
        // "도주의 흔직조차" = 7 音节 + 空格(0.5) = 7.5 单元
        val em = TextLayoutMetrics.emFromLineInkWidth(671f, "도주의 흔직조차")
        assertNotNull(em)
        assertEquals(89.5f, em!!, 1.5f)
    }

    @Test
    fun cjkIdeographs() {
        val em = TextLayoutMetrics.emFromLineInkWidth(300f, "净化。")
        assertNotNull(em)
        assertEquals(100f, em!!, 1.0f)
    }

    @Test
    fun latinOnlyLineGivesUp() {
        // 拉丁字符宽度差异大，口径不可靠 → null（调用方保留高度口径）
        assertNull(TextLayoutMetrics.emFromLineInkWidth(300f, "hello world"))
    }

    @Test
    fun tooFewUnitsGivesUp() {
        assertNull(TextLayoutMetrics.emFromLineInkWidth(200f, "다."))
    }

    @Test
    fun twoHangulLineAccepted() {
        // "정화" = 2 单元（门槛 2.0）：爆炸泡单行短句正是 em 偏差最痛的场景
        // （墨迹行高 161px vs em 120px）。
        val em = TextLayoutMetrics.emFromLineInkWidth(240f, "정화")
        assertNotNull(em)
        assertEquals(120f, em!!, 1.0f)
    }

    @Test
    fun hangulDominantMixedLineStillCounts() {
        // 韩文为主、夹两个数字：全宽占比 3/5 = 0.6 → 口径可用
        val em = TextLayoutMetrics.emFromLineInkWidth(400f, "정화야17")
        assertNotNull(em)
        // units = 3×1 + 2×0.5 = 4 → 100
        assertEquals(100f, em!!, 1.5f)
    }

    @Test
    fun approxPairingSplitsByLineWidth() {
        // OCR 没给换行、但给了两个行框（2026-11-20 用户「字号尽量和原图一样」）：
        // 按行宽 600:400 把 10 个字分到两行 → 6/4，两行量出的 em 都是 100。
        val ems = TextLayoutMetrics.estimateLineEmsByWidth(
            text = "가나다라마바사아자차",
            lineWidthsPx = listOf(600f, 400f)
        )
        assertEquals(2, ems.size)
        assertEquals(100f, ems[0], 1.5f)
        assertEquals(100f, ems[1], 1.5f)
    }

    @Test
    fun approxPairingNeedsAtLeastTwoLines() {
        assertEquals(
            0,
            TextLayoutMetrics.estimateLineEmsByWidth("가나다라", listOf(400f)).size
        )
    }

    @Test
    fun approxPairingGivesUpOnTooFewChars() {
        // 2 个字分 3 行：分配没有意义，返回空表，调用方保留高度口径
        assertEquals(
            0,
            TextLayoutMetrics.estimateLineEmsByWidth("가나", listOf(300f, 200f, 100f)).size
        )
    }
}
