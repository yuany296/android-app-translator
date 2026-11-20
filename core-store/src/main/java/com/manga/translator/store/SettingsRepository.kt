package com.manga.translator.store

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.time.YearMonth

class SettingsRepository(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        PREF_NAME,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    private val quotaLock = Any()

    fun getSettings(): AppSettings {
        val legacyProvider = AiProvider.fromId(prefs.getString(KEY_PROVIDER, AiProvider.OPENAI.id).orEmpty())
        val legacyBaseUrl = prefs.getString(KEY_BASE_URL, "")?.trim().orEmpty()
        val legacyModel = prefs.getString(KEY_MODEL, "gpt-4o-mini")?.trim().orEmpty()
        val legacyApiKey = prefs.getString(KEY_API_KEY, "")?.trim().orEmpty()
        val ocrProvider = AiProvider.fromId(prefs.getString(KEY_OCR_PROVIDER, legacyProvider.id).orEmpty())
        val translateProvider = AiProvider.fromId(prefs.getString(KEY_TRANSLATE_PROVIDER, legacyProvider.id).orEmpty())
        return AppSettings(
            sourceLanguage = AppLanguage.fromId(prefs.getString(KEY_SOURCE_LANGUAGE, AppLanguage.ENGLISH.id).orEmpty()).id,
            targetLanguage = AppLanguage.fromId(prefs.getString(KEY_TARGET_LANGUAGE, AppLanguage.CHINESE_SIMPLIFIED.id).orEmpty()).id,
            ocrProvider = ocrProvider.id,
            ocrBaseUrl = prefs.getString(KEY_OCR_BASE_URL, legacyBaseUrl)?.trim().orEmpty(),
            ocrModel = prefs.getString(KEY_OCR_MODEL, legacyModel)?.trim().orEmpty(),
            ocrApiKey = prefs.getString(KEY_OCR_API_KEY, legacyApiKey)?.trim().orEmpty(),
            translateProvider = translateProvider.id,
            translateBaseUrl = prefs.getString(KEY_TRANSLATE_BASE_URL, legacyBaseUrl)?.trim().orEmpty(),
            translateModel = prefs.getString(KEY_TRANSLATE_MODEL, legacyModel)?.trim().orEmpty(),
            translateApiKey = prefs.getString(KEY_TRANSLATE_API_KEY, legacyApiKey)?.trim().orEmpty(),
            visionModel = prefs.getString(KEY_VISION_MODEL, "")?.trim().orEmpty(),
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            ignoreSimplifiedChinese = prefs.getBoolean(KEY_IGNORE_SIMPLIFIED, false),
            enableThinking = prefs.getBoolean(KEY_ENABLE_THINKING, false),
            thinkingBudget = prefs.getInt(KEY_THINKING_BUDGET, DEFAULT_THINKING_BUDGET),
            ocrEngine = OcrEngine.fromId(prefs.getString(KEY_OCR_ENGINE, OcrEngine.ML_KIT.id).orEmpty()).id,
            ocrSpeedMode = OcrSpeedMode.fromId(prefs.getString(KEY_OCR_SPEED_MODE, OcrSpeedMode.BALANCED.id).orEmpty()).id,
            translateEngine = TranslateEngine.fromId(prefs.getString(KEY_TRANSLATE_ENGINE, TranslateEngine.CLOUD.id).orEmpty()).id,
            baiduTranslateAppId = prefs.getString(KEY_BAIDU_TRANSLATE_APP_ID, "")?.trim().orEmpty(),
            baiduTranslateSecretKey = prefs.getString(KEY_BAIDU_TRANSLATE_SECRET_KEY, "")?.trim().orEmpty()
        )
    }

    fun saveSettings(settings: AppSettings) {
        prefs.edit()
            .putString(KEY_SOURCE_LANGUAGE, AppLanguage.fromId(settings.sourceLanguage).id)
            .putString(KEY_TARGET_LANGUAGE, AppLanguage.fromId(settings.targetLanguage).id)
            .putString(KEY_OCR_PROVIDER, AiProvider.fromId(settings.ocrProvider).id)
            .putString(KEY_OCR_BASE_URL, normalizeBaseUrl(settings.ocrBaseUrl))
            .putString(KEY_OCR_MODEL, settings.ocrModel.trim())
            .putString(KEY_OCR_API_KEY, settings.ocrApiKey.trim())
            .putString(KEY_TRANSLATE_PROVIDER, AiProvider.fromId(settings.translateProvider).id)
            .putString(KEY_TRANSLATE_BASE_URL, normalizeBaseUrl(settings.translateBaseUrl))
            .putString(KEY_TRANSLATE_MODEL, settings.translateModel.trim())
            .putString(KEY_TRANSLATE_API_KEY, settings.translateApiKey.trim())
            .putString(KEY_VISION_MODEL, settings.visionModel.trim())
            // 兼容旧版本字段，默认同步为翻译配置。
            .putString(KEY_PROVIDER, AiProvider.fromId(settings.translateProvider).id)
            .putString(KEY_BASE_URL, normalizeBaseUrl(settings.translateBaseUrl))
            .putString(KEY_MODEL, settings.translateModel.trim())
            .putString(KEY_API_KEY, settings.translateApiKey.trim())
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putBoolean(KEY_IGNORE_SIMPLIFIED, settings.ignoreSimplifiedChinese)
            .putBoolean(KEY_ENABLE_THINKING, settings.enableThinking)
            .putInt(KEY_THINKING_BUDGET, settings.thinkingBudget.coerceIn(1024, 131072))
            .putString(KEY_OCR_ENGINE, OcrEngine.fromId(settings.ocrEngine).id)
            .putString(KEY_OCR_SPEED_MODE, OcrSpeedMode.fromId(settings.ocrSpeedMode).id)
            .putString(KEY_TRANSLATE_ENGINE, TranslateEngine.fromId(settings.translateEngine).id)
            .putString(KEY_BAIDU_TRANSLATE_APP_ID, settings.baiduTranslateAppId.trim())
            .putString(KEY_BAIDU_TRANSLATE_SECRET_KEY, settings.baiduTranslateSecretKey.trim())
            .apply()
    }

    fun getProfileNames(): List<String> {
        val root = loadProfilesJson()
        val names = mutableListOf<String>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val name = keys.next().trim()
            if (name.isNotEmpty()) {
                names += name
            }
        }
        return names.sorted()
    }

    fun getProfile(name: String): AppSettings? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val root = loadProfilesJson()
        val profile = root.optJSONObject(trimmed) ?: return null
        return jsonToSettings(profile)
    }

    fun saveProfile(name: String, settings: AppSettings) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val root = loadProfilesJson()
        root.put(trimmed, settingsToJson(settings))
        prefs.edit()
            .putString(KEY_PROFILES_JSON, root.toString())
            .putString(KEY_LAST_PROFILE_NAME, trimmed)
            .apply()
    }

    /**
     * 记住「厂商 → API Key」。
     *
     * 用户要求 API Key 跟随厂商：换厂商时把各自的 key 带回来，而不是所有厂商共用一把
     * （2026-09-18 反馈「只要填写一次，就都是那个相同的 key」）。
     */
    fun getProviderApiKey(providerId: String): String {
        val id = AiProvider.fromId(providerId).id
        return loadProviderApiKeysJson().optString(id, "").trim()
    }

    fun saveProviderApiKey(providerId: String, apiKey: String) {
        val id = AiProvider.fromId(providerId).id
        val root = loadProviderApiKeysJson()
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) root.remove(id) else root.put(id, trimmed)
        prefs.edit().putString(KEY_PROVIDER_API_KEYS, root.toString()).apply()
    }

    fun renameProfile(oldName: String, newName: String): RenameProfileResult {
        val source = oldName.trim()
        val target = newName.trim()
        if (source.isEmpty() || target.isEmpty()) return RenameProfileResult.INVALID_NAME
        if (source == target) return RenameProfileResult.SUCCESS

        val root = loadProfilesJson()
        val payload = root.optJSONObject(source) ?: return RenameProfileResult.SOURCE_NOT_FOUND
        if (root.has(target)) return RenameProfileResult.TARGET_EXISTS

        root.remove(source)
        root.put(target, payload)

        val editor = prefs.edit().putString(KEY_PROFILES_JSON, root.toString())
        if (getLastProfileName() == source) {
            editor.putString(KEY_LAST_PROFILE_NAME, target)
        }
        if (getLastOcrProfileName() == source) {
            editor.putString(KEY_LAST_OCR_PROFILE_NAME, target)
        }
        if (getLastTranslateProfileName() == source) {
            editor.putString(KEY_LAST_TRANSLATE_PROFILE_NAME, target)
        }
        if (getLastTermProfileName() == source) {
            editor.putString(KEY_LAST_TERM_PROFILE_NAME, target)
        }
        editor.apply()
        return RenameProfileResult.SUCCESS
    }

    fun deleteProfile(name: String): List<String> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return getProfileNames()
        val root = loadProfilesJson()
        if (!root.has(trimmed)) return getProfileNames()
        root.remove(trimmed)
        val editor = prefs.edit()
            .putString(KEY_PROFILES_JSON, root.toString())
        if (getLastProfileName() == trimmed) {
            editor.putString(KEY_LAST_PROFILE_NAME, "")
        }
        if (getLastOcrProfileName() == trimmed) {
            editor.putString(KEY_LAST_OCR_PROFILE_NAME, "")
        }
        if (getLastTranslateProfileName() == trimmed) {
            editor.putString(KEY_LAST_TRANSLATE_PROFILE_NAME, "")
        }
        if (getLastTermProfileName() == trimmed) {
            editor.putString(KEY_LAST_TERM_PROFILE_NAME, "")
        }
        editor.apply()
        return getProfileNames()
    }

    /**
     * 擦字引擎档位（2026-11-20 起为两档：快速贴片 / 精细擦字；「模型擦字」实测不可用已撤下）。
     *
     * 迁移规则：读不到新 key 时回退旧布尔 [KEY_BROWSER_INPAINT_CLEAN]
     * （true → [EraseEngine.OPENCV]，false → [EraseEngine.FAST]），并把结果写回新 key。
     * **旧 key 保留不动**，随时可以回退到上一版；写回是一次性幂等操作。
     *
     * 为什么不是「只读新 key，默认值给 OPENCV」：老用户关过清理图的话，
     * 升级后会被静默改回「精细擦字」，观感与耗时都变了却没有任何提示。
     *
     * 已撤下的档位（AOT）由 [EraseEngine.fromId] 静默回落默认档，避免老设置把界面
     * 推进一个下拉里不存在的选项。
     */
    fun browserEraseEngine(): EraseEngine {
        // 独立于 [AppSettings]：它只影响浏览器渲染观感，不属于翻译 API 档案，
        // 放在档案里会被「切换配置档案 → saveSettings」连带重置。
        val stored = prefs.getString(KEY_BROWSER_ERASE_ENGINE, null)
        if (stored != null) return EraseEngine.fromId(stored)
        val migrated = if (prefs.getBoolean(KEY_BROWSER_INPAINT_CLEAN, true)) {
            EraseEngine.OPENCV
        } else {
            EraseEngine.FAST
        }
        prefs.edit().putString(KEY_BROWSER_ERASE_ENGINE, migrated.id).apply()
        return migrated
    }

    fun setBrowserEraseEngine(engine: EraseEngine) {
        prefs.edit()
            .putString(KEY_BROWSER_ERASE_ENGINE, engine.id)
            // 同步旧 key：上一版 APK 回退时读到的仍是用户最近一次的真实选择。
            .putBoolean(KEY_BROWSER_INPAINT_CLEAN, engine.needsCleanedImage)
            .apply()
    }

    /**
     * 内嵌浏览器「覆盖层渲染」开关（2026-09-29，默认开）。
     *
     * 开 = 译文画在 WebView 的 DOM 覆盖层上（对齐 C:\homework\translator 扩展：
     * 百分比场景 + cover/text 分层 + 清理图补丁，滚动零抖动）；
     * 关 = 旧的整图替换（成图 PNG 原位贴上）。场景下发失败时会话内自动回退整图，
     * 这个开关是给用户手动兜底的。
     */
    fun isBrowserDomOverlayEnabled(): Boolean {
        return prefs.getBoolean(KEY_BROWSER_DOM_OVERLAY, true)
    }

    fun setBrowserDomOverlayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BROWSER_DOM_OVERLAY, enabled).apply()
    }

    /**
     * OCR 低质量自动改用多模态模型重读（2026-10-14，默认开）。
     *
     * 本地识别过不了质量闸（分数低 / 读不出目标语言字符 / 空）且**云端 API 已配置**时，
     * 整图交给多模态模型重读。没配云端 API 时是纯 no-op。
     */
    fun isLowQualityVisionOcrEnabled(): Boolean {
        return prefs.getBoolean(KEY_LOW_QUALITY_VISION_OCR, true)
    }

    fun setLowQualityVisionOcrEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOW_QUALITY_VISION_OCR, enabled).apply()
    }

    /**
     * 翻译历史是否自动保存「页面缩略图」（2026-11-02，默认关）。
     *
     * 只对**开启之后新产生的历史记录**生效：原始截图在翻译结束后就回收了，
     * 旧记录无法补图。缩略图存原图；带框的标记版在查看时按历史里的气泡坐标实时生成，
     * 不额外占空间。
     *
     * 默认关：每页一张图虽然已经缩到 360px 宽，但 500 条历史仍会占十几 MB，
     * 由用户在「翻译历史」页自己决定是否开启。
     */
    fun isHistorySnapshotEnabled(): Boolean {
        return prefs.getBoolean(KEY_HISTORY_SNAPSHOT, false)
    }

    fun setHistorySnapshotEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HISTORY_SNAPSHOT, enabled).apply()
    }

    /**
     * 翻译「跨页上下文」开关（2026-11-12，默认开）。
     *
     * 参考 BallonsTranslator 的「+翻译历史」：翻译新页时把最近几页**已定稿**的
     * 台词注入提示词，统一人名、代词（他/她）与语气。只影响**句子缓存未命中**的
     * 新句（命中的句子沿用既定译文是刻意行为），token 成本受字符预算约束。
     *
     * 独立于 [AppSettings]：翻译行为偏好不属于翻译 API 档案，不能跟着配置档案
     * 切换被重置（与 [isLowQualityVisionOcrEnabled] 同一口径）。仅云端引擎生效。
     */
    fun isTranslationHistoryContextEnabled(): Boolean {
        return prefs.getBoolean(KEY_TRANSLATION_HISTORY_CONTEXT, true)
    }

    fun setTranslationHistoryContextEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TRANSLATION_HISTORY_CONTEXT, enabled).apply()
    }

    /**
     * 翻译「带图翻译」开关（2026-11-12，**默认关**）。
     *
     * 参考 manga-image-translator chatgpt_2stage 的 stage2_send_image：把页面图随
     * 翻译请求一起发给**多模态**翻译模型，让模型看到说话人/场景/拟声词样式。
     * 默认关：只有翻译模型本身支持视觉才有意义，且会增加耗时与 token；模型不支持时
     * 自动降级纯文本重发（见 OpenAiVisionClient 的 translate_image_fallback）。
     */
    fun isTranslationVisionContextEnabled(): Boolean {
        return prefs.getBoolean(KEY_TRANSLATION_VISION_CONTEXT, false)
    }

    fun setTranslationVisionContextEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TRANSLATION_VISION_CONTEXT, enabled).apply()
    }

    /**
     * 内嵌浏览器默认搜索引擎（2026-09-28 用户反馈：写死 Google，国内用不了）。
     * 同样是独立 pref（不属于翻译 API 档案），默认 [BrowserSearchEngine.DEFAULT] = 必应。
     */
    fun getBrowserSearchEngine(): BrowserSearchEngine {
        return BrowserSearchEngine.fromId(prefs.getString(KEY_BROWSER_SEARCH_ENGINE, null))
    }

    fun setBrowserSearchEngine(engine: BrowserSearchEngine) {
        prefs.edit().putString(KEY_BROWSER_SEARCH_ENGINE, engine.id).apply()
    }

    /**
     * 内嵌浏览器「站点适配」总开关（2026-09-30，默认开）。
     *
     * 开 = 按当前站点套用 [BrowserSiteAdapterRegistry] 里的规则（额外选择器 /
     * 排除区 / 更合适的尺寸阈值），换取「更多站点能扫到漫画页图」；
     * 关 = 只跑通用层（懒加载属性 / srcset / 背景图 / 滚动容器坐标仍然生效），
     * 用于「某个站适配后反而更糟」时快速回退。
     */
    fun isBrowserSiteAdapterEnabled(): Boolean {
        return prefs.getBoolean(KEY_BROWSER_SITE_ADAPTER, true)
    }

    fun setBrowserSiteAdapterEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BROWSER_SITE_ADAPTER, enabled).apply()
    }

    /**
     * 内嵌浏览器悬浮**组**的最后位置（2026-11-01 用户反馈「重新进入网页总是回到默认位置」）。
     *
     * 2026-11-01 起网页文字球与漫画球合成一组，只存一份位置；编码的是**下方漫画球的锚点**，
     * 旧版本存的也是漫画球位置，因此升级后不需要迁移。
     *
     * 存的是**可移动范围内的比例**而不是像素：0 = 左/上边缘，1 = 右/下边缘。
     * 旋转屏幕、分屏、换设备后仍落在相同的相对位置，恢复时再按当前容器夹紧。
     *
     * 独立于 [AppSettings]：悬浮球位置不属于翻译 API 档案，不能跟着配置档案切换被重置
     * （与 [browserEraseEngine] / [isBrowserDomOverlayEnabled] 同一口径）。
     */
    fun getBrowserFloatingBallPosition(): BrowserFloatingBallPosition? {
        val x = prefs.getFloat(KEY_BROWSER_FLOATING_BALL_X_RATIO, Float.NaN)
        val y = prefs.getFloat(KEY_BROWSER_FLOATING_BALL_Y_RATIO, Float.NaN)
        if (!x.isFinite() || !y.isFinite()) return null
        if (x !in 0f..1f || y !in 0f..1f) return null
        return BrowserFloatingBallPosition(xRatio = x, yRatio = y)
    }

    fun setBrowserFloatingBallPosition(xRatio: Float, yRatio: Float) {
        if (!xRatio.isFinite() || !yRatio.isFinite()) return
        prefs.edit()
            .putFloat(KEY_BROWSER_FLOATING_BALL_X_RATIO, xRatio.coerceIn(0f, 1f))
            .putFloat(KEY_BROWSER_FLOATING_BALL_Y_RATIO, yRatio.coerceIn(0f, 1f))
            .apply()
    }

    /**
     * 浏览器源语言（2026-11-01 用户定稿：首页没有自动检测，网页里默认自动检测）。
     *
     * 独立 pref：网页里选 `auto` 不能写进 [AppSettings.sourceLanguage]，
     * 否则首页/悬浮球截图会跟着变成“自动检测”，而截图链路没有页面可读。
     * 默认 `auto`；具体语言值只接受 [AppLanguage] 的 id。
     */
    fun getBrowserSourceLanguage(): String {
        return BrowserSourceLanguage.normalize(
            prefs.getString(KEY_BROWSER_SOURCE_LANGUAGE, BrowserSourceLanguage.AUTO).orEmpty()
        )
    }

    fun setBrowserSourceLanguage(languageId: String) {
        prefs.edit()
            .putString(KEY_BROWSER_SOURCE_LANGUAGE, BrowserSourceLanguage.normalize(languageId))
            .apply()
    }

    /**
     * 单独关掉的站点适配 id 集合。
     *
     * 为什么要「逐站关闭」而不只留总开关：某个站的选择器失效时，用户不该被迫
     * 为了这一个站牺牲其它站。落盘为 JSON 数组，解析失败一律当空集（宁可多套用
     * 规则，也不要因为坏数据把所有适配都废掉）。
     */
    fun browserDisabledSiteAdapters(): Set<String> {
        val raw = prefs.getString(KEY_BROWSER_DISABLED_SITES, null)?.trim().orEmpty()
        if (raw.isEmpty()) return emptySet()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                array.optString(index).trim().lowercase().takeIf { it.isNotEmpty() }
            }.toSet()
        }.getOrDefault(emptySet())
    }

    /** 逐站开/关；返回操作后的完整集合（调用方直接拿去更新 UI 状态）。 */
    fun setBrowserSiteAdapterDisabled(adapterId: String, disabled: Boolean): Set<String> {
        val id = adapterId.trim().lowercase()
        if (id.isEmpty() || id == BrowserSiteAdapter.GENERIC.id) return browserDisabledSiteAdapters()
        val next = browserDisabledSiteAdapters().toMutableSet()
        if (disabled) next += id else next -= id
        prefs.edit().putString(KEY_BROWSER_DISABLED_SITES, JSONArray(next.toList()).toString()).apply()
        return next
    }

    fun getLastProfileName(): String {
        return prefs.getString(KEY_LAST_PROFILE_NAME, "")?.trim().orEmpty()
    }

    fun getLastOcrProfileName(): String {
        return prefs.getString(KEY_LAST_OCR_PROFILE_NAME, "")?.trim().orEmpty()
    }

    fun setLastOcrProfileName(name: String) {
        prefs.edit().putString(KEY_LAST_OCR_PROFILE_NAME, name.trim()).apply()
    }

    fun getLastTranslateProfileName(): String {
        return prefs.getString(KEY_LAST_TRANSLATE_PROFILE_NAME, "")?.trim().orEmpty()
    }

    fun setLastTranslateProfileName(name: String) {
        prefs.edit().putString(KEY_LAST_TRANSLATE_PROFILE_NAME, name.trim()).apply()
    }

    /**
     * 「AI 术语提取」用的档案指针（2026-10-31）。
     *
     * 与 [getLastOcrProfileName] 同构：**空 = 跟随翻译配置**，非空 = 用那个档案的
     * 厂商 / Base URL / Key。存在的理由：翻译引擎切到百度或 ML Kit 时没有 OpenAI 兼容的
     * key，术语提取就完全用不了；用户需要能单独给它指一个云端档案。
     */
    fun getLastTermProfileName(): String {
        return prefs.getString(KEY_LAST_TERM_PROFILE_NAME, "")?.trim().orEmpty()
    }

    fun setLastTermProfileName(name: String) {
        prefs.edit().putString(KEY_LAST_TERM_PROFILE_NAME, name.trim()).apply()
    }

    fun getBaiduOcrUsage(limit: Int = BAIDU_OCR_MONTHLY_LIMIT): MonthlyQuotaUsage {
        synchronized(quotaLock) {
            val normalizedLimit = limit.coerceAtLeast(1)
            val currentMonth = YearMonth.now().toString()
            val storedMonth = prefs.getString(KEY_BAIDU_OCR_MONTH, "")?.trim().orEmpty()
            val storedCount = prefs.getInt(KEY_BAIDU_OCR_MONTH_COUNT, 0).coerceAtLeast(0)
            if (storedMonth == currentMonth) {
                return MonthlyQuotaUsage(month = currentMonth, used = storedCount, limit = normalizedLimit)
            }
            prefs.edit()
                .putString(KEY_BAIDU_OCR_MONTH, currentMonth)
                .putInt(KEY_BAIDU_OCR_MONTH_COUNT, 0)
                .apply()
            return MonthlyQuotaUsage(month = currentMonth, used = 0, limit = normalizedLimit)
        }
    }

    fun incrementBaiduOcrUsage(limit: Int = BAIDU_OCR_MONTHLY_LIMIT): MonthlyQuotaUsage {
        synchronized(quotaLock) {
            val current = getBaiduOcrUsage(limit)
            if (current.used >= current.limit) return current
            val nextUsed = current.used + 1
            prefs.edit()
                .putString(KEY_BAIDU_OCR_MONTH, current.month)
                .putInt(KEY_BAIDU_OCR_MONTH_COUNT, nextUsed)
                .apply()
            return current.copy(used = nextUsed)
        }
    }

    private fun normalizeBaseUrl(baseUrl: String): String {
        var normalized = baseUrl.trim().trimEnd('/')
        normalized = normalized.replace(Regex("/chat/completions$", RegexOption.IGNORE_CASE), "")
        normalized = normalized.replace(Regex("/responses$", RegexOption.IGNORE_CASE), "")
        return normalized
    }

    private fun loadProfilesJson(): JSONObject {
        val raw = prefs.getString(KEY_PROFILES_JSON, "{}").orEmpty()
        return runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
    }

    private fun loadProviderApiKeysJson(): JSONObject {
        val raw = prefs.getString(KEY_PROVIDER_API_KEYS, "{}").orEmpty()
        return runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
    }

    private fun settingsToJson(settings: AppSettings): JSONObject {
        return JSONObject()
            .put("sourceLanguage", AppLanguage.fromId(settings.sourceLanguage).id)
            .put("targetLanguage", AppLanguage.fromId(settings.targetLanguage).id)
            .put("ocrProvider", AiProvider.fromId(settings.ocrProvider).id)
            .put("ocrBaseUrl", normalizeBaseUrl(settings.ocrBaseUrl))
            .put("ocrModel", settings.ocrModel.trim())
            .put("ocrApiKey", settings.ocrApiKey.trim())
            .put("translateProvider", AiProvider.fromId(settings.translateProvider).id)
            .put("translateBaseUrl", normalizeBaseUrl(settings.translateBaseUrl))
            .put("translateModel", settings.translateModel.trim())
            .put("translateApiKey", settings.translateApiKey.trim())
            .put("visionModel", settings.visionModel.trim())
            // 保留旧字段供旧客户端读取
            .put("provider", AiProvider.fromId(settings.translateProvider).id)
            .put("baseUrl", normalizeBaseUrl(settings.translateBaseUrl))
            .put("model", settings.translateModel.trim())
            .put("apiKey", settings.translateApiKey.trim())
            .put("enabled", settings.enabled)
            .put("ignoreSimplifiedChinese", settings.ignoreSimplifiedChinese)
            .put("enableThinking", settings.enableThinking)
            .put("thinkingBudget", settings.thinkingBudget.coerceIn(1024, 131072))
            .put("ocrEngine", OcrEngine.fromId(settings.ocrEngine).id)
            .put("ocrSpeedMode", OcrSpeedMode.fromId(settings.ocrSpeedMode).id)
            .put("translateEngine", TranslateEngine.fromId(settings.translateEngine).id)
            .put("baiduTranslateAppId", settings.baiduTranslateAppId.trim())
            .put("baiduTranslateSecretKey", settings.baiduTranslateSecretKey.trim())
    }

    private fun jsonToSettings(json: JSONObject): AppSettings {
        val legacyProvider = AiProvider.fromId(json.optString("provider", AiProvider.OPENAI.id)).id
        val legacyBaseUrl = json.optString("baseUrl", "").trim()
        val legacyModel = json.optString("model", "gpt-4o-mini").trim()
        val legacyApiKey = json.optString("apiKey", "").trim()
        return AppSettings(
            sourceLanguage = AppLanguage.fromId(json.optString("sourceLanguage", AppLanguage.ENGLISH.id)).id,
            targetLanguage = AppLanguage.fromId(json.optString("targetLanguage", AppLanguage.CHINESE_SIMPLIFIED.id)).id,
            ocrProvider = AiProvider.fromId(json.optString("ocrProvider", legacyProvider)).id,
            ocrBaseUrl = json.optString("ocrBaseUrl", legacyBaseUrl).trim(),
            ocrModel = json.optString("ocrModel", legacyModel).trim(),
            ocrApiKey = json.optString("ocrApiKey", legacyApiKey).trim(),
            translateProvider = AiProvider.fromId(json.optString("translateProvider", legacyProvider)).id,
            translateBaseUrl = json.optString("translateBaseUrl", legacyBaseUrl).trim(),
            translateModel = json.optString("translateModel", legacyModel).trim(),
            translateApiKey = json.optString("translateApiKey", legacyApiKey).trim(),
            visionModel = json.optString("visionModel", "").trim(),
            enabled = json.optBoolean("enabled", true),
            ignoreSimplifiedChinese = json.optBoolean("ignoreSimplifiedChinese", false),
            enableThinking = json.optBoolean("enableThinking", false),
            thinkingBudget = json.optInt("thinkingBudget", DEFAULT_THINKING_BUDGET).coerceIn(1024, 131072),
            ocrEngine = OcrEngine.fromId(json.optString("ocrEngine", OcrEngine.ML_KIT.id)).id,
            ocrSpeedMode = OcrSpeedMode.fromId(json.optString("ocrSpeedMode", OcrSpeedMode.BALANCED.id)).id,
            translateEngine = TranslateEngine.fromId(json.optString("translateEngine", TranslateEngine.CLOUD.id)).id,
            baiduTranslateAppId = json.optString("baiduTranslateAppId", "").trim(),
            baiduTranslateSecretKey = json.optString("baiduTranslateSecretKey", "").trim()
        )
    }

    private companion object {
        const val PREF_NAME = "mt_settings_secure"
        const val KEY_PROVIDER = "provider"
        const val KEY_BASE_URL = "base_url"
        const val KEY_MODEL = "model"
        const val KEY_API_KEY = "api_key"
        const val KEY_SOURCE_LANGUAGE = "source_language"
        const val KEY_TARGET_LANGUAGE = "target_language"
        const val KEY_OCR_PROVIDER = "ocr_provider"
        const val KEY_OCR_BASE_URL = "ocr_base_url"
        const val KEY_OCR_MODEL = "ocr_model"
        const val KEY_OCR_API_KEY = "ocr_api_key"
        const val KEY_TRANSLATE_PROVIDER = "translate_provider"
        const val KEY_TRANSLATE_BASE_URL = "translate_base_url"
        const val KEY_TRANSLATE_MODEL = "translate_model"
        const val KEY_TRANSLATE_API_KEY = "translate_api_key"
        const val KEY_ENABLED = "enabled"
        const val KEY_IGNORE_SIMPLIFIED = "ignore_simplified"
        const val KEY_ENABLE_THINKING = "enable_thinking"
        const val KEY_THINKING_BUDGET = "thinking_budget"
        const val KEY_PROFILES_JSON = "profiles_json"
        const val KEY_PROVIDER_API_KEYS = "provider_api_keys_json"
        const val KEY_LAST_PROFILE_NAME = "last_profile_name"
        const val KEY_LAST_OCR_PROFILE_NAME = "last_ocr_profile_name"
        const val KEY_LAST_TRANSLATE_PROFILE_NAME = "last_translate_profile_name"
        const val KEY_LAST_TERM_PROFILE_NAME = "last_term_profile_name"
        const val KEY_BAIDU_OCR_MONTH = "baidu_ocr_month"
        const val KEY_BAIDU_OCR_MONTH_COUNT = "baidu_ocr_month_count"
        const val KEY_OCR_ENGINE = "ocr_engine"
        const val KEY_OCR_SPEED_MODE = "ocr_speed_mode"
        const val KEY_TRANSLATE_ENGINE = "translate_engine"
        const val KEY_BAIDU_TRANSLATE_APP_ID = "baidu_translate_app_id"
        const val KEY_BAIDU_TRANSLATE_SECRET_KEY = "baidu_translate_secret_key"
        const val KEY_BROWSER_INPAINT_CLEAN = "browser_inpaint_clean"
        /** 擦字引擎三档（2026-11-20）。取代 [KEY_BROWSER_INPAINT_CLEAN]，旧 key 保留做迁移。 */
        const val KEY_BROWSER_ERASE_ENGINE = "browser_erase_engine"
        const val KEY_BROWSER_DOM_OVERLAY = "browser_dom_overlay"
        const val KEY_VISION_MODEL = "vision_model"
        const val KEY_LOW_QUALITY_VISION_OCR = "low_quality_vision_ocr"
        const val KEY_HISTORY_SNAPSHOT = "history_snapshot"
        const val KEY_BROWSER_SEARCH_ENGINE = "browser_search_engine"
        const val KEY_BROWSER_SITE_ADAPTER = "browser_site_adapter"
        const val KEY_BROWSER_DISABLED_SITES = "browser_disabled_sites"
        const val KEY_BROWSER_FLOATING_BALL_X_RATIO = "browser_floating_ball_x_ratio"
        const val KEY_BROWSER_FLOATING_BALL_Y_RATIO = "browser_floating_ball_y_ratio"
        const val KEY_BROWSER_SOURCE_LANGUAGE = "browser_source_language"
        const val KEY_TRANSLATION_HISTORY_CONTEXT = "translation_history_context"
        const val KEY_TRANSLATION_VISION_CONTEXT = "translation_vision_context"
        const val DEFAULT_THINKING_BUDGET = 8192
        const val BAIDU_OCR_MONTHLY_LIMIT = 500
    }
}

enum class RenameProfileResult {
    SUCCESS,
    INVALID_NAME,
    SOURCE_NOT_FOUND,
    TARGET_EXISTS
}

data class MonthlyQuotaUsage(
    val month: String,
    val used: Int,
    val limit: Int
) {
    val remaining: Int get() = (limit - used).coerceAtLeast(0)
}

/**
 * 悬浮球在可移动范围内的归一化位置。
 *
 * `0f` = 左/上边缘，`1f` = 右/下边缘；恢复时按当前容器尺寸换算回像素并夹紧。
 */
data class BrowserFloatingBallPosition(
    val xRatio: Float,
    val yRatio: Float
)
