package com.manga.translator.overlay

/**
 * 译文行数上限决策（2026-11-20 用户反馈「三个字被拆成两行」）。
 *
 * 现场：
 * - `정화.`（单行）→ 译文 `净化。` 渲成 `净 / 化。`；
 * - `너무 딱딱하게 / 그러지 마.`（两行）→ 译文 `别那么死 / 板嘛。`。
 *
 * 原因不在断行器，而在**字号拟合**：拟合只保证「不溢出框」，允许的**行数**却由框高推算
 * （`框高 / 12dp + 1`，常常 4~5 行）。于是「折成两行、字号更大」方案在框里也"放得下"，
 * 算法就选了它 —— 中文又比韩文/日文宽，短译文特别容易多折一行，行变短、断点跟着乱。
 *
 * 这里把「行数」也变成约束：**先用原文行数当上限**去拟合，只有字号缩到看不清
 * （低于原文字号的 [SOURCE_FONT_FLOOR_RATIO]）才放开到框高允许的行数 ——
 * 中文比韩文长是常态，硬守住原文行数会把字缩成蚂蚁。
 *
 * 纯逻辑、无 Android 依赖，可 JVM 单测。
 */
/**
 * 三条渲染链路（悬浮球 [OverlayController]、DOM 覆盖层 mt-overlay-renderer.js、
 * 画布兜底渲染 BubbleImageRenderer）共用的「行数守卫」判据，因此必须 public
 * （app 模块的画布渲染要调 [keepsStrictLimit]）。
 */
object BubbleLineLimit {

    /**
     * 「为了守住原文行数，字号最多可以缩到**放开行数时**的多少」。
     *
     * 为什么不用「原文字号」作基准：原文字号是估算值（框高 ÷ 行数 × 系数），
     * 估偏了就会误判。直接跟「放开行数能拿到的字号」比，才是用户真正要权衡的东西：
     * 折行只换来一点点字号提升，不值得把句子拆坏。
     *
     * 取值 0.60（2026-11-20 晚，用户：「无论是字号还是行数的话我想的是尽量和原图一样」）：
     * - 首轮 0.85 是「一行优先，但别把字缩成蚂蚁」的裁定；
     * - 第二轮 0.70 修掉了 `净化。` 折行，但仍是「字号优先于行数」的口径；
     * - 0.60 把优先级翻过来：**行数先对齐原文**，只要字号没掉到放开方案的六折就守着。
     *   中文比韩文长的句子因此宁可小一号，也不多折一行。
     * - **0.90（2026-11-20 晚，最终口径）**：上面那条被用户否掉 ——「字号也有问题啊」
     *   「不能直接用原字号吗」。六折的字号是**读得出来的差别**，行数差一行不是。
     *   现在只有为守行数付出的代价 ≤10% 才让路，否则字号优先、允许差一行。
     *   `mt-overlay-renderer.js` 的 `LINE_KEEP_RATIO` 必须同值。
     */
    const val STRICT_SIZE_KEEP_RATIO = 0.90f

    /**
     * **短译文**的守行数下限（2026-11-20，「정화. → 净化。」仍折行后的第三层防线）。
     *
     * 现场：爆炸泡被切片接缝横切，ML Kit 把一行「정화.」报成两个 lineBox →
     * sourceLineCount=2 → 各渲染层都「守 2 行」，短译文被按字符数 DP 拆成「净 / 化。」。
     * 行数上限跟着错误的 sourceLineCount 走时，0.70 的比例闸救不了它。
     *
     * 短译文（去空白 ≤ [SHORT_TEXT_MAX_UNITS] 字）的换行没有排版价值 ——
     * 3 个字拆成两行只剩难看，所以下限曾一度放宽到 0.50：一行能塞下就塞，
     * 除非字号要缩到放开方案的一半以下（那时一行真的是蚂蚁字）。
     * **0.50 → 0.90（2026-11-20 晚）**：短句一样不许为凑行数砍字号，与上面同口径。
     */
    const val STRICT_SIZE_KEEP_RATIO_SHORT = 0.90f

    /** 短译文的判定：去空白后的字符数上限（净化。=3 算短；别那么死板嘛。=7 不算）。 */
    const val SHORT_TEXT_MAX_UNITS = 6

    /** 去空白后的字符数是否算「短译文」。 */
    fun isShortText(text: String): Boolean {
        var count = 0
        for (ch in text) {
            if (!ch.isWhitespace()) count += 1
            if (count > SHORT_TEXT_MAX_UNITS) return false
        }
        return count in 1..SHORT_TEXT_MAX_UNITS
    }

    /**
     * 拟合时允许的行数：原文行数与框高允许行数取小。
     *
     * 竖排（一列一行）不参与：竖排字号由列宽决定，行数由 `VerticalTextView` 自己排。
     */
    fun preferredMaxLines(sourceLines: Int, boxMaxLines: Int, vertical: Boolean): Int {
        if (vertical) return boxMaxLines
        val boxLimit = boxMaxLines.coerceAtLeast(1)
        return sourceLines.coerceIn(1, boxLimit)
    }

    /**
     * 守住原文行数的方案能不能留：没被截断，且字号没有比「放开行数」小太多。
     *
     * @param truncated 守行数时是否被截断（连最小字号都塞不下）
     * @param strictSizeSp 守行数拿到的字号
     * @param looseSizeSp 放开行数拿到的字号
     * @param shortText 短译文（[isShortText]）：换行没有排版价值，下限放宽到 0.55
     */
    fun keepsStrictLimit(
        truncated: Boolean,
        strictSizeSp: Float,
        looseSizeSp: Float,
        shortText: Boolean = false
    ): Boolean {
        if (truncated) return false
        if (looseSizeSp <= 0f) return true
        val ratio = if (shortText) STRICT_SIZE_KEEP_RATIO_SHORT else STRICT_SIZE_KEEP_RATIO
        return strictSizeSp >= looseSizeSp * ratio
    }
}
