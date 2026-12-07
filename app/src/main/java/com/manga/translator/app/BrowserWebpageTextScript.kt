package com.manga.translator.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * 「网页文字翻译」的页面侧脚本（2026-10-14，参考 C:\homework\translator 扩展的
 * `content/modules/webpage-scanner.js` / `webpage-renderer.js`，按 WebView 场景收敛）。
 *
 * 与漫画图链路完全独立：不碰 `<img>`/`<canvas>`，只处理**文本节点** ——
 * 用于「漫画站之外还有一堆 UI 文字 / 章节列表 / 评论区是外语」的页面。
 *
 * 关键取舍（对齐参考项目）：
 * - 回填**直接替换 `nodeValue`**，不包 span —— 包 span 会破坏站点的 CSS / 布局 / hydration；
 * - 节点状态存页面侧注册表（`window.__mtWebpageText.nodes`），「恢复原文」按注册表回写；
 * - 回填有守卫：节点还在文档里、且当前值仍等于原文（页面自己改过就跳过，不覆盖用户看到的内容）。
 *
 * 2026-12-03 起 collect 是**增量**的：网页文字翻译变成了连续会话（用户「不希望老是要点
 * 网页翻译的那个按钮」），宿主每 2s 轮询一次 collect，注册过的节点用 `seen`（WeakSet）
 * O(1) 短路。注册即视为「已尝试」—— 翻译失败/译文同文的节点本轮会话不重试，
 * 避免每轮空转烧配额；页面自己改写过内容的节点也不再重翻（与回填守卫同一口径）。
 * 新文档 install 重建空注册表，首次 collect 天然等于全量；SPA 切页后宿主先 restore 再
 * 调 [reset]，让新视图的节点全部重新收集（句级缓存命中，页头页脚这类重复文案秒翻）。
 */
object BrowserWebpageTextScript {

    /** 单次收集的文本节点上限（参考项目 MAX_SCAN_NODES = 1500；我们再多一道字符预算）。 */
    const val MAX_NODES = 1200

    /** 每批最多几段 / 多少字符（谁先到谁切批；参考项目默认 32 段 / 3200 字符，我们取小批快回）。 */
    const val BATCH_MAX_ITEMS = 24
    const val BATCH_MAX_CHARS = 1600

    /**
     * 安装脚本（幂等）。`window.__mtWebpageText` 暴露：
     * - `collect(maxNodes)` → `JSON.stringify({count, items:[{id,text}]})`，**增量**：跳过已注册节点；
     * - `reset()`           → 清空注册表（SPA 切页后让新视图全部重新收集）；
     * - `setLoading(ids)`   → 给一批节点在文字旁边挂「翻译中」小转圈；
     * - `clearLoading()`    → 摘掉所有还挂着的转圈（pass 收尾清扫）；
     * - `apply(json)`       → `JSON.stringify({applied})`，`json = [{id, t}]`，回填成功顺手摘掉该节点的转圈；
     * - `restore()`         → `JSON.stringify({restored})`，把已回填的节点还原成原文。
     */
    val INSTALL = """
        (function() {
          if (window.__mtWebpageText) { return 'ok'; }
          var EXCLUDED = { SCRIPT:1, STYLE:1, NOSCRIPT:1, CODE:1, PRE:1, TEXTAREA:1, INPUT:1,
                           SELECT:1, OPTION:1, TITLE:1, META:1, LINK:1, IFRAME:1, SVG:1 };
          var MT_OWN_UI = '[data-mt-id],.__mt_overlay,.__mt_scene_root,.__mt_loading_root,.__mt_seam_root,.mt-overlay-root,.mt-loading-card,[data-mt-webpage]';
          function normalize(t) { return String(t == null ? '' : t).replace(/\s+/g, ' ').trim(); }
          function isHidden(el) {
            var style = window.getComputedStyle(el);
            if (!style || style.display === 'none' || style.visibility === 'hidden') { return true; }
            var rect = el.getBoundingClientRect();
            return el.offsetParent === null && rect.width === 0 && rect.height === 0;
          }
          function shouldSkipEl(el) {
            if (!el || el.nodeType !== 1) { return true; }
            if (EXCLUDED[el.tagName]) { return true; }
            if (el.isContentEditable) { return true; }
            if (el.closest && el.closest('[contenteditable]')) { return true; }
            if (el.closest && el.closest(MT_OWN_UI)) { return true; }
            return false;
          }
          function looksLikeUrl(t) {
            return /^(https?:\/\/|www\.|mailto:)/i.test(t) || /[\w.+-]+@[\w-]+\.[\w.]+/.test(t);
          }
          function looksLikeCode(t) {
            if (/[\{\};]/.test(t)) { return true; }
            if (/^(function|const|let|var|import|export|=>)/.test(t)) { return true; }
            return false;
          }
          // seen：已注册节点的短路表。连续会话每轮 collect 都全树 walk，没有它的话
          // 每轮都会把整页重新收集一遍；WeakSet.has 是 O(1)，老 WebView 没有 WeakSet
          // 时退化为每轮全量收集（apply 守卫会挡住重复回填，只是浪费几轮查询）。
          // spinners：正在翻译的文本节点 → 旁边插着的小转圈（2026-12-04 用户要求
          // 「翻译的 loading 要明显一点，直接在文字旁边加个转圈的 loading」）。
          var state = {
            nodes: [],
            seen: (typeof WeakSet === 'function') ? new WeakSet() : null,
            spinners: (typeof Map === 'function') ? new Map() : null
          };
          // 只走 CSSOM + Web Animations：不写 <style> 元素、不解析 style 属性，
          // 严格 CSP 的站点也能转起来。
          function makeSpinner() {
            var el = document.createElement('span');
            el.style.setProperty('display', 'inline-block');
            el.style.setProperty('width', '0.75em');
            el.style.setProperty('height', '0.75em');
            el.style.setProperty('margin-left', '0.35em');
            el.style.setProperty('vertical-align', '-0.08em');
            el.style.setProperty('border', '2px solid rgba(125,125,125,0.35)');
            el.style.setProperty('border-top-color', 'rgba(25,118,210,0.95)');
            el.style.setProperty('border-radius', '50%');
            el.style.setProperty('box-sizing', 'border-box');
            el.setAttribute('data-mt-loading', '1');
            if (typeof el.animate === 'function') {
              el.animate(
                [{ transform: 'rotate(0deg)' }, { transform: 'rotate(360deg)' }],
                { duration: 800, iterations: Infinity }
              );
            }
            return el;
          }
          function dropSpinner(rec) {
            if (!state.spinners) { return; }
            var el = state.spinners.get(rec.node);
            if (el) {
              if (el.isConnected) { el.remove(); }
              state.spinners.delete(rec.node);
            }
          }
          window.__mtWebpageText = {
            collect: function(maxNodes) {
              var limit = maxNodes || 1200;
              if (!document.body) { return JSON.stringify({ count: state.nodes.length, items: [] }); }
              var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null);
              var items = [];
              var node;
              // 预算按「本次新收集的条数」计：注册表跨轮累积，不再是单次快照。
              while ((node = walker.nextNode()) && items.length < limit) {
                if (state.seen && state.seen.has(node)) { continue; }
                var parent = node.parentElement;
                if (!parent || shouldSkipEl(parent)) { continue; }
                if (isHidden(parent)) { continue; }
                var text = normalize(node.nodeValue);
                if (!text) { continue; }
                if (/^[\s\p{P}\p{S}\d]+$/u.test(text)) { continue; }
                if (looksLikeUrl(text) || looksLikeCode(text)) { continue; }
                if (state.seen) { state.seen.add(node); }
                var id = state.nodes.length;
                state.nodes.push({ node: node, original: node.nodeValue, translated: null });
                items.push({ id: id, text: text });
              }
              return JSON.stringify({ count: state.nodes.length, items: items });
            },
            reset: function() {
              state.nodes = [];
              state.seen = (typeof WeakSet === 'function') ? new WeakSet() : null;
              return JSON.stringify({ reset: 1 });
            },
            setLoading: function(json) {
              if (!state.spinners) { return JSON.stringify({ marked: 0 }); }
              var ids;
              try { ids = JSON.parse(json); } catch (e) { return JSON.stringify({ marked: 0 }); }
              var marked = 0;
              for (var i = 0; i < ids.length; i++) {
                var rec = state.nodes[ids[i]];
                if (!rec || !rec.node || !rec.node.isConnected) { continue; }
                if (state.spinners.has(rec.node)) { continue; }
                var parent = rec.node.parentElement;
                if (!parent) { continue; }
                var el = makeSpinner();
                // 插到文本节点后面：转圈出现在这段文字的右边，随文本字号缩放（em 计）。
                try { parent.insertBefore(el, rec.node.nextSibling); } catch (e2) { continue; }
                state.spinners.set(rec.node, el);
                marked += 1;
              }
              return JSON.stringify({ marked: marked });
            },
            clearLoading: function() {
              if (!state.spinners) { return JSON.stringify({ removed: 0 }); }
              var removed = 0;
              state.spinners.forEach(function (el, node) {
                if (el && el.isConnected) { el.remove(); removed += 1; }
                state.spinners.delete(node);
              });
              return JSON.stringify({ removed: removed });
            },
            apply: function(json) {
              var items;
              try { items = JSON.parse(json); } catch (e) { return JSON.stringify({ applied: 0 }); }
              var applied = 0;
              for (var i = 0; i < items.length; i++) {
                var it = items[i];
                var rec = state.nodes[it.id];
                if (!rec || !rec.node || !rec.node.isConnected) { continue; }
                var current = rec.node.nodeValue;
                if (current == null || normalize(current) !== normalize(rec.original)) { continue; }
                var value = String(it.t == null ? '' : it.t);
                if (!value) { continue; }
                var lead = current.match(/^\s*/)[0];
                var trail = current.match(/\s*$/)[0];
                var next = lead + value + trail;
                rec.node.nodeValue = next;
                rec.translated = next;
                dropSpinner(rec);
                applied += 1;
              }
              return JSON.stringify({ applied: applied });
            },
            restore: function() {
              var restored = 0;
              for (var i = 0; i < state.nodes.length; i++) {
                var rec = state.nodes[i];
                if (!rec || !rec.node) { continue; }
                dropSpinner(rec);
                if (!rec.node || !rec.node.isConnected) { continue; }
                if (rec.translated != null && rec.node.nodeValue === rec.translated) {
                  rec.node.nodeValue = rec.original;
                  restored += 1;
                }
                rec.translated = null;
              }
              return JSON.stringify({ restored: restored });
            }
          };
          return 'ok';
        })();
    """.trimIndent()

    /** 第一步：安装（幂等）。单独一次求值 —— 别塞 eval，严格 CSP 的站点会拦。 */
    fun installJs(): String = INSTALL

    fun collectJs(maxNodes: Int = MAX_NODES): String =
        "window.__mtWebpageText.collect($maxNodes)"

    fun applyJs(itemsJson: String): String =
        "(function(){ return window.__mtWebpageText ? window.__mtWebpageText.apply(${JSONObject.quote(itemsJson)}) : JSON.stringify({applied:0}); })()"

    fun restoreJs(): String =
        "(function(){ return window.__mtWebpageText ? window.__mtWebpageText.restore() : JSON.stringify({restored:0}); })()"

    /** SPA 切页后清空注册表：必须在 [restoreJs] 之后调（restore 按注册表回写，先清就恢复不了）。 */
    fun resetJs(): String =
        "(function(){ return window.__mtWebpageText ? window.__mtWebpageText.reset() : JSON.stringify({reset:0}); })()"

    /** 给一批节点在文字旁边挂「翻译中」小转圈（回填成功后页面侧自行摘除）。 */
    fun setLoadingJs(ids: List<Int>): String =
        "(function(){ return window.__mtWebpageText ? window.__mtWebpageText.setLoading(${idsPayload(ids)}) : JSON.stringify({marked:0}); })()"

    /** 摘掉所有还挂着的转圈：每轮 pass 收尾清一次，没等到译文的节点不能一直转。 */
    fun clearLoadingJs(): String =
        "(function(){ return window.__mtWebpageText ? window.__mtWebpageText.clearLoading() : JSON.stringify({removed:0}); })()"

    private fun idsPayload(ids: List<Int>): String {
        val array = JSONArray()
        ids.forEach { array.put(it) }
        return array.toString()
    }

    /** 收集结果里的一条：页面侧注册表里的下标 + 归一化后的文本。 */
    data class Item(val id: Int, val text: String)

    /** 解析 `collect` 的回传（外层 JSON 字符串被 WebView 再引号包裹过一层）。 */
    fun parseCollectResult(decoded: JSONObject?): List<Item> {
        val items = decoded?.optJSONArray("items") ?: return emptyList()
        val result = mutableListOf<Item>()
        for (index in 0 until items.length()) {
            val entry = items.optJSONObject(index) ?: continue
            val text = entry.optString("text").trim()
            if (text.isEmpty()) continue
            result += Item(id = entry.optInt("id", -1), text = text)
        }
        return result
    }

    /**
     * 切批：段数与字符数谁先到谁切（参考项目 `webpage-batches.js#buildWebpageBatches`）。
     * 超长单段自己成批，不和别人拼。
     */
    fun buildBatches(
        items: List<Item>,
        maxItems: Int = BATCH_MAX_ITEMS,
        maxChars: Int = BATCH_MAX_CHARS
    ): List<List<Item>> {
        if (items.isEmpty()) return emptyList()
        val batches = mutableListOf<List<Item>>()
        var current = mutableListOf<Item>()
        var currentChars = 0
        for (item in items) {
            val chars = item.text.length
            if (current.isNotEmpty() && (current.size >= maxItems || currentChars + chars > maxChars)) {
                batches += current
                current = mutableListOf()
                currentChars = 0
            }
            current += item
            currentChars += chars
        }
        if (current.isNotEmpty()) batches += current
        return batches
    }

    /** `[{id, t}]` 的回填载荷。 */
    fun applyPayload(entries: List<Pair<Int, String>>): String {
        val array = JSONArray()
        entries.forEach { (id, text) ->
            array.put(JSONObject().put("id", id).put("t", text))
        }
        return array.toString()
    }
}
