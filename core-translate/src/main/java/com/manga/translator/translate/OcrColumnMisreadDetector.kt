package com.manga.translator.translate

import kotlin.math.max
import kotlin.math.min

/**
 * 「横排韩文/日文被 OCR 读成竖排列」的判别（2026-11-11）。
 *
 * ## 现场
 *
 * 对齐夹具（`.verify/web/align.png`）的左对齐组：三行左对齐韩文，字符纵向对齐。
 * ML Kit 的布局分析把它当成竖排，返回了 3 个**竖排列块**：
 *
 * ```
 * 첫두셋   (74x280)   ← 三行各自第 1 个字
 * 번번     (…)
 * 째째\n줄줄 (…)
 * ```
 *
 * 同一张图的右对齐组/居中组（字符不纵向对齐）都是正常横排块。
 *
 * ## 判据
 *
 * 1. 至少 2 个「竖排列嫌疑块」：高 ≥ 宽 × [MIN_PORTRAIT_RATIO]、文本很短
 *    （≤ [MAX_COLUMN_CHARS] 个字）、没有空格；
 * 2. 这些竖排列的纵向范围**有重叠**（并排、同一带；上下堆叠的行不算）；
 * 3. 同页至少有一个**明显横排**的块（真竖排页面不会触发）。
 *
 * 命中后由 `EngineSelectingTextDetector` 用 Paddle 重读一次，只有目标脚本字符更多
 * 才替换（[OcrQualityGate.visionBeatsLocal] 同口径）。
 *
 * 纯 Kotlin，可 JVM 单测。
 */
object OcrColumnMisreadDetector {

    /** 竖排列候选：高度 / 宽度至少这么大。 */
    const val MIN_PORTRAIT_RATIO = 1.2f

    /** 竖排列候选的最大字数（一列通常 1~6 个字）。 */
    const val MAX_COLUMN_CHARS = 8

    /** 至少这么多列才算「页面被读成竖排」。 */
    const val MIN_COLUMNS = 2

    /** 明显横排块：宽 / 高至少这么大。 */
    const val MIN_HORIZONTAL_RATIO = 1.5f

    fun looksLikeVerticalMisread(blocks: List<TextBlock>): Boolean {
        val textual = blocks.filter { it.text.isNotBlank() }
        if (textual.size < MIN_COLUMNS + 1) return false
        val columns = textual.filter { isColumnLike(it) }
        if (columns.size < MIN_COLUMNS) return false

        // 真竖排页面：所有文字都是竖列，没有「横排块」来对照 → 不触发。
        val hasHorizontal = textual.any { block ->
            val width = (block.right - block.left).coerceAtLeast(1f)
            val height = (block.bottom - block.top).coerceAtLeast(1f)
            width >= height * MIN_HORIZONTAL_RATIO &&
                block.text.replace("\n", "").trim().length >= 4
        }
        if (!hasHorizontal) return false

        // 两列必须并排且在同一纵向带（上下堆叠的行不算）。
        for (i in columns.indices) {
            for (j in (i + 1) until columns.size) {
                val a = columns[i]
                val b = columns[j]
                val overlap = min(a.bottom, b.bottom) - max(a.top, b.top)
                if (overlap > 0f) return true
            }
        }
        return false
    }

    /** 诊断串（日志用）：块文字 + 几何。 */
    fun describe(blocks: List<TextBlock>): String =
        blocks.take(8).joinToString(separator = " ") { block ->
            val text = block.text.replace('\n', '⏎').take(8)
            val width = (block.right - block.left).toInt()
            val height = (block.bottom - block.top).toInt()
            "[$text@${block.left.toInt()},${block.top.toInt()},${width}x${height}]"
        }

    private fun isColumnLike(block: TextBlock): Boolean {
        val width = (block.right - block.left).coerceAtLeast(1f)
        val height = (block.bottom - block.top).coerceAtLeast(1f)
        if (height < width * MIN_PORTRAIT_RATIO) return false
        val text = block.text.replace("\n", "").replace(" ", "").trim()
        if (text.length !in 1..MAX_COLUMN_CHARS) return false
        return text.any { it.isTargetCjk() }
    }

    private fun Char.isTargetCjk(): Boolean =
        this in '\uAC00'..'\uD7A3' ||
            this in '\u1100'..'\u11FF' ||
            this in '\u3130'..'\u318F' ||
            this in '\u3040'..'\u30FF' ||
            this in '\u31F0'..'\u31FF' ||
            this in '\u3400'..'\u4DBF' ||
            this in '\u4E00'..'\u9FFF'
}
