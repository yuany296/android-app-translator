package com.manga.translator.store

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class GlossaryEntry(
    val source: String,
    val target: String,
    /**
     * 备注（2026-11-12 术语质量）：给翻译模型的附加提示，如「女」「男主，称 李君」。
     * 韩/日原文常省略主语，中文的他/她、称谓靠备注才能翻对。
     * 建议性字段：不参与 [GlossaryFingerprint]（改备注不作废句子缓存），也不参与
     * 冲突判定（同原文不同译文才算冲突）。
     */
    val note: String = ""
)

data class GlossaryImportResult(
    val added: Int,
    val skipped: Int,
    val total: Int,
    val truncated: Boolean,
    val format: GlossaryImportFormat = GlossaryImportFormat.UNKNOWN
)

/** 术语表概览信息（用于管理列表一次性渲染，避免每行单独查库）。 */
data class GlossaryCollectionInfo(
    val name: String,
    val entryCount: Int,
    val active: Boolean,
    /** 生效优先级，从 1 开始；未生效时为 0。 */
    val priority: Int
)

/** 同一原文在某一层面术语表中的译文。 */
data class GlossaryConflictVariant(
    val collection: String,
    val target: String
)

/**
 * 跨术语表冲突：多张生效术语表对同一原文给出了不同译文。
 * 翻译时只会采用 [effectiveTarget]，其余译文会被静默丢弃，因此需要显式暴露出来。
 */
data class GlossaryConflict(
    val source: String,
    val effectiveTarget: String,
    val effectiveCollection: String,
    val variants: List<GlossaryConflictVariant>
)

/** 合并术语表的结果。 */
data class GlossaryMergeReport(
    val from: String,
    val into: String,
    val added: Int,
    val skipped: Int,
    /** 合并后源表是否已被删除。 */
    val sourceRemoved: Boolean
)

class GlossaryRepository(context: Context) {
    private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    // 术语表 JSON 在翻译热路径上被多次读取（active collections + entries + revision）。
    // 旧实现每个 getter 都重新 JSON.parse 整份 SharedPreferences；大术语表会在主线程
    // 多花几百毫秒。这里缓存原始字符串和已解析对象，save() 时同步更新（2026-11-02，P3）。
    private var cachedRaw: String? = null
    private var cachedRoot: JSONObject? = null

    fun listCollections(): List<String> {
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            val names = mutableListOf<String>()
            val keys = collections.keys()
            while (keys.hasNext()) {
                val name = keys.next().trim()
                if (name.isNotEmpty()) names += name
            }
            return names.sorted()
        }
    }

    fun getActiveCollections(): List<String> {
        synchronized(lock) {
            val root = loadJson()
            val raw = root.optJSONArray(KEY_ACTIVE) ?: JSONArray()
            val all = listCollections()
            val active = mutableListOf<String>()
            for (index in 0 until raw.length()) {
                val name = raw.optString(index, "").trim()
                if (name.isNotEmpty() && all.contains(name) && !active.contains(name)) {
                    active += name
                }
            }
            return active
        }
    }

    fun setActiveCollections(names: List<String>) {
        synchronized(lock) {
            val root = loadJson()
            val all = listCollections()
            val arr = JSONArray()
            names.map { it.trim() }
                .filter { it.isNotEmpty() && all.contains(it) }
                .distinct()
                .forEach { arr.put(it) }
            root.put(KEY_ACTIVE, arr)
            save(root)
        }
    }

    fun createCollection(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            if (collections.has(trimmed)) return false
            if (collections.length() >= MAX_COLLECTIONS) return false
            collections.put(
                trimmed,
                JSONObject().put(KEY_REVISION, 0).put(KEY_ENTRIES, JSONArray())
            )
            root.put(KEY_COLLECTIONS, collections)
            save(root)
            return true
        }
    }

    fun deleteCollection(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            if (!collections.has(trimmed)) return false
            collections.remove(trimmed)
            root.put(KEY_COLLECTIONS, collections)
            val activeArr = root.optJSONArray(KEY_ACTIVE) ?: JSONArray()
            val nextActive = JSONArray()
            for (index in 0 until activeArr.length()) {
                val item = activeArr.optString(index, "").trim()
                if (item.isNotEmpty() && item != trimmed) nextActive.put(item)
            }
            root.put(KEY_ACTIVE, nextActive)
            save(root)
            return true
        }
    }

    fun renameCollection(oldName: String, newName: String): Boolean {
        val old = oldName.trim()
        val next = newName.trim()
        if (old.isEmpty() || next.isEmpty() || old == next) return false
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            val payload = collections.optJSONObject(old) ?: return false
            if (collections.has(next)) return false
            collections.remove(old)
            collections.put(next, payload)
            root.put(KEY_COLLECTIONS, collections)
            val activeArr = root.optJSONArray(KEY_ACTIVE) ?: JSONArray()
            val nextActive = JSONArray()
            for (index in 0 until activeArr.length()) {
                val item = activeArr.optString(index, "").trim()
                if (item.isNotEmpty()) {
                    nextActive.put(if (item == old) next else item)
                }
            }
            root.put(KEY_ACTIVE, nextActive)
            save(root)
            return true
        }
    }

    fun getEntries(collection: String = DEFAULT_COLLECTION): List<GlossaryEntry> {
        synchronized(lock) {
            val arr = collectionEntries(collection)
            val entries = mutableListOf<GlossaryEntry>()
            for (index in 0 until arr.length()) {
                val item = arr.optJSONObject(index) ?: continue
                val source = item.optString("source", "").trim()
                val target = item.optString("target", "").trim()
                val note = item.optString("note", "").trim()
                if (source.isNotEmpty()) {
                    entries += GlossaryEntry(source = source, target = target, note = note)
                }
            }
            return entries.sortedBy { it.source }
        }
    }

    fun get(collection: String, source: String): GlossaryEntry? {
        return getEntries(collection).firstOrNull { it.source == source.trim() }
    }

    fun add(collection: String, source: String, target: String, note: String = ""): Boolean {
        val trimmedSource = source.trim()
        val trimmedTarget = target.trim()
        val trimmedNote = note.trim()
        if (trimmedSource.isEmpty() || trimmedTarget.isEmpty()) return false
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            val payload = collections.optJSONObject(collection) ?: freshCollection()
            val arr = payload.optJSONArray(KEY_ENTRIES) ?: JSONArray()
            for (index in 0 until arr.length()) {
                val item = arr.optJSONObject(index)
                if (item != null && item.optString("source", "").trim() == trimmedSource) {
                    return false
                }
            }
            if (arr.length() >= MAX_ENTRIES) return false
            val entry = JSONObject().put("source", trimmedSource).put("target", trimmedTarget)
            if (trimmedNote.isNotEmpty()) entry.put("note", trimmedNote)
            arr.put(entry)
            payload.put(KEY_ENTRIES, arr)
            bumpRevision(payload)
            collections.put(collection, payload)
            root.put(KEY_COLLECTIONS, collections)
            save(root)
            return true
        }
    }

    /**
     * 修改译文（可选同步改备注）。[note] 为 null 时保留原备注（行内只改译文的场景）；
     * 传空串 = 清空备注。
     */
    fun update(collection: String, source: String, target: String, note: String? = null): Boolean {
        val trimmedSource = source.trim()
        val trimmedTarget = target.trim()
        if (trimmedSource.isEmpty() || trimmedTarget.isEmpty()) return false
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            val payload = collections.optJSONObject(collection) ?: return false
            val arr = payload.optJSONArray(KEY_ENTRIES) ?: JSONArray()
            var updated = false
            for (index in 0 until arr.length()) {
                val item = arr.optJSONObject(index) ?: continue
                if (item.optString("source", "").trim() == trimmedSource) {
                    item.put("target", trimmedTarget)
                    if (note != null) {
                        val trimmedNote = note.trim()
                        if (trimmedNote.isEmpty()) item.remove("note") else item.put("note", trimmedNote)
                    }
                    updated = true
                    break
                }
            }
            if (!updated) return false
            payload.put(KEY_ENTRIES, arr)
            bumpRevision(payload)
            collections.put(collection, payload)
            root.put(KEY_COLLECTIONS, collections)
            save(root)
            return true
        }
    }

    fun remove(collection: String, source: String): Boolean {
        val trimmedSource = source.trim()
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            val payload = collections.optJSONObject(collection) ?: return false
            val arr = payload.optJSONArray(KEY_ENTRIES) ?: JSONArray()
            val next = JSONArray()
            var removed = false
            for (index in 0 until arr.length()) {
                val item = arr.optJSONObject(index)
                if (item != null && item.optString("source", "").trim() == trimmedSource) {
                    removed = true
                    continue
                }
                next.put(item)
            }
            if (!removed) return false
            payload.put(KEY_ENTRIES, next)
            bumpRevision(payload)
            collections.put(collection, payload)
            root.put(KEY_COLLECTIONS, collections)
            save(root)
            return true
        }
    }

    fun clear(collection: String) {
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            val payload = collections.optJSONObject(collection) ?: return
            payload.put(KEY_ENTRIES, JSONArray())
            bumpRevision(payload)
            collections.put(collection, payload)
            root.put(KEY_COLLECTIONS, collections)
            save(root)
        }
    }

    fun count(collection: String): Int {
        synchronized(lock) {
            return collectionEntries(collection).length()
        }
    }

    fun activeGlossaryEntries(): List<GlossaryEntry> {
        val actives = getActiveCollections()
        if (actives.isEmpty()) return emptyList()
        synchronized(lock) {
            val entriesByCollection = actives.associateWith { collection ->
                val arr = collectionEntries(collection)
                val entries = mutableListOf<GlossaryEntry>()
                for (index in 0 until arr.length()) {
                    val item = arr.optJSONObject(index) ?: continue
                    entries += GlossaryEntry(
                        source = item.optString("source", "").trim(),
                        target = item.optString("target", "").trim(),
                        note = item.optString("note", "").trim()
                    )
                }
                entries
            }
            return mergeActiveEntries(entriesByCollection, actives)
        }
    }

    // ------------------------------------------------------------------
    // 多术语表管理
    // ------------------------------------------------------------------

    /**
     * 列表页的一次性快照：名称 / 条数 / 是否生效 / 生效优先级。
     * 生效的排在前面并按优先级升序，未生效的按名称排序。
     */
    fun listInfos(): List<GlossaryCollectionInfo> {
        synchronized(lock) {
            val actives = getActiveCollections()
            val priorityByName = actives.withIndex().associate { (index, name) -> name to (index + 1) }
            return listCollections()
                .map { name ->
                    GlossaryCollectionInfo(
                        name = name,
                        entryCount = collectionEntries(name).length(),
                        active = priorityByName.containsKey(name),
                        priority = priorityByName[name] ?: 0
                    )
                }
                .sortedWith(compareBy({ if (it.active) 0 else 1 }, { it.priority }, { it.name }))
        }
    }

    /** 所有术语表的条目总数。 */
    fun totalEntryCount(): Int {
        synchronized(lock) {
            return listCollections().sumOf { collectionEntries(it).length() }
        }
    }

    /**
     * 调整生效术语表的优先级顺序：冲突时排在前面的表获胜。
     *
     * @param delta -1 上移（优先级提高），+1 下移。
     * @return 顺序是否真的发生了变化。
     */
    fun moveActiveCollection(name: String, delta: Int): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || delta == 0) return false
        synchronized(lock) {
            val next = movedOrder(getActiveCollections(), trimmed, delta) ?: return false
            setActiveCollections(next)
            return true
        }
    }

    /** 复制一张术语表（条目一并复制，副本 revision 归零，不自动生效）。 */
    fun duplicateCollection(source: String, newName: String): Boolean {
        val from = source.trim()
        val to = newName.trim()
        if (from.isEmpty() || to.isEmpty() || from == to) return false
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            val payload = collections.optJSONObject(from) ?: return false
            if (collections.has(to)) return false
            if (collections.length() >= MAX_COLLECTIONS) return false
            val sourceArr = payload.optJSONArray(KEY_ENTRIES) ?: JSONArray()
            val copy = JSONArray()
            for (index in 0 until sourceArr.length()) {
                val item = sourceArr.optJSONObject(index) ?: continue
                val entryCopy = JSONObject()
                    .put("source", item.optString("source", ""))
                    .put("target", item.optString("target", ""))
                val note = item.optString("note", "").trim()
                if (note.isNotEmpty()) entryCopy.put("note", note)
                copy.put(entryCopy)
            }
            collections.put(to, JSONObject().put(KEY_REVISION, 0).put(KEY_ENTRIES, copy))
            root.put(KEY_COLLECTIONS, collections)
            save(root)
            return true
        }
    }

    /**
     * 把 [from] 表的条目并入 [into] 表（原文已存在的跳过），随后删除 [from] 表。
     * 若 [from] 原本生效，则让 [into] 顶替它的生效位次，保持"这些术语应当生效"的意图。
     */
    fun mergeCollections(from: String, into: String): GlossaryMergeReport {
        val src = from.trim()
        val dst = into.trim()
        val noop = GlossaryMergeReport(from = src, into = dst, added = 0, skipped = 0, sourceRemoved = false)
        if (src.isEmpty() || dst.isEmpty() || src == dst) return noop
        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            val srcPayload = collections.optJSONObject(src) ?: return noop
            val dstPayload = collections.optJSONObject(dst) ?: return noop

            val existing = linkedMapOf<String, GlossaryEntry>()
            val dstArr = dstPayload.optJSONArray(KEY_ENTRIES) ?: JSONArray()
            for (index in 0 until dstArr.length()) {
                val item = dstArr.optJSONObject(index) ?: continue
                val key = item.optString("source", "").trim()
                if (key.isNotEmpty()) {
                    existing[key] = GlossaryEntry(
                        source = key,
                        target = item.optString("target", "").trim(),
                        note = item.optString("note", "").trim()
                    )
                }
            }

            val incoming = mutableListOf<GlossaryEntry>()
            val srcArr = srcPayload.optJSONArray(KEY_ENTRIES) ?: JSONArray()
            for (index in 0 until srcArr.length()) {
                val item = srcArr.optJSONObject(index) ?: continue
                val key = item.optString("source", "").trim()
                if (key.isEmpty()) continue
                incoming += GlossaryEntry(
                    source = key,
                    target = item.optString("target", "").trim(),
                    note = item.optString("note", "").trim()
                )
            }

            val merge = mergeIncoming(
                existing = existing.mapValues { it.value.target },
                incoming = incoming.map { it.source to it.target },
                maxEntries = MAX_ENTRIES
            )
            val merged = JSONArray()
            merge.merged.forEach { (source, target) ->
                val entry = JSONObject().put("source", source).put("target", target)
                // 备注跟随 skip 语义：目标表已有的条目保留目标表的备注；新增条目带并入方的备注。
                val note = existing[source]?.note
                    ?: incoming.firstOrNull { it.source == source }?.note
                    ?: ""
                if (note.isNotEmpty()) entry.put("note", note)
                merged.put(entry)
            }
            dstPayload.put(KEY_ENTRIES, merged)
            if (merge.added > 0) bumpRevision(dstPayload)
            collections.put(dst, dstPayload)

            val nextActive = planMergedActiveOrder(getActiveCollections(), src, dst)
            collections.remove(src)
            root.put(KEY_COLLECTIONS, collections)
            root.put(KEY_ACTIVE, JSONArray().apply { nextActive.forEach { put(it) } })
            save(root)

            return GlossaryMergeReport(
                from = src,
                into = dst,
                added = merge.added,
                skipped = merge.skipped,
                sourceRemoved = true
            )
        }
    }

    /**
     * 找出多张生效术语表里"同一原文、不同译文"的条目。
     * 这些条目在翻译时只有优先级最高的那张表会生效，其余被静默丢弃。
     */
    fun findConflicts(): List<GlossaryConflict> {
        val actives = getActiveCollections()
        if (actives.size < 2) return emptyList()
        synchronized(lock) {
            val entriesByCollection = actives.associateWith { collection ->
                val arr = collectionEntries(collection)
                val pairs = mutableListOf<Pair<String, String>>()
                for (index in 0 until arr.length()) {
                    val item = arr.optJSONObject(index) ?: continue
                    pairs += item.optString("source", "").trim() to item.optString("target", "").trim()
                }
                pairs
            }
            return collectConflicts(entriesByCollection, actives)
        }
    }

    /**
     * 自动识别格式并导入（JSON / Markdown / CSV）。
     *
     * 文件导入与「粘贴文本」共用这一条入口：调用方先 [GlossaryTextImport.previewCount]
     * 预检，再把原文交进来，避免为解析失败的内容创建空术语表。
     */
    fun importAuto(collection: String, raw: String): GlossaryImportResult {
        return when (GlossaryTextImport.detect(raw)) {
            GlossaryImportFormat.JSON -> importJson(collection, raw)
            GlossaryImportFormat.MARKDOWN -> importMarkdown(collection, raw)
            GlossaryImportFormat.CSV -> importCsv(collection, raw)
            GlossaryImportFormat.UNKNOWN -> emptyImportResult(GlossaryImportFormat.UNKNOWN)
        }
    }

    fun importJson(collection: String, raw: String): GlossaryImportResult {
        val incoming = GlossaryTextImport.parseJson(raw)
            ?: return emptyImportResult(GlossaryImportFormat.JSON)
        return importEntries(collection, incoming, GlossaryImportFormat.JSON)
    }

    fun importMarkdown(collection: String, raw: String): GlossaryImportResult {
        val incoming = GlossaryTextImport.parseMarkdown(raw)
        return importEntries(collection, incoming, GlossaryImportFormat.MARKDOWN)
    }

    fun importCsv(collection: String, raw: String): GlossaryImportResult {
        val incoming = GlossaryCsv.parse(raw)
        return importEntries(collection, incoming, GlossaryImportFormat.CSV)
    }

    private fun importEntries(
        collection: String,
        incoming: List<GlossaryEntry>,
        format: GlossaryImportFormat
    ): GlossaryImportResult {
        if (incoming.isEmpty()) return emptyImportResult(format)

        synchronized(lock) {
            val root = loadJson()
            val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
            val targetPayload = collections.optJSONObject(collection) ?: freshCollection().also {
                collections.put(collection, it)
            }
            val existing = mutableMapOf<String, GlossaryEntry>()
            val entries = targetPayload.optJSONArray(KEY_ENTRIES) ?: JSONArray()
            for (index in 0 until entries.length()) {
                val item = entries.optJSONObject(index) ?: continue
                val src = item.optString("source", "").trim()
                if (src.isNotEmpty()) {
                    existing[src] = GlossaryEntry(
                        source = src,
                        target = item.optString("target", "").trim(),
                        note = item.optString("note", "").trim()
                    )
                }
            }
            val merge = mergeIncoming(
                existing = existing.mapValues { it.value.target },
                incoming = incoming.map { it.source to it.target },
                maxEntries = MAX_ENTRIES
            )
            val next = JSONArray()
            merge.merged.forEach { (source, target) ->
                val entry = JSONObject().put("source", source).put("target", target)
                // 重复导入的原文以旧条目为准（skip 语义），备注同样保留旧值；
                // 新增条目带备注（第三列 / note 字段）则写入。
                val note = existing[source]?.note
                    ?: incoming.firstOrNull { it.source == source && it.note.isNotEmpty() }?.note
                    ?: ""
                if (note.isNotEmpty()) entry.put("note", note)
                next.put(entry)
            }
            targetPayload.put(KEY_ENTRIES, next)
            if (merge.added > 0) {
                bumpRevision(targetPayload)
            }
            collections.put(collection, targetPayload)
            root.put(KEY_COLLECTIONS, collections)
            save(root)
            return GlossaryImportResult(
                added = merge.added,
                skipped = merge.skipped,
                total = incoming.size,
                truncated = merge.truncated,
                format = format
            )
        }
    }

    private fun emptyImportResult(format: GlossaryImportFormat): GlossaryImportResult {
        return GlossaryImportResult(
            added = 0,
            skipped = 0,
            total = 0,
            truncated = false,
            format = format
        )
    }

    fun exportJson(collection: String = DEFAULT_COLLECTION): String {
        val root = JSONObject()
        val arr = JSONArray()
        getEntries(collection).forEach { entry ->
            val item = JSONObject().put("source", entry.source).put("target", entry.target)
            if (entry.note.isNotEmpty()) item.put("note", entry.note)
            arr.put(item)
        }
        root.put("glossary", arr)
        return root.toString()
    }

    fun exportCsv(collection: String = DEFAULT_COLLECTION): String {
        val entries = getEntries(collection)
        val hasNotes = entries.any { it.note.isNotEmpty() }
        val sb = StringBuilder()
        // 只有存在备注时才导出第三列（老文件两列格式保持不变，重导入语义一致）。
        sb.appendLine(if (hasNotes) "source,target,note" else "source,target")
        entries.forEach { entry ->
            val cols = mutableListOf(GlossaryCsv.escape(entry.source), GlossaryCsv.escape(entry.target))
            if (hasNotes) cols += GlossaryCsv.escape(entry.note)
            sb.appendLine(cols.joinToString(","))
        }
        return sb.toString()
    }

    private fun loadJson(): JSONObject {
        val raw = prefs.getString(KEY_STORE, "{}").orEmpty()
        val cached = cachedRoot
        if (cached != null && raw == cachedRaw) return cached
        val parsed = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        val migrated = migrateLegacy(parsed)
        cachedRoot = migrated
        // migrateLegacy 可能刚 save 过（写入新结构）；重新读一次 raw，避免缓存旧串。
        cachedRaw = prefs.getString(KEY_STORE, "{}").orEmpty()
        return migrated
    }

    private fun migrateLegacy(root: JSONObject): JSONObject {
        if (root.has(KEY_COLLECTIONS)) return root
        val legacyEntries = root.optJSONArray(KEY_ENTRIES)
        val legacyRevision = root.optInt(KEY_REVISION, 0)
        val legacyGlossary = root.optJSONArray("glossary")
        if (legacyEntries == null && legacyGlossary == null) {
            root.put(KEY_COLLECTIONS, JSONObject())
            root.put(KEY_ACTIVE, JSONArray())
            return root
        }
        val entries = legacyEntries ?: legacyGlossary ?: JSONArray()
        val defaultCollection = JSONObject()
            .put(KEY_REVISION, legacyRevision)
            .put(KEY_ENTRIES, entries)
        root.put(KEY_COLLECTIONS, JSONObject().put(DEFAULT_COLLECTION, defaultCollection))
        root.put(KEY_ACTIVE, JSONArray().put(DEFAULT_COLLECTION))
        root.remove(KEY_ENTRIES)
        root.remove(KEY_REVISION)
        root.remove("glossary")
        save(root)
        return root
    }

    private fun collectionPayload(collection: String): JSONObject {
        val root = loadJson()
        val collections = root.optJSONObject(KEY_COLLECTIONS) ?: JSONObject()
        return collections.optJSONObject(collection) ?: freshCollection()
    }

    private fun collectionEntries(collection: String): JSONArray {
        return collectionPayload(collection).optJSONArray(KEY_ENTRIES) ?: JSONArray()
    }

    private fun freshCollection(): JSONObject {
        return JSONObject().put(KEY_REVISION, 0).put(KEY_ENTRIES, JSONArray())
    }

    private fun bumpRevision(payload: JSONObject) {
        payload.put(KEY_REVISION, payload.optInt(KEY_REVISION, 0) + 1)
    }

    private fun save(root: JSONObject) {
        val raw = root.toString()
        prefs.edit().putString(KEY_STORE, raw).apply()
        cachedRaw = raw
        cachedRoot = root
    }

    internal object GlossaryCsv {
        /**
         * 是否像一份术语 CSV（用于格式识别，不等同于解析）。
         *
         * 2026-10-27 事故：`notes.txt` 里只有一句 "just a plain note, no glossary here"，
         * 单行带逗号被 CSV 解析成 1 条术语。这里要求「有表头」或「至少两行且列数一致」，
         * 把自然语言说明挡在导入之外；显式调用 [parse] 的路径不受影响。
         */
        fun looksLikeGlossaryCsv(raw: String): Boolean {
            val rows = parseRows(raw).filter { row -> row.any { it.isNotBlank() } }
            if (rows.isEmpty()) return false
            val hasHeader = looksLikeHeader(rows[0])
            val dataRows = if (hasHeader) rows.drop(1) else rows
            if (dataRows.isEmpty()) return false
            if (hasHeader) return true
            if (dataRows.size < 2) return false
            val width = dataRows.first().size
            if (width < 2) return false
            return dataRows.all { it.size == width }
        }

        /** 第三列（可选）= 备注；前两列语义不变。 */
        fun parse(raw: String): List<GlossaryEntry> {
            val rows = parseRows(raw)
            val dataRows = if (rows.isNotEmpty() && looksLikeHeader(rows[0])) rows.drop(1) else rows
            val result = mutableListOf<GlossaryEntry>()
            for (row in dataRows) {
                if (row.size < 2) continue
                val source = row[0].trim()
                val target = row[1].trim()
                val note = row.getOrNull(2)?.trim().orEmpty()
                if (source.isNotEmpty() && target.isNotEmpty()) {
                    result += GlossaryEntry(source = source, target = target, note = note)
                }
            }
            return result
        }

        fun escape(value: String): String {
            return if (value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')) {
                "\"" + value.replace("\"", "\"\"") + "\""
            } else value
        }

        private fun looksLikeHeader(row: List<String>): Boolean {
            if (row.size < 2) return false
            val a = row[0].trim().lowercase()
            val b = row[1].trim().lowercase()
            return (a == "source" || a == "原文" || a == "src" || a == "from") &&
                (b == "target" || b == "译文" || b == "tgt" || b == "to")
        }

        private fun parseRows(raw: String): List<List<String>> {
            val rows = mutableListOf<List<String>>()
            var currentRow = mutableListOf<String>()
            val currentField = StringBuilder()
            var index = 0
            var insideQuotes = false
            val text = raw.replace("\r\n", "\n").replace("\r", "\n")
            while (index <= text.length) {
                val char = if (index < text.length) text[index] else '\n'
                when {
                    insideQuotes -> {
                        when (char) {
                            '"' -> {
                                val next = text.getOrNull(index + 1)
                                if (next == '"') {
                                    currentField.append('"')
                                    index++
                                } else {
                                    insideQuotes = false
                                }
                            }
                            '\n' -> currentField.append('\n')
                            else -> currentField.append(char)
                        }
                    }
                    char == '"' -> {
                        insideQuotes = true
                    }
                    char == ',' -> {
                        currentRow += currentField.toString()
                        currentField.clear()
                    }
                    char == '\n' || index == text.length -> {
                        currentRow += currentField.toString()
                        currentField.clear()
                        if (currentRow.size > 1 || currentRow.any { it.isNotBlank() }) {
                            rows += currentRow
                        }
                        currentRow = mutableListOf()
                    }
                    else -> currentField.append(char)
                }
                index++
            }
            return rows
        }
    }

    internal data class MergeResult(
        val merged: Map<String, String>,
        val added: Int,
        val skipped: Int,
        val truncated: Boolean
    )

    companion object {
        const val PREF_NAME = "mt_glossary"
        const val DEFAULT_COLLECTION = "默认"
        const val KEY_STORE = "store"
        const val KEY_COLLECTIONS = "collections"
        const val KEY_ACTIVE = "active"
        const val KEY_ENTRIES = "entries"
        const val KEY_REVISION = "revision"
        const val MAX_ENTRIES = 500
        const val MAX_COLLECTIONS = 50

        internal fun mergeIncoming(
            existing: Map<String, String>,
            incoming: List<Pair<String, String>>,
            maxEntries: Int
        ): MergeResult {
            val merged = existing.toMutableMap()
            var added = 0
            var skipped = 0
            var truncated = false
            for ((source, target) in incoming) {
                val normalizedSource = source.trim()
                val normalizedTarget = target.trim()
                if (normalizedSource.isEmpty() || normalizedTarget.isEmpty()) {
                    skipped++
                    continue
                }
                if (merged.containsKey(normalizedSource)) {
                    skipped++
                    continue
                }
                if (merged.size >= maxEntries) {
                    truncated = true
                    break
                }
                merged[normalizedSource] = normalizedTarget
                added++
            }
            return MergeResult(merged = merged, added = added, skipped = skipped, truncated = truncated)
        }

        fun mergeActiveEntries(
            entriesByCollection: Map<String, List<GlossaryEntry>>,
            activeOrder: List<String>
        ): List<GlossaryEntry> {
            val seen = mutableSetOf<String>()
            val merged = mutableListOf<GlossaryEntry>()
            for (collection in activeOrder) {
                entriesByCollection[collection].orEmpty().forEach { entry ->
                    val normalizedSource = entry.source.trim()
                    val normalizedTarget = entry.target.trim()
                    if (normalizedSource.isEmpty() || !seen.add(normalizedSource)) return@forEach
                    merged += GlossaryEntry(
                        source = normalizedSource,
                        target = normalizedTarget,
                        note = entry.note.trim()
                    )
                }
            }
            return merged
        }

        /**
         * 计算调整生效顺序后的新顺序。
         * @return null 表示无变化（名字不在生效列表里，或已经顶到边界）。
         */
        internal fun movedOrder(activeOrder: List<String>, name: String, delta: Int): List<String>? {
            val trimmed = name.trim()
            if (trimmed.isEmpty() || delta == 0) return null
            val index = activeOrder.indexOf(trimmed)
            if (index < 0) return null
            val target = (index + delta).coerceIn(0, activeOrder.size - 1)
            if (target == index) return null
            val next = activeOrder.toMutableList()
            next.removeAt(index)
            next.add(target, trimmed)
            return next
        }

        /**
         * 合并术语表后计算新的生效顺序：源表 [from] 被移除；
         * 若它原本生效，则让 [into] 顶替它的位次，避免"合并完反而不生效了"。
         */
        internal fun planMergedActiveOrder(activeOrder: List<String>, from: String, into: String): List<String> {
            val srcIndex = activeOrder.indexOf(from)
            val next = activeOrder.filterNot { it == from }.toMutableList()
            if (srcIndex >= 0 && !next.contains(into)) {
                next.add(srcIndex.coerceIn(0, next.size), into)
            }
            return next
        }

        /**
         * 收集跨表冲突：同一原文出现在多张生效表中且译文不同。
         * 生效译文取生效顺序中最靠前的那张表提供的译文。
         */
        internal fun collectConflicts(
            entriesByCollection: Map<String, List<Pair<String, String>>>,
            activeOrder: List<String>
        ): List<GlossaryConflict> {
            val bySource = linkedMapOf<String, MutableList<GlossaryConflictVariant>>()
            for (collection in activeOrder) {
                entriesByCollection[collection].orEmpty().forEach { (source, target) ->
                    val normalized = source.trim()
                    if (normalized.isEmpty()) return@forEach
                    bySource.getOrPut(normalized) { mutableListOf() } += GlossaryConflictVariant(
                        collection = collection,
                        target = target.trim()
                    )
                }
            }
            return bySource.mapNotNull { (source, variants) ->
                if (variants.map { it.target }.distinct().size < 2) return@mapNotNull null
                val winner = variants.first()
                GlossaryConflict(
                    source = source,
                    effectiveTarget = winner.target,
                    effectiveCollection = winner.collection,
                    variants = variants.toList()
                )
            }.sortedBy { it.source }
        }

        fun uniqueCollectionName(existing: List<String>, base: String): String {
            val trimmed = base.trim()
            if (trimmed.isEmpty()) return trimmed
            if (!existing.contains(trimmed)) return trimmed
            var index = 2
            while (true) {
                val candidate = "$trimmed（$index）"
                if (!existing.contains(candidate)) return candidate
                index++
            }
        }
    }
}