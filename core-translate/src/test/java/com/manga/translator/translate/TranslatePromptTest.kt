package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文本翻译提示词（2026-10-15 对齐参考插件的重写）。
 *
 * 用户反馈「插件的翻译效果比手机上的好」—— 对齐后的三条主干在这里钉住：
 * system 角色声明（漫画台词 + 源/目标语言）、质量规则、术语表按批过滤。
 */
class TranslatePromptTest {

    private val client = OpenAiVisionClient()

    @Test
    fun systemPrompt_declaresMangaDialogueRoleAndLanguagePair() {
        val prompt = client.buildTranslateSystemPrompt("ja", "zh-cn")
        assertTrue(prompt.contains("manga dialogue translator"))
        assertTrue(prompt.contains("Translate from Japanese to Simplified Chinese"))
        assertTrue(prompt.contains("JSON"))
    }

    @Test
    fun userPrompt_containsQualityRulesAndBatchCount() {
        val prompt = client.buildTranslatePrompt(
            texts = listOf("케이지라고요!!", "접속종료를 하려면 죽거나"),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn"
        )
        // 不增删信息 / 语气口语化 / 保留引号 / 专有名词不留原文 / 拟声词不丢
        assertTrue(prompt.contains("do not add information"))
        assertTrue(prompt.contains("natural spoken Simplified Chinese"))
        assertTrue(prompt.contains("quoted"))
        assertTrue(prompt.contains("never left in the source script"))
        assertTrue(prompt.contains("Onomatopoeia"))
        // 批内数量（拆批重试时每批的 prompt 各自带自己的数量）
        assertTrue(prompt.contains("input length = 2"))
        // 旧版的「全量术语表照抄」不应在无词条时出现
        assertFalse(prompt.contains("glossary"))
    }

    @Test
    fun userPrompt_requiresInputIndexesAndWarnsContextLabelsAreNotIndexes() {
        val page = listOf("첫 줄", "둘째 줄", "셋째 줄")
        val prompt = client.buildTranslatePrompt(
            texts = listOf("첫 줄", "셋째 줄"),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn",
            pageContext = page
        )
        // 输入是带 i 的对象数组，模型不需要自己数第几个（数错就会整批错位）。
        assertTrue(prompt.contains("INPUT_TEXTS_JSON is an array of objects"))
        assertTrue(prompt.contains("Translate only the \"text\" field"))
        assertTrue(prompt.contains("never renumber by page order"))
        // 上下文标号刻意与输入序号区分开。
        assertTrue(prompt.contains("[C1]"))
        assertFalse(prompt.contains("[1] 첫 줄"))
    }

    @Test
    fun userPrompt_injectsOnlyGlossaryTermsPresentInThisBatch() {
        val glossary = listOf(
            GlossaryTerm("케이지", "笼子"),
            GlossaryTerm("레온", "莱昂"),
            GlossaryTerm("미수", "未遂")
        )
        val prompt = client.buildTranslatePrompt(
            texts = listOf("케이지라고요!!"),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn",
            glossary = glossary
        )
        // 这批真正出现的词条要注入……
        assertTrue(prompt.contains("케이지=笼子"))
        // ……没出现的词条不能整表照抄（稀释指令 = 插件对照出的第二条差距）
        assertFalse(prompt.contains("레온=莱昂"))
        assertFalse(prompt.contains("미수=未遂"))
    }

    @Test
    fun userPrompt_matchesKoreanParticleVariantsWhenFilteringGlossary() {
        val glossary = listOf(GlossaryTerm("레오나르도", "莱昂纳多"))
        val prompt = client.buildTranslatePrompt(
            texts = listOf("레오나르도는 웃었다"),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn",
            glossary = glossary
        )
        assertTrue(prompt.contains("레오나르도=莱昂纳多"))
    }

    @Test
    fun userPrompt_doesNotInjectLatinTermInsideLongerWord() {
        val glossary = listOf(GlossaryTerm("king", "国王"))
        val prompt = client.buildTranslatePrompt(
            texts = listOf("kingdom"),
            sourceLanguageId = "en",
            targetLanguageId = "zh-cn",
            glossary = glossary
        )
        assertFalse(prompt.contains("king=国王"))
    }

    @Test
    fun userPrompt_injectsFullPageContextWhenBatchIsOnlyMissingLines() {
        // 2026-10-18 用户选 A：整页台词是上下文，本次只翻未命中的那一句。
        val page = listOf("첫 줄", "둘째 줄", "셋째 줄")
        val prompt = client.buildTranslatePrompt(
            texts = listOf("둘째 줄"),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn",
            pageContext = page
        )
        assertTrue(prompt.contains("context only"))
        assertTrue(prompt.contains("[C1] 첫 줄"))
        assertTrue(prompt.contains("[C3] 셋째 줄"))
        assertTrue(prompt.contains("Context labels C1..Cn are NOT input indices"))
        assertTrue(prompt.contains("do not translate the context lines"))
        // 本批仍然只要求 1 条输出，不能把上下文也翻出来。
        assertTrue(prompt.contains("input length = 1"))
    }

    @Test
    fun userPrompt_doesNotDuplicateContextWhenBatchIsWholePage() {
        val texts = listOf("첫 줄", "둘째 줄")
        val prompt = client.buildTranslatePrompt(
            texts = texts,
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn",
            pageContext = texts
        )
        assertFalse(prompt.contains("context only"))
    }

    @Test
    fun pageContextBlock_capsLinesAndMarksTruncation() {
        val page = (1..120).map { "line$it" }
        val block = requireNotNull(client.buildPageContextBlock(page, listOf("line1")))
        assertTrue(block.contains("context truncated"))
        assertEquals(80, Regex("\\[C\\d+\\]").findAll(block).count())
    }

    @Test
    fun languageDisplayName_coversSupportedIds() {
        assertEquals("Simplified Chinese", client.languageDisplayName("zh-cn"))
        assertEquals("Traditional Chinese", client.languageDisplayName("zh-tw"))
        assertEquals("English", client.languageDisplayName("en"))
        assertEquals("Korean", client.languageDisplayName("ko"))
        assertEquals("Japanese", client.languageDisplayName("ja"))
        // 自动检测（网页 auto 兜底到云端时不能把源语言误写成中文）
        assertEquals("the source language (auto-detected)", client.languageDisplayName("auto"))
        // 未知 id 兜底到默认目标语言，不能抛异常
        assertEquals("Simplified Chinese", client.languageDisplayName("fr"))
    }

    @Test
    fun systemPrompt_autoSourceDoesNotClaimChinese() {
        val prompt = client.buildTranslateSystemPrompt("auto", "zh-cn")
        assertTrue(prompt.contains("Translate from the source language (auto-detected)"))
        assertFalse(prompt.contains("Translate from Simplified Chinese"))
    }

    // ---- 跨页上下文（2026-11-12）：H 标号块 ----

    @Test
    fun historyContextBlock_labelsLinesAndGuardsAgainstMixing() {
        val history = listOf(
            "지수는 대답하지 않았다 => 智秀没有回答",
            "「다시 만나자」 => 「再见吧」"
        )
        val block = requireNotNull(client.buildHistoryContextBlock(history))
        assertTrue(block.contains("[H1] 지수는 대답하지 않았다 => 智秀没有回答"))
        assertTrue(block.contains("[H2] 「다시 만나자」 => 「再见吧」"))
        // 三条防混用指令：不翻译、不照抄、H 不是输入序号。
        assertTrue(block.contains("Do NOT translate these lines"))
        assertTrue(block.contains("do NOT copy"))
        assertTrue(block.contains("H labels are NOT input indices"))
        // 空历史不注入。
        assertTrue(client.buildHistoryContextBlock(emptyList()) == null)
    }

    @Test
    fun userPrompt_placesHistoryBeforePageContextAndKeepsInputContract() {
        val prompt = client.buildTranslatePrompt(
            texts = listOf("새 줄"),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn",
            pageContext = listOf("바로 앞 대사", "새 줄"),
            historyContext = listOf("옛 줄 => 旧句")
        )
        val historyPos = prompt.indexOf("[H1]")
        val pagePos = prompt.indexOf("[C1]")
        assertTrue(historyPos in 0 until pagePos)
        // 输出数量契约不受上下文影响：仍然只要 1 条。
        assertTrue(prompt.contains("input length = 1"))
    }

    @Test
    fun historyContextBlock_capsLinesAndMarksTruncation() {
        val history = (1..120).map { "h$it => 行$it" }
        val block = requireNotNull(client.buildHistoryContextBlock(history))
        assertTrue(block.contains("earlier pages truncated"))
        assertEquals(60, Regex("\\[H\\d+\\]").findAll(block).count())
    }

    // ---- 带图翻译（2026-11-12）：提示行 + 请求体形状 ----

    @Test
    fun userPrompt_mentionsAttachedImageWhenHasImage() {
        val withImage = client.buildTranslatePrompt(
            texts = listOf("안녕"),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn",
            hasImage = true
        )
        assertTrue(withImage.contains("An image of this comic page is attached"))
        assertTrue(withImage.contains("output contract is unchanged"))
        // 无图时不出现，避免误导纯文本模型。
        val withoutImage = client.buildTranslatePrompt(
            texts = listOf("안녕"),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn"
        )
        assertFalse(withoutImage.contains("image of this comic page"))
    }

    @Test
    fun textTranslateBody_attachesImageAsMixedContentArray() {
        val body = client.buildTextTranslateBody(
            model = "qwen-vl-max-latest",
            systemPrompt = "sys",
            prompt = "translate",
            inputTextsJson = "[{\"i\":0,\"text\":\"안녕\"}]",
            useJsonResponseFormat = true,
            thinking = ThinkingMode.OMIT,
            thinkingBudget = 1024,
            providerId = "qwen",
            pageImageDataUrl = "data:image/jpeg;base64,QUJD"
        )
        val userMessage = body.getJSONArray("messages").getJSONObject(1)
        val content = userMessage.get("content")
        assertTrue("user content should be a JSONArray when image attached", content is org.json.JSONArray)
        content as org.json.JSONArray
        assertEquals(2, content.length())
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertTrue(content.getJSONObject(0).getString("text").contains("INPUT_TEXTS_JSON="))
        assertEquals("image_url", content.getJSONObject(1).getString("type"))
        assertEquals(
            "data:image/jpeg;base64,QUJD",
            content.getJSONObject(1).getJSONObject("image_url").getString("url")
        )
    }

    @Test
    fun textTranslateBody_keepsPlainStringContentWithoutImage() {
        val body = client.buildTextTranslateBody(
            model = "gpt-4o-mini",
            systemPrompt = "sys",
            prompt = "translate",
            inputTextsJson = "[{\"i\":0,\"text\":\"hi\"}]",
            useJsonResponseFormat = true,
            thinking = ThinkingMode.OMIT,
            thinkingBudget = 1024,
            providerId = "openai"
        )
        val userMessage = body.getJSONArray("messages").getJSONObject(1)
        // 旧行为：无图时 user content 仍是纯字符串。
        assertEquals(
            "translate\nINPUT_TEXTS_JSON=[{\"i\":0,\"text\":\"hi\"}]",
            userMessage.getString("content")
        )
    }

    @Test
    fun continuationPrompt_instructsWholeSentenceTranslationWithSplitBack() {
        val prompt = client.buildTranslatePrompt(
            texts = listOf("태양의 신전에서도, 언론에서도", "이 사제의 실종 경우를 모른다니."),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn",
            continuationFlags = listOf(true, false)
        )
        // cont 行必须整句理解、按气泡拆回；cont 行不许补句末标点。
        assertTrue(prompt.contains("\"cont\": true"))
        assertTrue(prompt.contains("ONE sentence"))
        assertTrue(prompt.contains("divide your translation back"))
        assertTrue(prompt.contains("must NOT end with sentence-final punctuation"))
        // 输出契约仍是一行一条，i 不变。
        assertTrue(prompt.contains("exactly one output object per input"))
    }

    @Test
    fun continuationPrompt_omittedWhenNoLineMarked() {
        val prompt = client.buildTranslatePrompt(
            texts = listOf("첫 문장.", "둘째 문장."),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn"
        )
        // 无 cont 标记时不注入连句指令（注意 prompt 本来就有 context 一词，不能查子串 cont）。
        assertFalse(prompt.contains("\"cont\": true"))
        assertFalse(prompt.contains("divide your translation back"))
    }

    @Test
    fun indexedInputJson_carriesContOnlyForMarkedLines() {
        val json = client.buildIndexedInputJson(
            listOf("앞 반쪽,", "뒤 반쪽.", "온전한 문장."),
            continuationFlags = listOf(true, false, false)
        )
        val array = org.json.JSONArray(json)
        assertEquals(3, array.length())
        assertEquals(0, array.getJSONObject(0).getInt("i"))
        assertEquals(true, array.getJSONObject(0).getBoolean("cont"))
        // 未标记的行不写 cont 字段，保持旧形态。
        assertFalse(array.getJSONObject(1).has("cont"))
        assertFalse(array.getJSONObject(2).has("cont"))
    }

    @Test
    fun indexedInputJson_withoutFlags_staysBackwardCompatible() {
        val json = client.buildIndexedInputJson(listOf("hi", "yo"))
        val array = org.json.JSONArray(json)
        assertEquals("{\"i\":0,\"text\":\"hi\"}", array.getJSONObject(0).toString())
        assertEquals("{\"i\":1,\"text\":\"yo\"}", array.getJSONObject(1).toString())
    }

    @Test
    fun prevLinePrompt_instructsWholeSentenceWithSplitBackAndPrevT() {
        val prompt = client.buildTranslatePrompt(
            texts = listOf("이 사제의 실종 경우를 모른다니."),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn",
            hasPrevLine = true
        )
        // prev = 上一页末尾片段；整句翻，t 只回本行部分，prev 半句进可选 prev_t。
        assertTrue(prompt.contains("\"prev\""))
        assertTrue(prompt.contains("ONE sentence"))
        assertTrue(prompt.contains("ONLY the part"))
        assertTrue(prompt.contains("prev_t"))
        assertTrue(prompt.contains("must never appear in \\\"t\\\"") || prompt.contains("never appear"))
    }

    @Test
    fun prevLinePrompt_omittedWhenNoPrevAttached() {
        val prompt = client.buildTranslatePrompt(
            texts = listOf("온전한 문장."),
            sourceLanguageId = "ko",
            targetLanguageId = "zh-cn"
        )
        assertFalse(prompt.contains("prev_t"))
    }

    @Test
    fun indexedInputJson_carriesPrevOnAttachedLineOnly() {
        val json = client.buildIndexedInputJson(
            listOf("이 사제의 실종 경우를 모른다니.", "다른 문장."),
            prevIndexInChunk = 0,
            prevText = "태양의 신전에서도, 언론에서도"
        )
        val array = org.json.JSONArray(json)
        assertEquals("태양의 신전에서도, 언론에서도", array.getJSONObject(0).getString("prev"))
        assertFalse(array.getJSONObject(1).has("prev"))
    }
}
