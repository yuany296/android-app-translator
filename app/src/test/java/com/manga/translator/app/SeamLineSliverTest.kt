package com.manga.translator.app

import com.manga.translator.translate.TextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SeamLineSliver] 单测（2026-11-20）。
 *
 * 现场：气泡最后一行被页面分界切掉半截，OCR 把下半截单独报成一个很矮的块
 * → 气泡变成「主体 + 底部小条」两段、两套字号，小条里的半个字还译成乱码。
 */
class SeamLineSliverTest {

    private fun block(
        id: Int,
        text: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        lines: Int = 1
    ) = TextBlock(
        id = id,
        text = text,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        lineCount = lines
    )

    @Test
    fun dropsSliverJustBelowTheSeam() {
        // 行高中位数 = 50；残行只有 20 高，紧贴分界，上方 50 高的那行同一列。
        val seam = 2400f
        val blocks = listOf(
            block(1, "…초상화에서", 100f, 2300f, 500f, 2350f),
            block(2, "쉬고 있어.", 100f, 2358f, 490f, 2408f),
            block(3, "쉬고", 110f, 2410f, 300f, 2430f) // 被切掉的下半截
        )
        val result = SeamLineSliver.dropFragments(blocks, seamPx = seam)
        assertEquals(1, result.dropped.size)
        assertEquals("쉬고", result.dropped.single().text)
        assertTrue(result.kept.none { it.text == "쉬고" })
        assertEquals(2, result.kept.size)
    }

    @Test
    fun keepsCompleteLineThatTouchesTheSeam() {
        // 用户说的「有时候甚至没有截断，只是底部紧贴边界」：整行都在，就不能丢。
        val seam = 2400f
        val blocks = listOf(
            block(1, "…초상화에서", 100f, 2290f, 500f, 2340f),
            block(2, "쉬고 있어.", 100f, 2350f, 490f, 2400f)
        )
        val result = SeamLineSliver.dropFragments(blocks, seamPx = seam)
        assertTrue(result.dropped.isEmpty())
        assertEquals(2, result.kept.size)
    }

    @Test
    fun keepsShortLineFarFromTheSeam() {
        // 矮但离分界远 —— 那是正常的小字（拟声词、标点），不能碰。
        val seam = 2400f
        val blocks = listOf(
            block(1, "본문 첫 줄", 100f, 2000f, 500f, 2050f),
            block(2, "!", 110f, 2060f, 160f, 2080f)
        )
        val result = SeamLineSliver.dropFragments(blocks, seamPx = seam)
        assertTrue(result.dropped.isEmpty())
    }

    @Test
    fun keepsSliverWithoutTallNeighbourAbove() {
        // 上面没有「同一行剩下那部分」→ 它可能就是独立的一小行，不敢丢。
        val seam = 2400f
        val blocks = listOf(
            block(1, "멀리 있는 큰 글자", 100f, 2200f, 500f, 2260f),
            block(2, "쉬고", 110f, 2405f, 300f, 2425f)
        )
        val result = SeamLineSliver.dropFragments(blocks, seamPx = seam)
        assertTrue(result.dropped.isEmpty())
    }

    @Test
    fun keepsMultilineBlockEvenIfShort() {
        val seam = 2400f
        val blocks = listOf(
            block(1, "…초상화에서", 100f, 2300f, 500f, 2350f),
            block(2, "쉬고\n있어", 100f, 2360f, 490f, 2442f, lines = 2)
        )
        val result = SeamLineSliver.dropFragments(blocks, seamPx = seam)
        assertTrue(result.dropped.isEmpty())
    }

    @Test
    fun keepsEverythingWhenThereIsNoSeam() {
        val blocks = listOf(
            block(1, "…초상화에서", 100f, 2300f, 500f, 2350f),
            block(2, "쉬고", 110f, 2405f, 300f, 2425f)
        )
        val result = SeamLineSliver.dropFragments(blocks, seamPx = 0f)
        assertTrue(result.dropped.isEmpty())
        assertEquals(2, result.kept.size)
    }

    @Test
    fun medianLineHeightIgnoresMultiLineBlocks() {
        // 多行块按「块高 ÷ 行数」计入中位数，否则一个 4 行块会把中位数抬到 4 倍。
        val blocks = listOf(
            block(1, "한 줄", 0f, 0f, 100f, 50f),
            block(2, "네\n줄\n짜\n리", 0f, 100f, 100f, 300f, lines = 4)
        )
        assertEquals(50f, SeamLineSliver.medianLineHeight(blocks), 0.01f)
    }
}
