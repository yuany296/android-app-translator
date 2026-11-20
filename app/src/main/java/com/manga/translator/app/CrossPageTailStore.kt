package com.manga.translator.app

import com.manga.translator.store.TranslationPageKind

/**
 * 跨页连句的「上一页末尾片段」状态（2026-11-19）。
 *
 * 用户案例：一句话拆在两次截图/两页里（上一页末气泡「태양의 신전에서도, 언론에서도」+
 * 下一页首气泡「이 사제의 실종 경우를 모른다니.」）。页内的连句靠 cont 标记解决；
 * 跨页要靠这里把上一页末尾的 cont 片段带到下一页的翻译请求（`"prev"` 字段），
 * 让模型整句理解、拆回两页各自的气泡，并尽力回写上一页的句子缓存。
 *
 * 状态按「来源类型 + 站点标签」隔离（与跨页历史上下文同口径，不跨作品串剧情），
 * 并带新鲜度时限：漫画一屏通常读几秒到几十秒，超时的尾巴按过期丢弃，
 * 避免用户跳走后把旧作品残句贴到新作品头上。用过即消费（peek 不消费、consume 消费）。
 *
 * 纯内存，不落盘：进程重启丢状态的最坏后果只是「下一页首句退回独立翻译」。
 */
object CrossPageTailStore {

    /** 上一页末尾片段：raw 用于句子缓存回写的 key，normalized 用于进提示词。 */
    data class PendingTail(
        val raw: String,
        val normalized: String,
        val savedAtMs: Long
    )

    /** 新鲜度时限：超过视为用户已离开当前阅读流，尾巴作废。 */
    const val FRESH_MS = 3 * 60 * 1000L

    private val tails = HashMap<String, PendingTail>()

    private fun key(kind: TranslationPageKind, label: String): String {
        return "${kind.name}|${label.trim().lowercase()}"
    }

    @Synchronized
    fun put(kind: TranslationPageKind, label: String, raw: String, normalized: String, nowMs: Long) {
        tails[key(kind, label)] = PendingTail(raw = raw, normalized = normalized, savedAtMs = nowMs)
    }

    /** 取尾巴（不消费）：过期/不存在返回 null，过期时顺带清除。 */
    @Synchronized
    fun peek(kind: TranslationPageKind, label: String, nowMs: Long): PendingTail? {
        val k = key(kind, label)
        val tail = tails[k] ?: return null
        if (nowMs - tail.savedAtMs > FRESH_MS) {
            tails.remove(k)
            return null
        }
        return tail
    }

    /** 取尾巴并消费（下一次 peek 返回 null）。 */
    @Synchronized
    fun consume(kind: TranslationPageKind, label: String, nowMs: Long): PendingTail? {
        val k = key(kind, label)
        val tail = peek(kind, label, nowMs) ?: return null
        tails.remove(k)
        return tail
    }

    @Synchronized
    fun clear(kind: TranslationPageKind, label: String) {
        tails.remove(key(kind, label))
    }

    @Synchronized
    fun clearAll() {
        tails.clear()
    }
}
