package com.manga.translator.translate

/**
 * 跨气泡连句检测（2026-11-19）。
 *
 * 漫画排版经常把一句话拆进两个气泡（真机案例：「태양의 신전에서도, 언론에서도」+
 * 「이 사제의 실종 경우를 모른다니.」，其实是「就连太阳神殿和新闻界都不知道这位神父
 * 失踪一事」一整句）。按气泡逐条独立翻译时，前半句没有谓语、后半句没有主语，
 * 引擎只能各自硬翻：给前半句补句号、给后半句补一个凭空的主语，读起来就是残片。
 *
 * 这里按「句末形态」给每条原文打 cont 标记：话没说完、连着下一条。命中的行在云端
 * 翻译输入里带 "cont": true（见 OpenAiVisionClient.buildTranslatePrompt），让模型把
 * 整句一起理解、再按气泡把译文拆回去；渲染端不变，仍是每个气泡贴自己的片段。
 *
 * 启发式刻意保守：只认明确的续接标点，或「几乎不可能用来收尾」的连接语尾/助词。
 * 误标的代价只是模型少加一个句号（输出契约不变、仍是每行一条译文），漏标的代价
 * 才是残片译文，所以拿不准一律不标。
 */
object CrossBubbleContinuation {

    /**
     * 逐行计算 cont 标记。最后一行永远是 false（没有「下一条」可连），
     * 空行/纯符号行也是 false。
     */
    fun continuationFlags(texts: List<String>, sourceLanguageId: String): List<Boolean> {
        return List(texts.size) { index ->
            index < texts.lastIndex && isSentenceIncomplete(texts[index], sourceLanguageId)
        }
    }

    /**
     * 单行判断：true = 这行在句中结束，话大概率连着下一行。
     *
     * 判定顺序：
     * 1. 去掉收尾引号/括号（台词常整句包起来）；
     * 2. 行尾是句末标点（。.!？?…）→ 完整句，不标；
     * 3. 行尾是续接标点（逗号/顿号/冒号/破折号）→ 标；
     * 4. 行尾落在该语言的连接语尾/助词上 → 标（用户案例「언론에서도」走这条）。
     */
    fun isSentenceIncomplete(text: String, sourceLanguageId: String): Boolean {
        val core = stripClosingQuotes(text.trim().replace(Regex("\\s+"), " "))
        if (core.isEmpty()) return false
        val last = core.last()
        if (last in FINAL_PUNCTUATION) return false
        if (last in CONTINUATION_PUNCTUATION) return true
        if (core.length < 2) return false
        return when (sourceLanguageId.lowercase().substringBefore('-')) {
            "ko" -> endsWithAny(core, KO_INCOMPLETE_ENDINGS)
            "ja" -> endsWithAny(core, JA_INCOMPLETE_ENDINGS)
            "en" -> lastWord(core) in EN_INCOMPLETE_WORDS
            else -> false
        }
    }

    /** 句末标点：出现在行尾说明这句话在本行内结束。省略号按「已收尾」处理（保守）。 */
    private val FINAL_PUNCTUATION = "。．.!！?？…‥"

    /** 续接标点：话明显没说完。连字符/波浪线也常见于跨气泡断句。 */
    private val CONTINUATION_PUNCTUATION = "、，,；;：:—–－―~～-"

    /** 收尾引号/括号：先剥掉再看真正的句尾。 */
    private val CLOSING_QUOTES = "」』】》〉>”）’')"

    /**
     * 韩语连接语尾与「后面必然还有谓语」的助词。刻意不收 가/이/는/은/를/을 ——
     * 口语里常整体省略谓语收尾（「조용히 가」），标了反而错。
     */
    private val KO_INCOMPLETE_ENDINGS = listOf(
        "지만", "니까", "는데", "은데", "면서", "이라", "라도", "처럼", "까지", "조차",
        "도", "고", "며", "서", "면", "데", "러", "와", "과", "로", "나", "야"
    )

    /** 日语接续助词/格助词，以及「不能单独收尾」的连用形。 */
    private val JA_INCOMPLETE_ENDINGS = listOf(
        "から", "ので", "けど", "けれど", "のに", "たり", "ながら", "つつ",
        "で", "て", "に", "は", "も", "が", "を", "と", "や", "し", "ば"
    )

    /** 英语：行尾落在介词/连词/冠词/关系词上时话没说完。 */
    private val EN_INCOMPLETE_WORDS = setOf(
        "and", "or", "but", "so", "because", "if", "when", "while", "as", "that",
        "which", "who", "whom", "whose", "the", "a", "an", "of", "to", "in", "on",
        "at", "for", "with", "by", "from", "into", "onto", "over", "under", "after",
        "before", "until", "than", "about"
    )

    private fun stripClosingQuotes(text: String): String {
        var core = text
        while (core.isNotEmpty() && core.last() in CLOSING_QUOTES) core = core.dropLast(1)
        return core
    }

    private fun endsWithAny(text: String, endings: List<String>): Boolean {
        // 先匹配两字语尾再匹配单字，避免「지만」被「도」抢走。
        return endings.sortedByDescending { it.length }.any { text.endsWith(it) }
    }

    private fun lastWord(text: String): String {
        return text.split(' ').lastOrNull()?.trim(',', ';', ':', '.', '!', '?')?.lowercase().orEmpty()
    }
}
