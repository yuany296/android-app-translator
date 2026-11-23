package com.manga.translator.app

import org.junit.Assert.assertArrayEquals
import org.junit.Test

/**
 * 遮罩逐侧外扩的规则（2026-11-23 用户「这个遮罩应该不按比例外扩。外扩只要几个像素就行」
 * + 「下面那个问号被遮住了一半」）。
 *
 * 三条硬要求：
 * 1. 补得动就补满 —— 收笔/抗锯齿溢出 3px 时，盖板要跟着走到墨迹边上；
 * 2. 补不动就一点都不补 —— 一整行漏认的标点（40px+）不许只盖住上半截；
 * 3. 每侧独立判定 —— 右边有漏认的点不妨碍上沿保持不动。
 */
class GrowMaskSidesTest {

    private val line = floatArrayOf(100f, 200f, 300f, 300f) // 200x100

    @Test
    fun `字脚溢出三个像素时补满`() {
        val ink = floatArrayOf(100f, 200f, 303f, 303f)
        val out = WebtoonImageTranslator.growMaskSides(line, ink, 5f)
        assertArrayEquals(floatArrayOf(100f, 200f, 303f, 303f), out, 0.01f)
    }

    @Test
    fun `下一行标点整块在外时一点都不扩`() {
        // ML Kit 漏认的 `...?` 在行框下方 40px：宁可整块露着，也不许切一半。
        val ink = floatArrayOf(100f, 200f, 300f, 340f)
        val out = WebtoonImageTranslator.growMaskSides(line, ink, 5f)
        assertArrayEquals(line, out, 0.01f)
    }

    @Test
    fun `刚好等于额度时仍然补满`() {
        val ink = floatArrayOf(95f, 195f, 305f, 305f)
        val out = WebtoonImageTranslator.growMaskSides(line, ink, 5f)
        assertArrayEquals(floatArrayOf(95f, 195f, 305f, 305f), out, 0.01f)
    }

    @Test
    fun `超过额度一个像素就整侧不动`() {
        val ink = floatArrayOf(100f, 200f, 300f, 306f)
        val out = WebtoonImageTranslator.growMaskSides(line, ink, 5f)
        assertArrayEquals(line, out, 0.01f)
    }

    @Test
    fun `墨迹落在行框内部时维持原样`() {
        val ink = floatArrayOf(110f, 210f, 290f, 290f)
        val out = WebtoonImageTranslator.growMaskSides(line, ink, 5f)
        assertArrayEquals(line, out, 0.01f)
    }

    @Test
    fun `四侧各自独立判定`() {
        // 右 +4（补）、下 +60（不补）、上/左在行框内（不动）。
        val ink = floatArrayOf(110f, 210f, 304f, 360f)
        val out = WebtoonImageTranslator.growMaskSides(line, ink, 5f)
        assertArrayEquals(floatArrayOf(100f, 200f, 304f, 300f), out, 0.01f)
    }

    @Test
    fun `亚像素抖动不触发外扩`() {
        val ink = floatArrayOf(100f, 200f, 300.4f, 300f)
        val out = WebtoonImageTranslator.growMaskSides(line, ink, 5f)
        assertArrayEquals(line, out, 0.01f)
    }
}
