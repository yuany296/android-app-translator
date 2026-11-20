package com.manga.translator.overlay.erase.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AotMaskBuilder] 纯逻辑单测（2026-11-20）。
 *
 * mask 的取法直接决定观感：
 * - 只盖笔画（墨迹级）→ 描边字留一圈彩色轮廓（实测踩过）；
 * - 盖成整块矩形 → 覆盖率高，模型只能填平均色，出来是灰块。
 * 所以这里按「行框整块 + 16% 外扩」定稿，闭环验证覆盖率与边距。
 */
class AotMaskBuilderTest {

    private val builder = AotMaskBuilder()

    @Test
    fun noLinesFallsBackToOpencv() {
        val result = builder.build(200, 200, emptyList())
        assertEquals("no_lines", result.skipReason)
        assertTrue(result.data.isEmpty())
    }

    @Test
    fun maskCoversPaddedLineBox() {
        // 行框 40..160 × 40..80（高 40）：padY = 6，padX = 7。
        val result = builder.build(200, 200, listOf(AotRect(40, 40, 160, 80)))
        assertNull(result.skipReason)
        assertEquals(200 * 200, result.data.size)
        // 行框中心必须是洞。
        assertEquals(0xFF, result.data[60 * 200 + 100].toInt() and 0xFF)
        // 外扩后仍在洞内（行框上方 5px 处，行内）。
        assertEquals(0xFF, result.data[35 * 200 + 100].toInt() and 0xFF)
        // 远离行框的位置必须保留。
        assertEquals(0, result.data[5 * 200 + 5].toInt())
        assertTrue("cov=${result.coverage}", result.coverage > 0f)
    }

    @Test
    fun coverageIsReportedForLogging() {
        val result = builder.build(100, 100, listOf(AotRect(10, 10, 90, 30)))
        assertNull(result.skipReason)
        // 80×20 的行 + 外扩 ≈ 94×32 = 3008 / 10000 ≈ 0.30
        assertTrue("cov=${result.coverage}", result.coverage in 0.2f..0.45f)
    }

    @Test
    fun hugeCoverageIsSkippedBecauseModelWouldFillAverageColor() {
        // 整块都是行框 → 覆盖率远超 0.85，模型没有上下文。
        val result = builder.build(100, 100, listOf(AotRect(0, 0, 100, 100)))
        assertNotNull(result.skipReason)
        assertTrue("skip=${result.skipReason}", result.skipReason.orEmpty().startsWith("coverage:"))
        assertTrue(result.coverage > 0.85f)
    }

    @Test
    fun degenerateRoiReturnsEmptyRoi() {
        assertEquals("empty_roi", builder.build(0, 100, listOf(AotRect(0, 0, 10, 10))).skipReason)
        assertEquals("empty_roi", builder.build(100, 0, listOf(AotRect(0, 0, 10, 10))).skipReason)
    }

    @Test
    fun emptyLineRectsAreIgnored() {
        val degenerate = listOf(AotRect(10, 10, 10, 10))
        // 整块模式：空矩形在 union 阶段就被丢掉，等于没有行框。
        assertEquals("no_lines", builder.build(100, 100, degenerate, AotMaskFill.UNION_RECT).skipReason)
        // 逐行模式：逐个矩形填，填不出任何像素。
        assertEquals("empty_mask", builder.build(100, 100, degenerate, AotMaskFill.LINE_BLOCKS).skipReason)
    }

    @Test
    fun multipleLinesUnionIntoOneMask() {
        val result = builder.build(
            200, 200,
            listOf(AotRect(40, 40, 160, 70), AotRect(40, 90, 160, 120))
        )
        assertNull(result.skipReason)
        assertEquals(0xFF, result.data[55 * 200 + 100].toInt() and 0xFF)
        assertEquals(0xFF, result.data[105 * 200 + 100].toInt() and 0xFF)
        assertEquals(0, result.data[5 * 200 + 100].toInt())
        assertEquals(0, result.data[195 * 200 + 100].toInt())
    }

    /**
     * 两种填充模式的核心差别（2026-11-20 用户指定改整块矩形）：
     * 行与行之间的缝隙，逐行模式会**留原像素**——那里正是原文描边/发光的尾巴，
     * 模型会顺着它们按行生成横带，真机上看到的就是一排竖条纹。
     */
    @Test
    fun unionRectAlsoFillsTheGapBetweenLinesWhileLineBlocksLeavesIt() {
        val lines = listOf(AotRect(40, 40, 160, 70), AotRect(40, 120, 160, 150))
        val gapY = 95
        val gapX = 100

        val unionRect = builder.build(200, 200, lines, fill = AotMaskFill.UNION_RECT)
        assertNull(unionRect.skipReason)
        assertEquals(
            "整块矩形必须把行间缝隙也盖住",
            0xFF, unionRect.data[gapY * 200 + gapX].toInt() and 0xFF
        )

        val lineBlocks = builder.build(200, 200, lines, fill = AotMaskFill.LINE_BLOCKS)
        assertNull(lineBlocks.skipReason)
        assertEquals(
            "逐行模式必须保留行间原像素（这是伪影的成因）",
            0, lineBlocks.data[gapY * 200 + gapX].toInt()
        )
        assertTrue(
            "整块覆盖应高于逐行：union=${unionRect.coverage} blocks=${lineBlocks.coverage}",
            unionRect.coverage > lineBlocks.coverage
        )
    }

    @Test
    fun unionRectPadIsBasedOnLineHeightNotBlockHeight() {
        // 10 行密排：矩形高度是行高的 10 倍，若按矩形高度取 16% 会外扩出几十像素、吃掉气泡外画面。
        val lines = (0 until 10).map { index -> AotRect(40, 30 + index * 14, 160, 44 + index * 14) }
        val result = builder.build(400, 400, lines, fill = AotMaskFill.UNION_RECT)
        assertNull(result.skipReason)
        // 行高 14 → 外扩 round(14*0.16)=2；洞应止步于 28 行（30-2）之前。
        assertEquals(0, result.data[27 * 400 + 100].toInt())
        assertEquals(0xFF, result.data[29 * 400 + 100].toInt() and 0xFF)
    }
}
