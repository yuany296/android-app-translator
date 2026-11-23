package com.manga.translator.translate

import kotlin.math.abs
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 逐行四边形 → 多行块透视四边形（2026-11-21，倾斜文字的透视形变）。
 */
class TextQuadGeometryMergeTest {

    /** 生成一行文字的最小外接矩形四角（TL/TR/BR/BL），倾角 [deg]，行宽 [width]。 */
    private fun lineQuad(left: Float, top: Float, width: Float, height: Float, deg: Float): List<QuadPoint> {
        val theta = Math.toRadians(deg.toDouble())
        val cosT = Math.cos(theta).toFloat()
        val sinT = Math.sin(theta).toFloat()
        fun p(dx: Float, dy: Float) = QuadPoint(
            x = left + dx * cosT - dy * sinT,
            y = top + dx * sinT + dy * cosT
        )
        // 上边从左端到右端；下边同理（相对左上角的局部坐标）。
        return listOf(
            p(0f, 0f), p(width, 0f), p(width, height), p(0f, height)
        )
    }

    @Test
    fun `lines with different tilts produce a trapezoid`() {
        // 首行 12°，末行 3°（透视收敛），中间行 8°。
        val quads = listOf(
            lineQuad(0f, 0f, 420f, 60f, 12f),
            lineQuad(0f, 90f, 500f, 60f, 8f),
            lineQuad(0f, 180f, 560f, 60f, 3f)
        )
        val merged = TextQuadGeometry.mergeLineQuads(quads)
        assertTrue("merged quad should exist", merged != null)
        val top = merged!![1].y - merged[0].y
        val bottom = merged[2].y - merged[3].y
        val topLength = merged[1].x - merged[0].x
        assertTrue("top edge should slope down-right (~12deg)", top > 60f)
        assertTrue("bottom edge should be flatter than the top edge", abs(bottom) < top)
        assertTrue("top edge should keep the line width", topLength > 300f)
    }

    @Test
    fun `order is insensitive to corner ordering`() {
        val first = lineQuad(0f, 0f, 400f, 60f, 10f)
        // 把首行四角打乱（环序旋转）后仍应拼出同样的四边形。
        val shuffled = listOf(first[2], first[3], first[0], first[1])
        val quads = listOf(shuffled, lineQuad(0f, 120f, 480f, 60f, 4f))
        val merged = TextQuadGeometry.mergeLineQuads(quads)
        assertTrue("merged quad should exist for shuffled input", merged != null)
    }

    @Test
    fun `single line cannot form a block quad`() {
        assertNull(TextQuadGeometry.mergeLineQuads(listOf(lineQuad(0f, 0f, 400f, 60f, 8f))))
    }

    @Test
    fun `degenerate lines are rejected`() {
        // 行宽过小（<16px）→ 不合并。
        val tiny = listOf(
            lineQuad(0f, 0f, 10f, 20f, 8f),
            lineQuad(0f, 40f, 12f, 20f, 8f)
        )
        assertNull(TextQuadGeometry.mergeLineQuads(tiny))
    }

    @Test
    fun `corner ordering returns TL TR BR BL`() {
        val ordered = TextQuadGeometry.orderCorners(
            listOf(
                QuadPoint(90f, 34f),
                QuadPoint(14f, 72f),
                QuadPoint(10f, 40f),
                QuadPoint(94f, 66f)
            )
        )
        assertTrue("ordered corners should exist", ordered != null)
        assertTrue("first is TL", ordered!![0].x == 10f)
        assertTrue("second is TR", ordered[1].x == 90f)
        assertTrue("third is BR", ordered[2].y == 66f)
        assertTrue("fourth is BL", ordered[3].y == 72f)
    }
}
