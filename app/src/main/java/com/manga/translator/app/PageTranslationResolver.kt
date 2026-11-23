package com.manga.translator.app

import android.util.Base64
import com.manga.translator.store.AppSettings
import com.manga.translator.store.GlossaryEntry
import com.manga.translator.store.SentenceTranslationUpdate
import com.manga.translator.store.TranslationHistoryEntry
import com.manga.translator.store.TranslationOriginContext
import com.manga.translator.store.TranslationPageRunStats
import com.manga.translator.translate.Bubble
import com.manga.translator.translate.CjkJoinerWhitespace
import com.manga.translator.translate.CrossBubbleContinuation
import com.manga.translator.translate.GlossaryFingerprint
import com.manga.translator.translate.NonTranslatableText
import com.manga.translator.translate.TranslationResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * 句子级翻译解析器（2026-09-28 自 [TranslateOrchestrator] 抽出，逻辑不变）。
 *
 * 职责：缓存查找（精确/压缩/模糊）→ 引擎分发（ML Kit 本地 / 百度 / 云端 OpenAI 兼容）→
 * 缓存回写 → 翻译历史异步写入。悬浮球链路与内嵌浏览器链路共用，保证两种入口
 * 的译文、缓存、术语表行为完全一致。
 */
class PageTranslationResolver(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    suspend fun resolveTranslations(
        bubbles: List<Bubble>,
        settings: AppSettings,
        translateKey: String,
        pageHash: String,
        glossaryEntries: List<GlossaryEntry>,
        timer: TranslationTimer,
        onTranslatorDownloading: ((Boolean) -> Unit)? = null,
        /**
         * 翻译历史页面缩略图的源图（2026-11-02）。
         *
         * 网页链路传拼接图 + [thumbnailCropTopPx]/[thumbnailCropHeightPx] 裁出当前页；
         * 悬浮球链路传整张截图（裁剪参数默认 0/0）；网页文字翻译没有图，传 null。
         * 只在「翻译历史 → 保存页面缩略图」打开时才会真正生成。
         */
        thumbnailSource: android.graphics.Bitmap? = null,
        thumbnailCropTopPx: Int = 0,
        thumbnailCropHeightPx: Int = 0,
        /**
         * 本次翻译的页面现场（2026-11-02）：来源标签、URL、标题、页码、运行 id。
         * 由调用方显式传入，避免全局变量在并发/切页时互相覆盖。
         */
        origin: TranslationOriginContext = TranslationOriginContext()
    ): TranslationOutcome {
        val originLabel = origin.label.trim()
        // 源语言：2026-11-01 起网页可自动检测，但 auto 在 EmbeddedBrowserScreen 里已经
        // 解析成具体语言后才传入（页面语言冻结 / 首页回退）。这里不再二次识别，
        // 首页与悬浮球链路也始终是用户配置的具体语言。
        val effective = settings
        // 2026-10-18（用户选 A）：整页台词作为上下文（含缓存命中、本次不翻的句子）。
        // 缓存命中句以前根本不会送给模型，模型只能看到半页碎句，这是「不流畅」的来源之一。
        // 阅读顺序沿用调用方给的 bubbles 顺序（浏览器链路是文档序，截图链路是 OCR 序）。
        val pageContext = bubbles.map { it.originalText }
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotEmpty() }
        // 术语表只读一次：提示词注入、句子缓存指纹、历史 key 都用同一份快照。
        val glossaryPairs = glossaryEntries.map { it.source to it.target }
        // 跨气泡连句标记（2026-11-19）：按整页阅读顺序算一遍，缓存未命中子集再按下标取。
        // 归一化口径与送翻文本一致（连续空白折成单空格），保证下标对齐。
        val pageContinuationFlags = CrossBubbleContinuation.continuationFlags(
            bubbles.map { it.originalText.trim().replace(Regex("\\s+"), " ") },
            effective.sourceLanguage
        )
        val sentenceRepo = ServiceLocator.sentenceTranslationRepository
        timer.mark("cache_lookup_start", "bubbles=${bubbles.size}")
        val (translatedByOriginal, missing, missingIndices, cacheStats) = withContext(ioDispatcher) {            val map = hashMapOf<String, String>()
            val miss = mutableListOf<Bubble>()
            val missIndices = mutableListOf<Int>()
            var exactHits = 0
            var compactHits = 0
            var fuzzyHits = 0
            var skipped = 0
            var glossaryStale = 0
            bubbles.forEachIndexed { index, bubble ->
                val original = bubble.originalText
                if (NonTranslatableText.isNonTranslatable(original)) {
                    // 语言中立内容（纯数字/时间/URL/符号等）不调用翻译引擎，原样展示且不入缓存。
                    // （2026-11-12 晚曾试过把省略号形态归一成「……」，用户裁定撤回：句中省略号
                    //  由译文本身携带，单独归一反而改掉了原样展示的口径。）
                    map[original] = original
                    skipped += 1
                    return@forEachIndexed
                }
                val lookup = sentenceRepo.lookup(
                    effective.sourceLanguage,
                    effective.targetLanguage,
                    original,
                    glossaryFingerprint = GlossaryFingerprint.relevant(original, glossaryPairs),
                    originPageHash = pageHash,
                    originLabel = originLabel
                )
                when (lookup.matchKind) {
                    com.manga.translator.store.SentenceCacheMatchKind.EXACT -> {
                        map[original] = foldCachedTranslation(lookup.translatedText!!, bubble)
                        exactHits += 1
                    }

                    com.manga.translator.store.SentenceCacheMatchKind.COMPACT -> {
                        map[original] = foldCachedTranslation(lookup.translatedText!!, bubble)
                        compactHits += 1
                    }

                    com.manga.translator.store.SentenceCacheMatchKind.FUZZY -> {
                        map[original] = foldCachedTranslation(lookup.translatedText!!, bubble)
                        fuzzyHits += 1
                    }

                    null -> {
                        if (lookup.staleGlossary) glossaryStale += 1
                        miss += bubble
                        missIndices += index
                    }
                }
            }
            Quad(
                map,
                miss,
                missIndices,
                TranslationCacheStats(
                    exact = exactHits,
                    compact = compactHits,
                    fuzzy = fuzzyHits,
                    skipped = skipped,
                    total = bubbles.size,
                    glossaryStale = glossaryStale
                )
            )
        }
        timer.mark(
            "sentence_cache",
            "exact=${cacheStats.exact} compact=${cacheStats.compact} fuzzy=${cacheStats.fuzzy} " +
                "skipped=${cacheStats.skipped} glossary_stale=${cacheStats.glossaryStale} " +
                "missing=${missing.size} total=${cacheStats.total}"
        )

        // 跨页连句（2026-11-19）：上一页末尾的 cont 片段（CrossPageTailStore）作为 "prev"
        // 附加到本页第一个气泡（阅读顺序首行，且必须在本批未命中里）。整页全缓存命中、
        // 首句语言中立、或首句与尾巴是同一句（连续截图重叠）时不附加。仅云端引擎消费。
        val cloudEngine = com.manga.translator.store.TranslateEngine.fromId(effective.translateEngine) ==
            com.manga.translator.store.TranslateEngine.CLOUD
        var prevLine: Pair<Int, String>? = null
        var prevRawForCache: String? = null
        if (cloudEngine && bubbles.isNotEmpty() && missingIndices.firstOrNull() == 0) {
            val firstNormalized = bubbles[0].originalText.trim().replace(Regex("\\s+"), " ")
            val nowMs = System.currentTimeMillis()
            val tail = CrossPageTailStore.peek(origin.kind, originLabel, nowMs)
            if (tail != null && firstNormalized.isNotEmpty() && tail.normalized != firstNormalized) {
                CrossPageTailStore.consume(origin.kind, originLabel, nowMs)
                prevLine = 0 to tail.normalized
                prevRawForCache = tail.raw
                timer.mark("cross_page_prev", "attached chars=${tail.normalized.length}")
            }
        }

        // 本页尾巴（2026-11-19）：末句语义未完结 = 话连着下一页，存进 CrossPageTailStore；
        // 完结 = 清掉旧尾巴。注意不能用 pageContinuationFlags[lastIndex] —— 那个对末行
        // 恒为 false（页内没有「下一行」），这里要单独按句末形态判断。所有出口都调用。
        fun updateCrossPageTail() {
            if (!cloudEngine || bubbles.isEmpty()) return
            val lastBubble = bubbles.last()
            val lastNormalized = lastBubble.originalText.trim().replace(Regex("\\s+"), " ")
            if (CrossBubbleContinuation.isSentenceIncomplete(lastNormalized, effective.sourceLanguage)) {
                CrossPageTailStore.put(
                    kind = origin.kind,
                    label = originLabel,
                    raw = lastBubble.originalText,
                    normalized = lastNormalized,
                    nowMs = System.currentTimeMillis()
                )
            } else {
                CrossPageTailStore.clear(origin.kind, originLabel)
            }
        }

        // 页面级历史（2026-11-02）：无论新翻、全缓存还是失败都记录，按页历史才有完整现场。
        // 2026-11-12 起记录时机挪到各出口：台词行 [contextLines]（跨页上下文的数据源）
        // 要拿到**最终译文**才能组装；失败时传空，仓库会保留旧值而不是灌进「原文=>原文」。
        suspend fun recordPageHistory(finalLines: List<String>) {
            withContext(ioDispatcher) {
                runCatching {
                    ServiceLocator.translationPageRepository.record(
                        pageHash = pageHash,
                        context = origin,
                        stats = TranslationPageRunStats(
                            sentenceCount = bubbles.size,
                            newCount = missing.size,
                            cacheHitCount = cacheStats.hitCount,
                            exactCount = cacheStats.exact,
                            compactCount = cacheStats.compact,
                            fuzzyCount = cacheStats.fuzzy,
                            skippedCount = cacheStats.skipped,
                            glossaryStaleCount = cacheStats.glossaryStale
                        ),
                        sourceLanguage = effective.sourceLanguage,
                        targetLanguage = effective.targetLanguage,
                        ocrEngine = settings.ocrEngine,
                        translateEngine = settings.translateEngine,
                        translateProvider = settings.translateProvider,
                        translateModel = settings.translateModel,
                        contextLines = finalLines
                    )
                }.onFailure {
                    android.util.Log.w(
                        "TranslationHistory",
                        "page_record_fail page=$pageHash reason=${it.message?.take(80)}"
                    )
                }
            }
        }

        // 展示用「翻译历史」（2026-11-23 修：原先只有真调 AI 的那一次才写）。
        //
        // 现场（用户「我发现截页的处理没有历史记录哎」，实测 8 条截图页记录里 7 条有历史）：
        // 同一张截图第二次翻译时整页命中句子缓存，走下面的早退出分支，旧代码只写「按页历史」
        // 不写这一条 —— 于是这一页在「翻译历史」列表里看起来从来没翻过。
        //
        // 去重口径 = pageHash + translateFingerprint：内容完全一样，重复翻只该让那一页
        // 「还是那一条」而不是在列表里堆出一排一模一样的记录（用户要的是「这页翻过」，
        // 不是「翻过几次」）。真实内容变化（换引擎/换语言/改术语表）指纹就变了，照常新增。
        fun recordTranslationHistory(finalResult: TranslationResult) {
            ServiceLocator.appScope.launch {
                runCatching {
                    val fingerprint = translateKey
                    val existing = ServiceLocator.translationHistoryRepository.findByPageHash(pageHash)
                    if (existing != null && existing.translateFingerprint == fingerprint) {
                        android.util.Log.d(
                            "TranslationHistory",
                            "history_skip reason=duplicate page=$pageHash entry=${existing.id}"
                        )
                        return@launch
                    }
                    val now = System.currentTimeMillis()
                    ServiceLocator.translationHistoryRepository.add(
                        TranslationHistoryEntry(
                            id = "h${now}_${fingerprint.take(8)}",
                            timestampMs = now,
                            pageHash = pageHash,
                            sourceLanguage = effective.sourceLanguage,
                            targetLanguage = effective.targetLanguage,
                            translateFingerprint = fingerprint,
                            bubblesJson = serializeResult(finalResult)
                        )
                    )
                }
            }
        }

        // 页面快照（2026-11-02）：按页历史要能回看原图，这个动作与「这次有没有新句子」无关
        // —— 即使整页命中句子缓存，也要给这一页留下缩略图。
        // 源图在调用方返回后会被回收，所以缩略图必须在这里同步生成（IO 线程）；
        // 落盘放到 appScope，不阻塞翻译返回。
        if (thumbnailSource != null && ServiceLocator.settingsRepository.isHistorySnapshotEnabled()) {
            val snapshotImage = withContext(ioDispatcher) {
                runCatching {
                    HistorySnapshotFactory.create(
                        source = thumbnailSource,
                        cropTopPx = thumbnailCropTopPx,
                        cropHeightPx = thumbnailCropHeightPx
                    )
                }.onFailure {
                    android.util.Log.w(
                        "HistorySnapshot",
                        "snapshot_skip reason=${it.message?.take(80)}"
                    )
                }.getOrNull()
            }
            if (snapshotImage != null) {
                val bubblesJson = serializeSnapshotGeometry(bubbles)
                ServiceLocator.appScope.launch {
                    runCatching {
                        ServiceLocator.pageSnapshotRepository.put(
                            pageHash = pageHash,
                            originLabel = originLabel,
                            bubblesJson = bubblesJson,
                            image = snapshotImage
                        )
                    }.onFailure {
                        android.util.Log.w(
                            "HistorySnapshot",
                            "snapshot_store_fail reason=${it.message?.take(80)}"
                        )
                    }
                }
            }
        }

        if (missing.isEmpty()) {
            timer.mark("translate_response", "sentence_cache_hit=true cached=${translatedByOriginal.size}")
            // 全缓存命中也会更新「本页出现/命中次数」，这里立即落盘一次。
            withContext(ioDispatcher) { sentenceRepo.flushStats() }
            recordPageHistory(buildContextLines(bubbles, translatedByOriginal))
            updateCrossPageTail()
            val cachedResult = TranslationResult(
                bubbles.map { bubble ->
                    bubble.copy(translatedText = translatedByOriginal[bubble.originalText] ?: bubble.originalText)
                }
            )
            // 全缓存命中也要在「翻译历史」里留一条（2026-11-23）—— 见 recordTranslationHistory。
            recordTranslationHistory(cachedResult)
            return TranslationOutcome(
                result = cachedResult,
                warningMessage = null,
                cacheStats = cacheStats
            )
        }

        val fresh = runCatching {
            timer.mark(
                "translate_context",
                "page=${pageContext.size} missing=${missing.size} " +
                    "cached=${cacheStats.hitCount} skipped=${cacheStats.skipped} " +
                    "glossary=${glossaryPairs.size} " +
                    "glossary_fp=${GlossaryFingerprint.active(glossaryPairs).take(12)}"
            )
            // 唯一阶段 tag：OCR 与翻译都曾用 request_send/response_ok，summary 会把 OCR 的
            // 时间戳覆盖掉，导致 translate_ms 永远为 0（2026-11-02 真机日志发现）。
            timer.mark("translate_start", "missing=${missing.size} total=${bubbles.size}")
            timer.mark("request_send", "stage=translate missing=${missing.size} total=${bubbles.size}")
            // 跨页上下文（2026-11-12，参考 BallonsTranslator「+翻译历史」）：云端引擎 +
            // 开关开启时，取最近几页**已定稿**的台词注入提示词，统一人名/代词/语气。
            // 只影响缓存未命中的新句；按站点（label）/来源类型隔离，不跨作品串剧情。
            val historyContext = if (
                ServiceLocator.settingsRepository.isTranslationHistoryContextEnabled() &&
                com.manga.translator.store.TranslateEngine.fromId(effective.translateEngine) ==
                    com.manga.translator.store.TranslateEngine.CLOUD
            ) {
                withContext(ioDispatcher) {
                    runCatching {
                        ServiceLocator.translationPageRepository.recentHistoryLines(
                            excludePageHash = pageHash,
                            sourceLanguage = effective.sourceLanguage,
                            targetLanguage = effective.targetLanguage,
                            preferLabel = originLabel,
                            kind = origin.kind
                        )
                    }.getOrElse { emptyList() }
                }
            } else {
                emptyList()
            }
            timer.mark(
                "history_context",
                "lines=${historyContext.size} chars=${historyContext.sumOf { it.length }}"
            )
            // 带图翻译（2026-11-12，参考 manga-image-translator chatgpt_2stage 的
            // stage2_send_image）：开关开启 + 云端引擎时，把当前页图像随翻译请求发出，
            // 让模型看到说话人/场景/拟声词样式。图像源与历史缩略图同源 ——
            // thumbnailSource + 裁剪参数描述的就是「这一页」；网页文字链路无图。
            val pageImageDataUrl = if (
                ServiceLocator.settingsRepository.isTranslationVisionContextEnabled() &&
                com.manga.translator.store.TranslateEngine.fromId(effective.translateEngine) ==
                    com.manga.translator.store.TranslateEngine.CLOUD &&
                thumbnailSource != null && !thumbnailSource.isRecycled
            ) {
                withContext(ioDispatcher) {
                    val cropped = runCatching {
                        cropPage(thumbnailSource, thumbnailCropTopPx, thumbnailCropHeightPx)
                    }.getOrNull()
                    val encoded = cropped?.let {
                        runCatching {
                            ServiceLocator.encodeBitmapForVision(
                                it,
                                maxPixels = TRANSLATE_VISION_MAX_PIXELS,
                                quality = 75
                            )
                        }.onFailure { err ->
                            timer.mark("vision_context_encode_fail", "reason=${err.message?.take(60)}")
                        }.getOrNull()
                    }
                    if (cropped != null && cropped !== thumbnailSource && !cropped.isRecycled) {
                        cropped.recycle()
                    }
                    encoded
                }
            } else {
                null
            }
            timer.mark("vision_context", "on=${pageImageDataUrl != null}")
            val (translated, fallbackHint, prevImproved) = withContext(ioDispatcher) {
                translateMissing(
                    settings = effective,
                    texts = missing.map { it.originalText.replace(Regex("\\s+"), " ").trim() },
                    glossaryEntries = glossaryEntries,
                    timer = timer,
                    onTranslatorDownloading = onTranslatorDownloading,
                    pageContext = pageContext,
                    historyContext = historyContext,
                    pageImageDataUrl = pageImageDataUrl,
                    // 跨气泡连句标记（2026-11-19）：按缓存未命中句在整页里的下标取。
                    continuationFlags = missingIndices.map { pageContinuationFlags[it] },
                    // 跨页连句（2026-11-19）：上一页末尾片段附到本页第一个气泡。
                    prevLine = prevLine
                )
            }
            timer.mark("response_ok", "stage=translate count=${translated.size}")
            timer.mark("translate_response", "count=${translated.size}")
            val result = withContext(ioDispatcher) {
                val updates = ArrayList<SentenceTranslationUpdate>(missing.size)
                missing.forEachIndexed { index, bubble ->
                    // 译文归一化空白（\n/多余空格→单空格），避免 LLM 返回的换行
                    // 残留到渲染显示（如「超越……留下深刻印象\n以至于」）。
                    // 2026-11-22：CJK 邻接的空格不是词界，是 OCR 行拼接/模型行形的残留
                    // （「定不久后 海上」「什 么事。」），入库前一并去掉；
                    // 拉丁/谚文词间空格保留（CjkJoinerWhitespace 口径）。
                    val value = translated.getOrElse(index) { bubble.originalText }
                        .ifBlank { bubble.originalText }
                        .replace(Regex("\\s+"), " ").trim()
                        .let(CjkJoinerWhitespace::strip)
                    translatedByOriginal[bubble.originalText] = value
                    // 2026-10-31：带上来源标签与页面标识，句子历史页据此显示「来自哪、哪一页」。
                    updates += SentenceTranslationUpdate(
                        sourceLanguage = effective.sourceLanguage,
                        targetLanguage = effective.targetLanguage,
                        originalText = bubble.originalText,
                        translatedText = value,
                        originLabel = originLabel,
                        originPageHash = pageHash,
                        // 这句原文实际命中的术语指纹：术语内容一变，这条缓存自动失效。
                        glossaryFingerprint = GlossaryFingerprint.relevant(
                            bubble.originalText,
                            glossaryPairs
                        )
                    )
                }
                // 跨页 prev 半句（2026-11-19）：模型给了上一页片段的整句拆分译文时回写
                // 句子缓存（key 用上一页的原文原文）。翻回上一页重截时命中的就是
                // 连贯的前半段；回写失败/模型没给都不影响本页渲染。
                if (prevRawForCache != null && !prevImproved.isNullOrBlank()) {
                    val normalizedPrev = prevImproved.replace(Regex("\\s+"), " ").trim()
                        .let(CjkJoinerWhitespace::strip)
                    val prevRaw = prevRawForCache!!
                    val prevRawNormalized = prevRaw.trim().replace(Regex("\\s+"), " ")
                    if (normalizedPrev.isNotEmpty() && normalizedPrev != prevRawNormalized) {
                        updates += SentenceTranslationUpdate(
                            sourceLanguage = effective.sourceLanguage,
                            targetLanguage = effective.targetLanguage,
                            originalText = prevRaw,
                            translatedText = normalizedPrev,
                            originLabel = originLabel,
                            originPageHash = pageHash,
                            glossaryFingerprint = GlossaryFingerprint.relevant(prevRaw, glossaryPairs)
                        )
                        timer.mark("cross_page_prev_store", "chars=${normalizedPrev.length}")
                    }
                }
                // 一页只落盘一次：旧实现每条 put 都重写整个 JSON（2026-11-02，P3）。
                timer.mark("translate_store_start", "count=${updates.size}")
                sentenceRepo.putAll(updates)
                timer.mark("translate_store_done", "count=${updates.size}")
                // 2026-10-31：原→译成对打印，用来核对「话有没有贴到别的框上」。
                // 只打前 12 对、每侧截 12 字，避免长章节刷屏。
                timer.mark(
                    "translate_pairs",
                    "n=${missing.size} " + missing.take(12).joinToString(" ") { bubble ->
                        "[" + bubble.originalText.replace(Regex("\\s+"), " ").take(12) + "→" +
                            translatedByOriginal[bubble.originalText].orEmpty().take(12) + "]"
                    }
                )
                TranslationResult(
                    bubbles.map { bubble ->
                        bubble.copy(translatedText = translatedByOriginal[bubble.originalText] ?: bubble.originalText)
                    }
                )
            }
            // 翻译成功：带上最终译文记录页面历史（台词行是跨页上下文的数据源）。
            recordPageHistory(buildContextLines(bubbles, translatedByOriginal))
            // 历史记录仅用于展示：异步写入并隔离失败，绝不能影响翻译结果或缓存读取。
            recordTranslationHistory(result)
            TranslationOutcome(result = result, warningMessage = fallbackHint, cacheStats = cacheStats)
        }.getOrElse { err ->
            timer.mark("response_fail", "stage=translate reason=${err.message?.take(80)}")
            timer.mark("translate_response", "failed=${err.message?.take(80)}")
            // 失败也要记录页面现场（统计照写）；台词行传空，仓库保留旧值。
            recordPageHistory(emptyList())
            TranslationOutcome(
                result = TranslationResult(
                    bubbles.map { bubble ->
                        bubble.copy(translatedText = bubble.originalText)
                    }
                ),
                warningMessage = "翻译失败，已显示原文",
                cacheStats = cacheStats
            )
        }
        withContext(ioDispatcher) { sentenceRepo.flushStats() }
        updateCrossPageTail()
        return fresh
    }

    private suspend fun translateMissing(
        settings: AppSettings,
        texts: List<String>,
        glossaryEntries: List<GlossaryEntry>,
        timer: TranslationTimer,
        onTranslatorDownloading: ((Boolean) -> Unit)? = null,
        pageContext: List<String> = emptyList(),
        /** 跨页上下文（2026-11-12）：只有云端分支消费；本地/百度引擎没有提示词概念。 */
        historyContext: List<String> = emptyList(),
        /** 带图翻译（2026-11-12）：当前页 JPEG data URL；只有云端分支消费。 */
        pageImageDataUrl: String? = null,
        /**
         * 跨气泡连句标记（2026-11-19，与 [texts] 等长）：true = 该行话没说完、连着下一行。
         * 只有云端分支消费（DeepSeek 等 LLM 才能整句理解再拆回）；本地/百度引擎逐条硬翻。
         */
        continuationFlags: List<Boolean> = emptyList(),
        /**
         * 跨页连句（2026-11-19）：`(本批下标, 上一页末尾片段原文)`。只有云端分支消费。
         */
        prevLine: Pair<Int, String>? = null
    ): Triple<List<String>, String?, String?> {
        // 本地引擎优先：离线、无网络往返，显著提速。
        // 2026-08-27 用户要求：选择 ML Kit 引擎时失败**不回退云端**，直接显示原文并提示原因。
        val engine = com.manga.translator.store.TranslateEngine.fromId(settings.translateEngine)
        if (engine == com.manga.translator.store.TranslateEngine.ML_KIT) {
            val local = ServiceLocator.localTranslator
            if (local.isSupported(settings.sourceLanguage, settings.targetLanguage)) {
                // 通知 UI：正在下载/加载本地翻译模型（悬浮球显示"正在下载翻译模型"）。
                // 回调会触发悬浮球动画（View.animate 等），必须回到主线程，否则抛
                // "Animators may only be run on Looper threads" 导致整个翻译失败显示原文。
                withContext(Dispatchers.Main) { onTranslatorDownloading?.invoke(true) }
                val outcome = runCatching {
                    local.translate(texts, settings.sourceLanguage, settings.targetLanguage)
                }
                withContext(Dispatchers.Main) { onTranslatorDownloading?.invoke(false) }
                outcome.onSuccess { result ->
                    if (result.size == texts.size) {
                        timer.mark("translate_local", "ok=mlkit count=${result.size} engine=${engine.label}")
                        // 部分失败时失败句为原文，直接返回（缓存层有"译文==原文"保护）。
                        val failedCount = result.zip(texts).count { (t, s) -> t == s && s.isNotBlank() }
                        return Triple(
                            result,
                            if (failedCount > 0) {
                                "本地翻译部分句子未生效（$failedCount/${texts.size} 句已显示原文）"
                            } else {
                                null
                            },
                            null
                        )
                    }
                    timer.mark("translate_local", "ok=mlkit size_mismatch count=${result.size}")
                    return Triple(result, "本地翻译返回数量不符，已显示原文", null)
                }.onFailure { err ->
                    timer.mark("translate_local_fallback", "reason=${err.message?.take(80)}")
                    return Triple(
                        texts,
                        "本地翻译不可用（${err.message?.takeIf { it.isNotBlank() } ?: "无 GMS 或模型下载失败"}），已显示原文",
                        null
                    )
                }
            } else {
                timer.mark("translate_local_skip", "reason=unsupported_pair ${settings.sourceLanguage}->${settings.targetLanguage}")
                return Triple(
                    texts,
                    "本地翻译不支持该语言对（${settings.sourceLanguage}→${settings.targetLanguage}），已显示原文",
                    null
                )
            }
        }

        // 百度翻译引擎：专用接口，整页多句一次请求（<1s），标准版每月免费 500 万字符。
        // 2026-08-27 新增：满足"免费 + 快"诉求；失败直接显示原文并提示，不回退云端。
        if (engine == com.manga.translator.store.TranslateEngine.BAIDU) {
            val appId = settings.baiduTranslateAppId.trim()
            val secretKey = settings.baiduTranslateSecretKey.trim()
            if (appId.isBlank() || secretKey.isBlank()) {
                timer.mark("translate_response", "skipped=missing_baidu_credentials")
                return Triple(texts, "百度翻译未配置 APP ID/密钥，请在翻译设置页填写", null)
            }
            timer.mark("request_send", "stage=translate mode=baidu count=${texts.size}")
            val translated = runCatching {
                ServiceLocator.baiduTranslateClient.translate(
                    appId = appId,
                    secretKey = secretKey,
                    texts = texts,
                    sourceLanguageId = settings.sourceLanguage,
                    targetLanguageId = settings.targetLanguage
                )
            }.getOrElse { err ->
                timer.mark("response_fail", "stage=translate mode=baidu reason=${err.message?.take(80)}")
                return Triple(texts, "百度翻译失败（${err.message?.takeIf { it.isNotBlank() } ?: "网络错误"}），已显示原文", null)
            }
            timer.mark("response_ok", "stage=translate mode=baidu count=${translated.size}")
            return Triple(translated, null, null)
        }

        // 云端引擎：走 OpenAI 兼容 API；未配置云端 API 时直接回显原文。
        if (settings.translateBaseUrl.isBlank() || settings.translateApiKey.isBlank()) {
            timer.mark("translate_response", "skipped=missing_translate_api")
            return Triple(texts, null, null)
        }
        timer.mark(
            "request_send",
            "stage=translate mode=cloud count=${texts.size} " +
                "provider=${settings.translateProvider} thinking=${settings.enableThinking}"
        )
        val cloud = ServiceLocator.visionClient.translateTexts(
            provider = settings.translateProvider,
            baseUrl = settings.translateBaseUrl,
            model = settings.translateModel,
            apiKey = settings.translateApiKey,
            texts = texts,
            sourceLanguageId = settings.sourceLanguage,
            targetLanguageId = settings.targetLanguage,
            enableThinking = settings.enableThinking,
            thinkingBudget = settings.thinkingBudget,
            // 备注随术语一起进提示词（2026-11-12）：性别/称谓提示解决他/她选错。
            glossary = glossaryEntries.map {
                com.manga.translator.translate.GlossaryTerm(
                    source = it.source,
                    target = it.target,
                    note = it.note
                )
            },
            pageContext = pageContext,
            historyContext = historyContext,
            pageImageDataUrl = pageImageDataUrl,
            continuationFlags = continuationFlags,
            prevLine = prevLine
        )
        // 2026-10-14：重试后仍有句子等于原文（解析失败/截断/模型没翻）时给提示，不再静默。
        val failed = cloud.failedIndices.size
        val hint = if (failed > 0) {
            "云端翻译部分句子未生效（$failed/${texts.size} 句已显示原文）"
        } else {
            null
        }
        return Triple(cloud.translations, hint, cloud.prevTranslation)
    }

    /** 带图翻译的图像像素预算：看清说话人/场景即可（OCR 重读用 4MP），省 token 与耗时。 */
    private companion object {
        const val TRANSLATE_VISION_MAX_PIXELS = 1_000_000L
    }

    /** 从整图裁出「当前页」：网页链路 thumbnailSource 是拼接图，要按 top/height 挖出本页。 */
    private fun cropPage(
        source: android.graphics.Bitmap,
        topPx: Int,
        heightPx: Int
    ): android.graphics.Bitmap {
        if (topPx <= 0 && heightPx <= 0) return source
        if (source.width <= 0 || source.height <= 0) return source
        val top = topPx.coerceIn(0, source.height - 1)
        val height = (if (heightPx > 0) heightPx else source.height - top)
            .coerceIn(1, source.height - top)
        return android.graphics.Bitmap.createBitmap(source, 0, top, source.width, height)
    }

    /**
     * 组装当页台词行（`原文 => 译文`，阅读序 = bubbles 顺序），作为跨页上下文的数据源。
     *
     * 译文为空的句子跳过（失败回退句不能进「前情」）；同一句同页出现多次只留一份。
     * 长度/行数截断由仓库侧 [TranslationPageRepository.normalizeContextLines] 统一做。
     */
    private fun buildContextLines(
        bubbles: List<Bubble>,
        translations: Map<String, String>
    ): List<String> = bubbles.mapNotNull { bubble ->
        val original = bubble.originalText.trim().replace(Regex("\\s+"), " ")
        if (original.isEmpty()) return@mapNotNull null
        val translated = (
            translations[bubble.originalText] ?: translations[original]
            )?.trim().orEmpty()
        if (translated.isEmpty()) return@mapNotNull null
        "$original => $translated"
    }.distinct()

    fun buildTranslateKey(
        texts: List<String>,
        settings: AppSettings,
        glossaryEntries: List<GlossaryEntry>
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val normalizedTexts = texts
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotEmpty() }
            .sorted()
        val source = listOf(
            // v4（2026-11-04）：OCR 读序/元素拆分口径变了（视觉行读序、拆分阈值以行高为单位）。
            // 同一句原文可能因为「拆分 + 拼序」不同而含义不同，旧缓存不再复用。
            "translate_v4",
            normalizedTexts.joinToString("\u0001"),
            settings.targetLanguage,
            settings.translateProvider,
            settings.translateBaseUrl,
            settings.translateModel,
            settings.translateApiKey,
            settings.enableThinking.toString(),
            settings.thinkingBudget.toString(),
            GlossaryFingerprint.active(glossaryEntries.map { it.source to it.target })
        ).joinToString("|")
        val bytes = digest.digest(source.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    /**
     * 页面快照只存气泡**几何**（2026-11-02）：标记版画框只需要 x/y/w/h + content 框，
     * 不重复存原文/译文，避免 500 页的索引 JSON 被台词文本撑大。
     */
    private fun serializeSnapshotGeometry(bubbles: List<Bubble>): String {
        val array = JSONArray()
        bubbles.forEach { bubble ->
            array.put(
                JSONObject()
                    .put("x", bubble.x)
                    .put("y", bubble.y)
                    .put("w", bubble.w)
                    .put("h", bubble.h)
                    .put("contentX", bubble.contentX)
                    .put("contentY", bubble.contentY)
                    .put("contentW", bubble.contentW)
                    .put("contentH", bubble.contentH)
            )
        }
        return JSONObject().put("bubbles", array).toString()
    }

    private fun serializeResult(result: TranslationResult): String {
        val array = JSONArray()
        result.bubbles.forEach { bubble ->
            array.put(
                JSONObject()
                    .put("x", bubble.x)
                    .put("y", bubble.y)
                    .put("w", bubble.w)
                    .put("h", bubble.h)
                    .put("contentX", bubble.contentX)
                    .put("contentY", bubble.contentY)
                    .put("contentW", bubble.contentW)
                    .put("contentH", bubble.contentH)
                    .put("bgType", bubble.bgType)
                    .put("originalText", bubble.originalText)
                    .put("translatedText", bubble.translatedText)
                    .put("layout", bubble.layout)
            )
        }
        return JSONObject().put("bubbles", array).toString()
    }
}

data class TranslationOutcome(
    val result: TranslationResult,
    val warningMessage: String?,
    val cacheStats: TranslationCacheStats = TranslationCacheStats(0, 0, 0, 0, 0)
)

/** 缓存查询四元组：原→译映射、未命中句、未命中句在整页的下标（取连句标记用）、命中统计。 */
private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)


data class TranslationCacheStats(
    val exact: Int,
    val compact: Int,
    val fuzzy: Int,
    val skipped: Int,
    val total: Int,
    /** 命中了旧译文但术语指纹已过期、被迫重译的句数（2026-11-02）。 */
    val glossaryStale: Int = 0
) {
    val hitCount: Int get() = exact + compact + fuzzy
}

/**
 * 缓存命中的译文可能带着**旧 OCR 行结构**的硬换行与行拼接空格（2026-11-20/11-22）：
 * 旧链路按源行逐行翻译、用 `\n` 存缓存；现在的链路把原文折成一行送翻、入库前归一化
 * （`译文归一化空白`），所以**新写入的缓存不可能带 `\n`** —— 缓存里的 `\n` 全是旧结构残留。
 *
 * 2026-11-20 版口径是「译文行数**多于**原文行数才折叠，不多于就保留（当作引擎按当前
 * 原文分行的合法形态）」。真机证明这条保留分支是错的（2026-11-22 用户截图）：
 * 「说不 / 定不久后 海上 / 会出 / 什 么事。」—— 旧缓存的行界+空格原样上屏。为什么：
 * 三条渲染链路（`OverlayController.rebalancedBubbleText`、`WebtoonImageTranslator
 * .balancedDrawText`、`mt-overlay-renderer.js formatBalancedLines`）对含 `\n` 的文本
 * **全部放弃重排**、按硬换行原样画（StaticLayout / CSS pre-line 都忠实执行 `\n`），
 * 所谓「交给渲染层的行数守卫重新安排」根本不会发生。同一份残留，翻译侧在折平、
 * 缓存侧在保留、渲染侧在照单全收 —— 就是用户说的「代码在打架」。
 *
 * 口径（2026-11-22 收紧）：缓存译文**只要有硬换行就折叠**（CJK 直接拼接、其他语言用
 * 空格连接），再把 CJK 邻接的行拼接空格清掉（`CjkJoinerWhitespace`）；行结构统一由
 * 渲染层的行数守卫按当前框宽重新安排。纯函数、JVM 可单测（日志在调用方
 * [foldCachedTranslation] 里，这里不碰 android.util.Log）。
 */
internal fun collapseStaleCachedBreaks(translated: String, sourceOriginal: String): String {
    val trimmed = translated.split('\n').map { it.trim() }
    val compact = trimmed.joinToString("")
    val isCjk = Regex("[\\u3400-\\u9FFF\\uAC00-\\uD7A3\\u3040-\\u30FF]").containsMatchIn(compact)
    val folded = if (isCjk) compact else trimmed.filter { it.isNotEmpty() }.joinToString(" ")
    return CjkJoinerWhitespace.strip(folded)
}

/**
 * 缓存命中译文上屏前的统一入口：折叠旧行结构 + 清 CJK 邻接空格，并在**文本真的变了**
 * 时打一条最小诊断日志（排障规则：稳定 Tag，能直接看到旧缓存被怎么改写）。
 * 只在设备运行时走到；JVM 单测直接测 [collapseStaleCachedBreaks]，不经过这里。
 */
private fun foldCachedTranslation(cachedText: String, bubble: Bubble): String {
    val folded = collapseStaleCachedBreaks(cachedText, bubble.originalText)
    if (folded != cachedText) {
        android.util.Log.d(
            "CachedBreakFold",
            "fold_legacy_layout bubble=${bubble.x.toInt()},${bubble.y.toInt()} " +
                "in=${cachedText.replace("\n", "⏎").take(48)} " +
                "out=${folded.take(48)} srcLines=" +
                bubble.originalText.split('\n').count { it.isNotBlank() }
        )
    }
    return folded
}
