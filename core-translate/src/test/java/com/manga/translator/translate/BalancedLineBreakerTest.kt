package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 均衡断行单测（2026-10-14）。
 *
 * 钉住用户真机反馈的两个毛病：
 * - 「讨｜厌它」：断点落在词中间 → 分词单元的边界永不断开；
 * - 「行只有一两个字」：贪心换行的末行孤字 → DP 均衡 + 单单元成行/末行过短罚。
 *
 * 另外钉住标点禁则（行首不出现收尾标点）与「行数不足/已含换行返回 null」。
 */
class BalancedLineBreakerTest {

    /** 注入式分词/测宽（与 Android/ICU 无关）：`|` 分隔词，每字符宽 10。 */
    private val measure: (String) -> Float = { text -> text.length.toFloat() * 10f }
    private val tokenize: (String) -> List<BalancedLineBreaker.Unit> = { text ->
        text.split("|")
            .filter { it.isNotEmpty() }
            .map { BalancedLineBreaker.Unit(it) }
    }

    private fun rows(text: String, lines: Int, maxWidth: Float = 1000f): List<String>? =
        BalancedLineBreaker.breakLines(text, lines, maxWidth, measure, tokenize = { tokenize(it) })

    @Test
    fun breakLines_neverSplitsAUnit() {
        val text = "一二三|四五|六七|八九|十零一"
        val rows = requireNotNull(rows(text, 2))
        assertEquals(2, rows.size)
        assertEquals("一二三四五六七八九十零一", rows.joinToString(""))
        assertTrue(rows.all { it.isNotEmpty() })
    }

    @Test
    fun breakLines_forbidsClosingPunctuationAtLineStart() {
        val rows = requireNotNull(rows("一二三四五|！|六七八九十", 2))
        assertTrue("行首不该是收尾标点：$rows", !rows[1].startsWith("！"))
    }

    @Test
    fun breakLines_prefersBreakingAfterPunctuation() {
        val rows = requireNotNull(rows("今天天气很好|，|我们一起出去玩吧", 2))
        assertTrue("断点应落在逗号之后：$rows", rows[0].endsWith("，"))
    }

    /**
     * 真机 issue①（2026-11-19）：翻译出的**直引号** `'` / `"` 与行首逗号一起漏判，
     * 渲染成 `'伊瑟尔 / ',我身边的 / 银河啊。` —— 行首挂着引号和逗号。
     * 弯引号 `’ ”` 早就在禁则里，直引号是后来补的，这里钉住两条都不许出现在行首。
     */
    @Test
    fun breakLines_forbidsStraightQuoteAtLineStart() {
        val rows = requireNotNull(rows("一二三|',四五|六七", 2))
        assertTrue("行首不该是直引号或逗号：$rows", !rows[1].startsWith("'"))
        assertTrue("行首不该是直引号或逗号：$rows", !rows[1].startsWith(","))
    }

    @Test
    fun breakLines_forbidsStraightDoubleQuoteAtLineStart() {
        val rows = requireNotNull(rows("一二三|\",四五|六七", 2))
        assertFalse("行首不该是直双引号：$rows", rows[1].startsWith("\""))
    }

    @Test
    fun breakLines_balancesInsteadOfLeavingAShortLastLine() {
        val text = (0 until 11).joinToString("|") { "字$it" }
        val rows = requireNotNull(rows(text, 2))
        assertTrue("末行不该只剩一两个字：$rows", rows[1].length >= 4)
    }

    @Test
    fun breakLines_greedyKeepsNaturalRaggedLines() {
        // 无原文行宽比例（2026-11-04）：贪心填行 + 末行孤字修正。
        // 7 个 10px 字、可用宽 60 → 贪心 6/1，修正后 5/2（不再拉平成一样宽）。
        val text = "一|二|三|四|五|六|七"
        val rows = requireNotNull(rows(text, 2, maxWidth = 60f))

        assertEquals(listOf("一二三四五", "六七"), rows)
    }

    @Test
    fun breakLines_followsSourceLineWidthProfile() {
        // 原文行宽比例 [1, 0.35]：末行目标宽度只有首行的三分之一 → 末行明显更短。
        val text = (0 until 11).joinToString("|") { "字$it" }
        val rows = requireNotNull(
            BalancedLineBreaker.breakLines(
                text,
                2,
                1000f,
                measure,
                tokenize = { tokenize(it) },
                lineWidthRatios = floatArrayOf(1f, 0.35f)
            )
        )

        assertTrue("末行应短于首行：$rows", rows[1].length < rows[0].length)
    }

    @Test
    fun lineWidthRatios_requiresMatchingLineCountAndSortsByTop() {
        val boxes = listOf(
            floatArrayOf(10f, 120f, 90f, 140f), // 第二行，宽 80
            floatArrayOf(10f, 100f, 70f, 118f)  // 第一行，宽 60
        )

        val ratios = requireNotNull(BalancedLineBreaker.lineWidthRatios(boxes, 2))

        assertEquals(60f, ratios[0], 0.01f)
        assertEquals(80f, ratios[1], 0.01f)
        assertNull(BalancedLineBreaker.lineWidthRatios(boxes, 3))
        assertNull(BalancedLineBreaker.lineWidthRatios(null, 2))
    }

    @Test
    fun breakLines_rejectsSingleLineAndHardBrokenText() {
        assertNull(BalancedLineBreaker.breakLines("一二三", 1, 500f, measure, tokenize = { tokenize(it) }))
        assertNull(
            BalancedLineBreaker.breakLines("已有\n换行", 2, 500f, measure, tokenize = { tokenize(it) })
        )
    }

    /**
     * 2026-11-22：CJK 邻接的行拼接空格不是词界，断行入口先清掉
     * （真机截图「定不久后 海上」「什 么事。」—— 空格被 sepAfter 原样画进行中）。
     */
    @Test
    fun breakLines_stripsCjkJoinerSpacesBeforeTokenizing() {
        val rows = requireNotNull(
            BalancedLineBreaker.breakLines("一二 三|四五 六|七八 九", 2, 500f, measure, tokenize = { tokenize(it) })
        )
        assertEquals("一二三四五六七八九", rows.joinToString(""))
        assertTrue("行中不该残留空格：$rows", rows.none { it.contains(' ') })
    }

    @Test
    fun breakLines_rejectsWhenThereAreFewerUnitsThanLines() {
        assertNull(
            BalancedLineBreaker.breakLines("一二|三四", 3, 500f, measure, tokenize = { tokenize(it) })
        )
    }

    @Test
    fun countGreedyLines_countsHardLinesAndWraps() {
        val layout = BalancedLineBreaker.countGreedyLines(
            "一二三|四五六|七八九十", 50f, measure, tokenize = { tokenize(it) }
        )
        assertEquals(3, layout)
    }

    @Test
    fun fallbackSegment_splitsCjkPerCharAndLatinBySpace() {
        val units = BalancedLineBreaker.fallbackSegment("你好 world")
        assertEquals(listOf("你", "好", "world"), units.map { it.text })
        assertTrue(units[1].sepAfter == " ")
        assertTrue(units.all { it.wordLike })
    }

    @Test
    fun splitOverwideUnits_splitsLongCjkWordButKeepsLatinWord() {
        val units = listOf(
            BalancedLineBreaker.Unit("这是一个很长的词"),
            BalancedLineBreaker.Unit("unbreakablelongword")
        )
        val split = BalancedLineBreaker.splitOverwideUnits(units, 50f, measure)
        // CJK 拆成单字（8 个字）+ 拉丁词原样 = 9 个单元
        assertEquals(9, split.size)
        assertEquals("unbreakablelongword", split.last().text)
    }

    // ------------------------------------------------------------------
    // 劣质比例守卫（2026-11-19）：真机案例「别说搏斗的痕迹，连逃跑的痕迹都没有。」
    // OCR 在光晕字上多切出窄条行框，比例里混进「只装得下一两个字」的细条，DP 为贴
    // 目标把「连」单独挤成一行。比例里出现这种细条时整组放弃，退回贪心/等分。
    // ------------------------------------------------------------------

    @Test
    fun hasFeasibleTargets_rejectsSliverLine() {
        // 11 个单元、每单元 10px → 平均单元 10px，目标下限 15px。
        // 第二行比例 0.1/2.0 → 目标 5.5px < 15px，整组不可信。
        val widths = List(11) { 10f }
        assertFalse(BalancedLineBreaker.hasFeasibleTargets(floatArrayOf(1f, 0.1f, 0.9f), widths))
    }

    @Test
    fun hasFeasibleTargets_keepsLegitShortLastLine() {
        // 合理的「末行明显更短」（없다. 两三字形态）：末行目标 ≥ 1.5 个平均单元。
        val widths = List(11) { 10f }
        assertTrue(BalancedLineBreaker.hasFeasibleTargets(floatArrayOf(1f, 0.35f), widths))
    }

    @Test
    fun breakLines_sliverRatiosProduceNoSingleUnitLine() {
        // 11 个单字单元断 3 行：带细条比例时回退等分 DP → 4/4/3，任何一行都不是单字。
        val text = "别说搏斗的痕迹连逃跑的"
        val chars = text.map { BalancedLineBreaker.Unit(it.toString()) }
        val result = BalancedLineBreaker.breakLines(
            text,
            lineCount = 3,
            maxWidthPx = 1000f,
            measure = measure,
            tokenize = { chars },
            lineWidthRatios = floatArrayOf(1f, 0.1f, 0.9f)
        )
        requireNotNull(result)
        assertEquals(3, result.size)
        assertTrue(
            "不允许出现单字行：$result",
            result.all { it.length >= 2 }
        )
    }

    @Test
    fun breakLines_feasibleProfiledRatiosStillShapeLines() {
        // 可行的「末行更短」比例仍然生效：末行 ≤ 3 字（不是等分的 6/5）。
        val text = "一二三四五六七八九十零"
        val chars = text.map { BalancedLineBreaker.Unit(it.toString()) }
        val result = BalancedLineBreaker.breakLines(
            text,
            lineCount = 2,
            maxWidthPx = 1000f,
            measure = measure,
            tokenize = { chars },
            lineWidthRatios = floatArrayOf(1f, 0.35f)
        )
        requireNotNull(result)
        assertEquals(2, result.size)
        assertTrue("末行应明显更短：$result", result[1].length <= 3)
    }

    // ------------------------------------------------------------------
    // 省略号不可拆（2026-11-22 用户反馈「省略号太长了，占据了两行」）：
    // 译文「哇……这」在窄框里断成「哇… / …这」，连续省略号被劈到两行。
    // 分词层的连续省略号必须合并成一个单元（与 JS `mergeEllipsisRuns` 同权重）。
    // ------------------------------------------------------------------

    @Test
    fun mergeEllipsisRuns_joinsConsecutiveEllipsisChars() {
        val units = listOf("哇", "…", "…", "这").map { BalancedLineBreaker.Unit(it) }
        val merged = BalancedLineBreaker.mergeEllipsisRuns(units)
        assertEquals(listOf("哇", "……", "这"), merged.map { it.text })
    }

    @Test
    fun mergeEllipsisRuns_keepsNonAdjacentEllipsisApart() {
        val units = listOf("…", "哇", "…").map { BalancedLineBreaker.Unit(it) }
        val merged = BalancedLineBreaker.mergeEllipsisRuns(units)
        assertEquals(3, merged.size)
    }

    @Test
    fun breakLines_neverSplitsEllipsisRunAcrossLines() {
        // 真机现场：内容框只装得下「哇… / …这」时，断点禁止落在两个 … 之间 ——
        // 应该选「哇…… / 这」（哪怕行宽失衡）也不把省略号劈开。
        val chars = "哇……这".map { BalancedLineBreaker.Unit(it.toString()) }
        val result = BalancedLineBreaker.breakLines(
            "哇……这",
            lineCount = 2,
            maxWidthPx = 1000f,
            measure = measure,
            tokenize = { chars }
        )
        requireNotNull(result)
        assertEquals(2, result.size)
        val joined = result.joinToString("")
        assertEquals("哇……这", joined)
        assertFalse(
            "省略号不许跨行：$result",
            result.zipWithNext().any { (line, next) -> line.endsWith("…") && next.startsWith("…") }
        )
    }
}
