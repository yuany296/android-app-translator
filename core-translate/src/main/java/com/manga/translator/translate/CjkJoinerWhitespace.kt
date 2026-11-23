package com.manga.translator.translate

/**
 * CJK 邻接空白清理（2026-11-22，用户截图「定不久后 海上」「什 么事。」）。
 *
 * ## 这些空格从哪来
 *
 * 译文里的空白从来不是排版指令，而是链路残留：
 * - OCR 侧多行原文用**空格**拼接（「空格比换行更不容易被模型当成两句」的口径，
 *   SeamBubbleMerger / BubbleFirstRegionPlanner / MlKitSameRowLineMerger 都这么做）；
 * - 翻译归一化把模型返回的 `\n` / 连续空白折成**单空格**（PageTranslationResolver）；
 * - 模型自己会把原文的行界带进译文（照着「短-长-中」的行形分着写）；
 * - 旧版「按行翻译」的句子缓存里，行界与空格原样封存
 *   （`collapseStaleCachedBreaks` 负责折叠硬换行）。
 *
 * 空格落在 CJK 邻接处时毫无意义（中文/日文不用词间空格），渲染层却会原样画出来：
 * `BalancedLineBreaker` 的 `sepAfter`、DOM 文本内容、StaticLayout 全都保留句中空格。
 * 更糟的是空格会把分词切碎（「什 么事。」被当成两个词），断行器随后照着这些
 * 假词界断行 —— 用户看到的「排版乱」多半有它一份。
 *
 * ## 口径
 *
 * - 一段空白**两侧都是** CJK 邻接字符（汉字/假名/CJK 标点/全角标点）→ 整段删除；
 * - **谚文（韩文）刻意不算邻接字符**：韩文词间空格有语法意义（어절 띄어쓰기），
 *   `안녕 하세요` 不能变成 `안녕하세요`；
 * - 拉丁与 CJK 之间（`iOS 版` / `版 iOS`）保留：那是中英混排的正常间隔；
 * - `\n` 不动：硬换行的折叠口径归 `collapseStaleCachedBreaks`（app 模块），
 *   这里只处理行内空白。
 *
 * 纯函数、无 Android 依赖，JVM 可单测。`app/src/main/assets/mt-overlay-renderer.js`
 * 的 `stripCjkJoinerSpaces` 与本函数**同权重**（字符类、两侧判定、整段删除），
 * 改这里必须同步改那边。
 */
object CjkJoinerWhitespace {

    /** 需要清理的行内空白（不含 `\n`；NBSP/窄 NBSP/全角空格也算）。 */
    private fun Char.isStrippableSpace(): Boolean {
        return this == ' ' || this == '\t' || this == '\r' ||
            this == '\u00A0' || this == '\u202F' || this == '\u3000'
    }

    /** CJK 邻接字符（刻意不含谚文 U+AC00–D7AF：韩文词间空格有意义）。 */
    private fun Char.isCjkNeighbor(): Boolean {
        val c = this
        return c in '\u2010'..'\u2027' ||   // – — ‘ ’ “ ” ‥ … 等 CJK 常用通用标点
            c in '\u3000'..'\u303f' ||      // CJK 标点（。、「」〔〕々）
            c in '\u3040'..'\u30ff' ||      // 假名（ひらがな/カタカナ，含 ・ー）
            c in '\u3190'..'\u31ff' ||      // 注音/Kanbun/假名补充（宽松无害）
            c in '\u3400'..'\u4dbf' ||      // 汉字扩展 A
            c in '\u4e00'..'\u9fff' ||      // 汉字
            c in '\uf900'..'\ufaff' ||      // 兼容汉字
            c in '\uff01'..'\uff60'         // 全角标点/形式（！＂＃…ｚ）
    }

    /**
     * 删除两侧都是 CJK 邻接字符的行内空白（整段连续空白一起删）。
     * 其余空白原样保留。
     */
    fun strip(text: String): String {
        if (text.isEmpty()) return text
        val out = StringBuilder(text.length)
        var i = 0
        val n = text.length
        while (i < n) {
            if (text[i].isStrippableSpace()) {
                var j = i
                while (j < n && text[j].isStrippableSpace()) j += 1
                val prevCjk = out.isNotEmpty() && out[out.length - 1].isCjkNeighbor()
                val nextCjk = j < n && text[j].isCjkNeighbor()
                if (!(prevCjk && nextCjk)) out.append(text, i, j)
                i = j
            } else {
                out.append(text[i])
                i += 1
            }
        }
        return out.toString()
    }
}
