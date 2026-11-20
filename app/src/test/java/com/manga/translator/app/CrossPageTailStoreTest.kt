package com.manga.translator.app

import com.manga.translator.store.TranslationPageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 跨页连句尾巴状态（2026-11-19）：上一页末尾的 cont 片段要带到下一页翻译请求里。
 * 钉住三条：按「来源类型+站点」隔离、新鲜度过期、consume 用后即焚。
 */
class CrossPageTailStoreTest {

    private val kind = TranslationPageKind.WEBTOON

    @Test
    fun putThenConsume_returnsTailOnce() {
        CrossPageTailStore.put(kind, "ridibooks", raw = "원문", normalized = "원문", nowMs = 1000L)
        val tail = CrossPageTailStore.consume(kind, "ridibooks", nowMs = 2000L)
        assertEquals("원문", tail?.raw)
        // 用后即焚：第二次取不到。
        assertNull(CrossPageTailStore.consume(kind, "ridibooks", nowMs = 3000L))
    }

    @Test
    fun expiredTail_isDropped() {
        CrossPageTailStore.put(kind, "site-a", raw = "旧残句", normalized = "旧残句", nowMs = 0L)
        // 3 分钟新鲜期之外 → 过期丢弃。
        assertNull(CrossPageTailStore.peek(kind, "site-a", nowMs = CrossPageTailStore.FRESH_MS + 1))
        assertNull(CrossPageTailStore.consume(kind, "site-a", nowMs = CrossPageTailStore.FRESH_MS + 1))
    }

    @Test
    fun tailsAreIsolatedByKindAndLabel() {
        CrossPageTailStore.put(TranslationPageKind.WEBTOON, "site-a", raw = "A", normalized = "A", nowMs = 0L)
        CrossPageTailStore.put(TranslationPageKind.SCREENSHOT, "site-a", raw = "B", normalized = "B", nowMs = 0L)
        CrossPageTailStore.put(TranslationPageKind.WEBTOON, "site-b", raw = "C", normalized = "C", nowMs = 0L)

        assertEquals("A", CrossPageTailStore.peek(TranslationPageKind.WEBTOON, "site-a", nowMs = 1L)?.raw)
        assertEquals("B", CrossPageTailStore.peek(TranslationPageKind.SCREENSHOT, "site-a", nowMs = 1L)?.raw)
        assertEquals("C", CrossPageTailStore.peek(TranslationPageKind.WEBTOON, "site-b", nowMs = 1L)?.raw)

        // consume 只清自己那份。
        CrossPageTailStore.consume(TranslationPageKind.WEBTOON, "site-a", nowMs = 1L)
        assertNull(CrossPageTailStore.peek(TranslationPageKind.WEBTOON, "site-a", nowMs = 1L))
        assertEquals("B", CrossPageTailStore.peek(TranslationPageKind.SCREENSHOT, "site-a", nowMs = 1L)?.raw)
    }

    @Test
    fun labelIsCaseInsensitive() {
        CrossPageTailStore.put(kind, "RidiBooks", raw = "X", normalized = "X", nowMs = 0L)
        assertEquals("X", CrossPageTailStore.peek(kind, "ridibooks", nowMs = 1L)?.raw)
    }
}
