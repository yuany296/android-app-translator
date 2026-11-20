package com.manga.translator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 跨图复用底部条带的几何判定（2026-11-12「截页的移位」修复）。 */
class StripReusePolicyTest {

    @Test
    fun sameWidthDoesNotNeedRescale() {
        assertFalse(StripReusePolicy.needsRescale(800, 800))
    }

    @Test
    fun differentWidthNeedsRescale() {
        // 广告页/异宽章节：上一张 800px 宽、本图 720px 宽。
        assertTrue(StripReusePolicy.needsRescale(800, 720))
        assertTrue(StripReusePolicy.needsRescale(720, 800))
    }

    @Test
    fun invalidDimensionsDoNotNeedRescale() {
        assertFalse(StripReusePolicy.needsRescale(0, 800))
        assertFalse(StripReusePolicy.needsRescale(800, 0))
        assertFalse(StripReusePolicy.needsRescale(-1, 800))
    }

    @Test
    fun scaledHeightKeepsAspectRatio() {
        // 800×300 → 720 宽：高 = 300*720/800 = 270。
        assertEquals(270, StripReusePolicy.scaledHeight(800, 300, 720))
        // 等宽：原样。
        assertEquals(300, StripReusePolicy.scaledHeight(800, 300, 800))
    }

    @Test
    fun scaledHeightNeverBelowOne() {
        // 极高窄条缩到极宽目标也不会为 0；非法尺寸按守卫返回原值（零高度条带本就是坏输入）。
        assertEquals(1, StripReusePolicy.scaledHeight(8000, 1, 80))
        assertEquals(300, StripReusePolicy.scaledHeight(0, 300, 800))
        assertEquals(0, StripReusePolicy.scaledHeight(800, 0, 800))
    }

    @Test
    fun scaledHeightUsesTruncatingDivisionLikeCropStrip() {
        // 与 cropStrip 的 `stripH * targetWidth / out.width`（整除截断）同口径：
        // 3*720/800 = 2.7 → 2。
        assertEquals(2, StripReusePolicy.scaledHeight(800, 3, 720))
    }
}
