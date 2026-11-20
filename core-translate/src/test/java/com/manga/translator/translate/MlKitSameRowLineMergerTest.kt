package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MlKitSameRowLineMerger] 单测（2026-11-20，issue② 终修的源头层）。
 *
 * 现场：爆炸泡（정화.）被切片接缝横切，ML Kit 把一行报成两个纵向重叠的 lineBox，
 * sourceLineCount 被抬成 2 → 短译文「净化。」被强制拆成「净 / 化。」。
 */
class MlKitSameRowLineMergerTest {

    private fun block(text: String, boxes: List<FloatArray>): TextBlock = TextBlock(
        id = 0,
        text = text,
        left = boxes.minOf { it[0] },
        top = boxes.minOf { it[1] },
        right = boxes.maxOf { it[2] },
        bottom = boxes.maxOf { it[3] },
        lineCount = boxes.size,
        lineBoxes = boxes
    )

    @Test
    fun mergesSeamSplitSingleLine() {
        // 真机现场：一行 정화. 被接缝横切后报成两个 lineBox（y 范围几乎重叠、横向紧挨）。
        val source = block(
            text = "정\n화.",
            boxes = listOf(
                floatArrayOf(155f, 250f, 225f, 322f),
                floatArrayOf(228f, 252f, 345f, 325f)
            )
        )
        val merged = MlKitSameRowLineMerger.merge(listOf(source)).single()
        assertEquals("정화.", merged.text)
        assertEquals(1, merged.lineCount)
        assertEquals(1, merged.lineBoxes?.size)
        assertEquals(155f, merged.lineBoxes!![0][0], 0.01f)
        assertEquals(345f, merged.lineBoxes!![0][2], 0.01f)
    }

    @Test
    fun keepsStackedLinesSeparate() {
        // 正常两行：纵向不重叠 → 不归并。
        val source = block(
            text = "너무 딱딱하게\n그러지 마.",
            boxes = listOf(
                floatArrayOf(100f, 100f, 400f, 160f),
                floatArrayOf(120f, 180f, 380f, 240f)
            )
        )
        assertEquals(listOf(source), MlKitSameRowLineMerger.merge(listOf(source)))
    }

    @Test
    fun keepsDistantSameRowFragmentsSeparate() {
        // 同一行但横向隔得很远（两个独立词/两个气泡的碎片）→ 不归并。
        val source = block(
            text = "앗\n쪽",
            boxes = listOf(
                floatArrayOf(100f, 100f, 180f, 200f),
                floatArrayOf(420f, 100f, 500f, 200f)
            )
        )
        assertEquals(listOf(source), MlKitSameRowLineMerger.merge(listOf(source)))
    }

    @Test
    fun keepsDiagonalFragmentsSeparate() {
        // 纵向重叠不足（阶梯排布的拟声词）→ 不归并。
        val source = block(
            text = "하앗\n쪽",
            boxes = listOf(
                floatArrayOf(200f, 100f, 300f, 180f),
                floatArrayOf(320f, 165f, 420f, 245f)
            )
        )
        assertEquals(listOf(source), MlKitSameRowLineMerger.merge(listOf(source)))
    }

    @Test
    fun mergesRowInsideMultilineBlock() {
        // 三行块的第一行被切成两片：归并后 2 行，行结构 = 「정화.⏎안녕」。
        val source = block(
            text = "정\n화.\n안녕",
            boxes = listOf(
                floatArrayOf(155f, 250f, 225f, 322f),
                floatArrayOf(228f, 252f, 345f, 325f),
                floatArrayOf(160f, 340f, 340f, 410f)
            )
        )
        val merged = MlKitSameRowLineMerger.merge(listOf(source)).single()
        assertEquals("정화.\n안녕", merged.text)
        assertEquals(2, merged.lineCount)
        assertEquals(2, merged.lineBoxes?.size)
        // 行序按 top：第一行 = 归并行（y 250），第二行 = 안녕（y 340）。
        assertTrue(merged.lineBoxes!![0][1] < merged.lineBoxes!![1][1])
    }

    @Test
    fun insertsSpaceWhenGapIsWide() {
        // 间隙超过 0.3×行高 = 两个词 → 拼接时补空格。
        val source = block(
            text = "hello\nworld",
            boxes = listOf(
                floatArrayOf(100f, 100f, 180f, 160f),
                floatArrayOf(210f, 100f, 330f, 160f)
            )
        )
        val merged = MlKitSameRowLineMerger.merge(listOf(source)).single()
        assertEquals("hello world", merged.text)
    }

    @Test
    fun skipsBlockWhenTextLinesMismatchBoxes() {
        // 文本行数与 lineBoxes 数对不上 → 绝不猜文本，整块跳过。
        val source = block(
            text = "정화.",
            boxes = listOf(
                floatArrayOf(155f, 250f, 225f, 322f),
                floatArrayOf(228f, 252f, 345f, 325f)
            )
        )
        assertEquals(listOf(source), MlKitSameRowLineMerger.merge(listOf(source)))
    }
}
