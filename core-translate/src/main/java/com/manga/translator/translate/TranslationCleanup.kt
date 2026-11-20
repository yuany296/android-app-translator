package com.manga.translator.translate

/**
 * 译文清理（2026-11-12，参考 manga-image-translator `chatgpt_2stage` 的
 * `_process_refine_output` / 拒答检测，保守移植到手机端）。
 *
 * 1. **未配对括号/引号清理**：LLM 译文偶尔会带半截引号（`「你好` / `(笑)` 只剩一边），
 *    渲染到气泡里很扎眼。只在「左右计数不等」时才把该符号全部删掉 ——
 *    计数相等说明是正常成对用法（对话引号），不动。
 * 2. **拒答检测**：安全审查类模型有时不翻译、而是回一句「我无法翻译这段内容」。
 *    旧链路会把这句话当译文贴上屏幕。命中拒答模式的句子按「翻译未生效」处理，
 *    走既有的单句重试 / 原文回退 / 失败提示路径。
 *
 * 纯函数、无 Android 依赖，便于 JVM 单测。
 */
internal object TranslationCleanup {

    /** 左右配对的括号/引号（CJK + ASCII）。ASCII 双引号自配对，单独处理。 */
    private val PAIRED_SYMBOLS = listOf(
        '(' to ')',
        '（' to '）',
        '[' to ']',
        '【' to '】',
        '「' to '」',
        '『' to '』',
        '《' to '》',
        '〈' to '〉',
        '〔' to '〕',
        '“' to '”'
    )

    /**
     * 删除未配对的括号/引号。计数相等（含 0）的符号不动。
     * 全角/半角空白不参与；只有符号本身被移除。
     */
    fun stripUnpairedSymbols(text: String): String {
        var result = text
        for ((left, right) in PAIRED_SYMBOLS) {
            val leftCount = result.count { it == left }
            val rightCount = result.count { it == right }
            if (leftCount != rightCount) {
                result = result.replace(left.toString(), "").replace(right.toString(), "")
            }
        }
        // ASCII 双引号自配对：奇数个才视为异常。
        val quoteCount = result.count { it == '"' }
        if (quoteCount % 2 == 1) {
            result = result.replace("\"", "")
        }
        return result.trim()
    }

    /** 拒答短句上限：正常译文可以很长，拒答话术基本一句话。 */
    private const val REFUSAL_MAX_CHARS = 120

    /** 中英拒答模式（刻意保守：宁可漏判成普通译文，不能把正常译文当拒答）。 */
    private val REFUSAL_PATTERNS = listOf(
        // 英文：I can't / I won't / I'm sorry ... translate —— 必须带 translat/assist/decline
        // 元词，否则「I can't believe it」这类台词会被误杀。
        Regex("(?i)i (can'?t|cannot|won'?t|am unable to|'m unable to)[^.!?]*translat"),
        Regex("(?i)(i must decline[^.!?]*)"),
        Regex("(?i)(sorry[,][^.!?]*(can'?t|unable)[^.!?]*assist)"),
        // 中文：同样必须带「翻译/处理/提供/协助」等元词。
        // 2026-11-12 晚间收紧：旧版 `(抱歉|对不起)…(无法|不能)` 会把「抱歉，我无法接受」
        // 这类正常台词误判成拒答 → 回原文 → 用户看到「有的没翻译」。
        Regex("我(无法|不能|没法)[^。！？]{0,20}(翻译|处理|提供|完成|协助)"),
        Regex("(抱歉|对不起)[，,][^。！？]{0,20}(无法|不能)[^。！？]{0,10}(翻译|处理|提供|协助|帮忙)"),
        Regex("作为(一个人工)?智能[^。！？]{0,30}(无法|不能)[^。！？]{0,10}(翻译|处理|提供|回答|协助)"),
        // 日文（目标是日语时模型可能用日语拒答）
        Regex("翻訳(する|でき)[^。！？]{0,10}(できません|辞退)")
    )

    /** 判断这句「译文」是不是拒答话术而不是翻译。 */
    fun looksLikeRefusal(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > REFUSAL_MAX_CHARS) return false
        return REFUSAL_PATTERNS.any { it.containsMatchIn(trimmed) }
    }
}
