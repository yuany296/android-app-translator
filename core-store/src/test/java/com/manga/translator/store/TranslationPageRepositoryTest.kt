package com.manga.translator.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 页面级翻译历史（2026-11-02「翻译历史尽量详细」）的纯合并/序列化逻辑。 */
class TranslationPageRepositoryTest {

    private val context = TranslationOriginContext(
        kind = TranslationPageKind.WEBTOON,
        label = "lezhin.com",
        url = "https://www.lezhin.com/ko/comic/x/1",
        title = "신의 결 1화",
        pageIndex = 2,
        pageTotal = 20,
        runId = "run-1"
    )

    private fun merge(
        existing: TranslationPageInfo? = null,
        ctx: TranslationOriginContext = context,
        stats: TranslationPageRunStats = TranslationPageRunStats(
            sentenceCount = 8,
            newCount = 5,
            cacheHitCount = 3,
            exactCount = 2,
            compactCount = 1,
            fuzzyCount = 0
        ),
        contextLines: List<String> = emptyList(),
        now: Long = 1000L
    ): TranslationPageInfo = TranslationPageRepository.mergePageInfo(
        existing = existing,
        pageHash = "page-a",
        context = ctx,
        stats = stats,
        sourceLanguage = "ko",
        targetLanguage = "zh-cn",
        ocrEngine = "ml_kit",
        translateEngine = "cloud",
        translateProvider = "openai",
        translateModel = "deepseek-v4.1-flash",
        contextLines = contextLines,
        now = now
    )

    @Test
    fun newPageStoresAllDetailFields() {
        val info = merge()
        assertEquals("page-a", info.pageHash)
        assertEquals(TranslationPageKind.WEBTOON, info.kind)
        assertEquals("lezhin.com", info.label)
        assertEquals("https://www.lezhin.com/ko/comic/x/1", info.url)
        assertEquals("신의 결 1화", info.title)
        assertEquals(2, info.pageIndex)
        assertEquals(20, info.pageTotal)
        assertEquals("ko", info.sourceLanguage)
        assertEquals("zh-cn", info.targetLanguage)
        assertEquals("ml_kit", info.ocrEngine)
        assertEquals("cloud", info.translateEngine)
        assertEquals("deepseek-v4.1-flash", info.translateModel)
        assertEquals(1000L, info.createdAtMs)
        assertEquals(1000L, info.lastTranslatedAtMs)
        assertEquals(1, info.translateCount)
        assertEquals(8, info.sentenceCount)
        assertEquals(5, info.newCount)
        assertEquals(3, info.cacheHitCount)
        assertEquals(2, info.exactCount)
        assertEquals(1, info.compactCount)
        assertEquals(0, info.fuzzyCount)
    }

    @Test
    fun sameRunAccumulatesBatchStatsWithoutBumpingTranslateCount() {
        val first = merge()
        val second = merge(
            existing = first,
            ctx = context.copy(accumulateStats = true),
            stats = TranslationPageRunStats(
                sentenceCount = 4,
                newCount = 2,
                cacheHitCount = 1,
                exactCount = 0,
                compactCount = 1,
                fuzzyCount = 0,
                skippedCount = 1,
                glossaryStaleCount = 1
            ),
            now = 2000L
        )
        assertEquals(12, second.sentenceCount)
        assertEquals(7, second.newCount)
        assertEquals(4, second.cacheHitCount)
        assertEquals(2, second.exactCount)
        assertEquals(2, second.compactCount)
        assertEquals(1, second.skippedCount)
        assertEquals(1, second.glossaryStaleCount)
        assertEquals(1, second.translateCount)
        assertEquals(1000L, second.createdAtMs)
        assertEquals(2000L, second.lastTranslatedAtMs)
    }

    @Test
    fun sameRunRetryReplacesStatsWithoutBumpingTranslateCount() {
        val first = merge()
        val retry = merge(
            existing = first,
            // 条带太短重跑：runId 相同，但不是页面的不同片段，必须覆盖而不是累加。
            ctx = context.copy(accumulateStats = false),
            stats = TranslationPageRunStats(
                sentenceCount = 9,
                newCount = 6,
                cacheHitCount = 3
            ),
            now = 2500L
        )
        assertEquals(9, retry.sentenceCount)
        assertEquals(6, retry.newCount)
        assertEquals(3, retry.cacheHitCount)
        assertEquals(1, retry.translateCount)
        assertEquals(1000L, retry.createdAtMs)
        assertEquals(2500L, retry.lastTranslatedAtMs)
    }

    @Test
    fun differentRunReplacesStatsAndIncrementsTranslateCount() {
        val first = merge()
        val second = merge(
            existing = first,
            ctx = context.copy(runId = "run-2"),
            stats = TranslationPageRunStats(sentenceCount = 6, newCount = 1, cacheHitCount = 5),
            now = 3000L
        )
        assertEquals(6, second.sentenceCount)
        assertEquals(1, second.newCount)
        assertEquals(5, second.cacheHitCount)
        assertEquals(2, second.translateCount)
        assertEquals(1000L, second.createdAtMs)
        assertEquals(3000L, second.lastTranslatedAtMs)
        assertEquals("run-2", second.lastRunId)
    }

    @Test
    fun blankContextFieldsKeepPreviousValues() {
        val first = merge()
        val second = merge(
            existing = first,
            ctx = TranslationOriginContext(kind = TranslationPageKind.UNKNOWN, runId = "run-2"),
            now = 2000L
        )
        assertEquals(TranslationPageKind.WEBTOON, second.kind)
        assertEquals("lezhin.com", second.label)
        assertEquals("https://www.lezhin.com/ko/comic/x/1", second.url)
        assertEquals("신의 결 1화", second.title)
        assertEquals(2, second.pageIndex)
        assertEquals(20, second.pageTotal)
        assertEquals("ko", second.sourceLanguage)
        assertEquals("ml_kit", second.ocrEngine)
    }

    @Test
    fun displayTitleFallsBackInOrder() {
        val base = merge()
        assertEquals("신의 결 1화", base.displayTitle())
        assertEquals(
            "https://www.lezhin.com/ko/comic/x/1",
            base.copy(title = "").displayTitle()
        )
        assertEquals("lezhin.com", base.copy(title = "", url = "").displayTitle())
        assertEquals("页面 page-a", base.copy(title = "", url = "", label = "").displayTitle())
    }

    @Test
    fun storeJsonRoundTripsAllFields() {
        val info = merge()
        val json = TranslationPageRepository.toStoreJson(listOf(info))
        val parsed = TranslationPageRepository.parseEntriesText(json)
        assertEquals(1, parsed.size)
        assertEquals(info, parsed[0])
    }

    @Test
    fun parseEntriesTextIgnoresMalformedAndMissingHash() {
        assertEquals(0, TranslationPageRepository.parseEntriesText("").size)
        assertEquals(0, TranslationPageRepository.parseEntriesText("not json").size)
        val parsed = TranslationPageRepository.parseEntriesText(
            """{"entries":[{"pageHash":""},{"pageHash":"ok","kind":"pixiv","pageIndex":4}]}"""
        )
        assertEquals(1, parsed.size)
        assertEquals(TranslationPageKind.PIXIV, parsed[0].kind)
        assertEquals(4, parsed[0].pageIndex)
    }

    @Test
    fun pruneToLimitKeepsNewestPages() {
        val entries = listOf(
            merge(now = 100L),
            merge(ctx = context.copy(runId = "b"), now = 200L).copy(pageHash = "b"),
            merge(ctx = context.copy(runId = "c"), now = 300L).copy(pageHash = "c")
        )
        val pruned = TranslationPageRepository.pruneToLimit(entries, max = 2)
        assertEquals(2, pruned.size)
        assertEquals("c", pruned[0].pageHash)
        assertEquals("b", pruned[1].pageHash)
    }

    @Test
    fun unknownKindIsParsedAsUnknown() {
        assertEquals(TranslationPageKind.UNKNOWN, TranslationPageKind.fromId(null))
        assertEquals(TranslationPageKind.UNKNOWN, TranslationPageKind.fromId("garbage"))
        assertEquals(TranslationPageKind.WEBPAGE_TEXT, TranslationPageKind.fromId("webpage_text"))
    }

    // ---- 跨页上下文（2026-11-12）：台词行的合并 / 归一化 / 选页 ----

    @Test
    fun contextLinesNewRunOverwritesAndBlankKeepsOld() {
        val first = merge(contextLines = listOf("안녕 => 你好", "잘 가 => 再见"))
        // 新 run（重翻）：覆盖成新的整份台词。
        val rerun = merge(
            existing = first,
            ctx = context.copy(runId = "run-2"),
            contextLines = listOf("다시 만났네 => 又见面了"),
            now = 2000L
        )
        assertEquals(listOf("다시 만났네 => 又见面了"), rerun.contextLines)
        // 翻译失败拿不到最终译文（空列表）：保留旧值，不能把「原文=>原文」灌进历史。
        val failed = merge(
            existing = first,
            ctx = context.copy(runId = "run-3"),
            contextLines = emptyList(),
            now = 3000L
        )
        assertEquals(first.contextLines, failed.contextLines)
    }

    @Test
    fun contextLinesSameRunBatchesAppendAndDedup() {
        val first = merge(contextLines = listOf("첫 줄 => 第一行", "둘째 줄 => 第二行"))
        // 网页文字一次会话分多批（同 runId + accumulateStats）：追加，重复句只留一份。
        val second = merge(
            existing = first,
            ctx = context.copy(accumulateStats = true),
            contextLines = listOf("둘째 줄 => 第二行", "셋째 줄 => 第三行"),
            now = 2000L
        )
        assertEquals(
            listOf("첫 줄 => 第一行", "둘째 줄 => 第二行", "셋째 줄 => 第三行"),
            second.contextLines
        )
    }

    @Test
    fun normalizeContextLinesTrimsCapsAndLimits() {
        val normalized = TranslationPageRepository.normalizeContextLines(
            listOf(
                "  a   b  =>  c  ",
                "",
                (1..200).joinToString("") { "x" }
            ) + (1..100).map { "line$it => 行$it" }
        )
        assertEquals("a b => c", normalized.first())
        assertEquals(160, normalized[1].length)
        assertEquals(60, normalized.size)
    }

    private fun page(
        hash: String,
        label: String,
        at: Long,
        lines: List<String>,
        kind: TranslationPageKind = TranslationPageKind.WEBTOON,
        source: String = "ko",
        target: String = "zh-cn"
    ): TranslationPageInfo = TranslationPageInfo(
        pageHash = hash,
        kind = kind,
        label = label,
        sourceLanguage = source,
        targetLanguage = target,
        lastTranslatedAtMs = at,
        contextLines = lines
    )

    @Test
    fun selectHistoryLinesPrefersSameLabelThenFallsBackToKind() {
        val pool = listOf(
            page("a", "lezhin.com", 100L, listOf("A1 => 甲一")),
            page("b", "ridibooks.com", 200L, listOf("B1 => 乙一")),
            // 同站但语言对不同：不能进上下文。
            page("c", "lezhin.com", 300L, listOf("C1 => 丙一"), source = "en")
        )
        // 同 label 优先：只取 lezhin.com 的页，别站的剧情不串进来。
        assertEquals(
            listOf("A1 => 甲一"),
            TranslationPageRepository.selectHistoryLines(
                pool = pool,
                excludePageHash = "",
                sourceLanguage = "ko",
                targetLanguage = "zh-cn",
                preferLabel = "lezhin.com",
                kind = TranslationPageKind.WEBTOON
            )
        )
        // 当前 label 一条都没有时退回同 kind：截图链路全靠这条（时间正序 = 旧页在前）。
        assertEquals(
            listOf("A1 => 甲一", "B1 => 乙一"),
            TranslationPageRepository.selectHistoryLines(
                pool = pool,
                excludePageHash = "",
                sourceLanguage = "ko",
                targetLanguage = "zh-cn",
                preferLabel = "kakao.com",
                kind = TranslationPageKind.WEBTOON
            )
        )
    }

    @Test
    fun selectHistoryLinesReturnsChronologicalWithinBudget() {
        val old = page("old", "lezhin.com", 100L, listOf("old1 => 旧一", "old2 => 旧二"))
        val mid = page("mid", "lezhin.com", 200L, listOf("mid1 => 中一"))
        val new = page("new", "lezhin.com", 300L, listOf("new1 => 新一"))
        val result = TranslationPageRepository.selectHistoryLines(
            pool = listOf(new, old, mid),
            excludePageHash = "",
            sourceLanguage = "ko",
            targetLanguage = "zh-cn",
            preferLabel = "lezhin.com",
            kind = TranslationPageKind.WEBTOON,
            // 只够 newest 两页（new 12 字 + mid 10 字 = 22 <= 25，old 再加会超）。
            maxChars = 25
        )
        assertEquals(listOf("mid1 => 中一", "new1 => 新一"), result)
    }

    @Test
    fun selectHistoryLinesExcludesCurrentPageAndEmptyPages() {
        val pool = listOf(
            page("cur", "lezhin.com", 300L, listOf("cur1 => 本页")),
            page("blank", "lezhin.com", 200L, emptyList()),
            page("past", "lezhin.com", 100L, listOf("past1 => 前页"))
        )
        assertEquals(
            listOf("past1 => 前页"),
            TranslationPageRepository.selectHistoryLines(
                pool = pool,
                excludePageHash = "cur",
                sourceLanguage = "ko",
                targetLanguage = "zh-cn",
                preferLabel = "lezhin.com",
                kind = TranslationPageKind.WEBTOON
            )
        )
    }

    @Test
    fun selectHistoryLinesTruncatesSingleOversizedPage() {
        val lines = (1..50).map { "line$it => 行$it" }
        val result = TranslationPageRepository.selectHistoryLines(
            pool = listOf(page("only", "lezhin.com", 100L, lines)),
            excludePageHash = "",
            sourceLanguage = "ko",
            targetLanguage = "zh-cn",
            preferLabel = "lezhin.com",
            kind = TranslationPageKind.WEBTOON,
            maxChars = 100
        )
        // 单页超预算：只装前几行，且总字符不超预算。
        assertTrue(result.isNotEmpty())
        assertTrue(result.sumOf { it.length } <= 100)
        assertEquals(lines.take(result.size), result)
    }

    @Test
    fun storeJsonRoundTripsContextLinesAndOldJsonParsesEmpty() {
        val info = merge(contextLines = listOf("안녕 => 你好", "잘 가 => 再见"))
        val parsed = TranslationPageRepository.parseEntriesText(
            TranslationPageRepository.toStoreJson(listOf(info))
        )
        assertEquals(info, parsed[0])
        // 旧记录没有 contextLines 字段：解析成空，不炸。
        val legacy = TranslationPageRepository.parseEntriesText(
            """{"entries":[{"pageHash":"old","kind":"webtoon"}]}"""
        )
        assertEquals(emptyList<String>(), legacy[0].contextLines)
    }

}
