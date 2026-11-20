package com.manga.translator.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 条带内边界「找空白行」（2026-11-04）。
 *
 * ## 为什么
 *
 * 内嵌浏览器把相邻图的条带拼到当前图上再做 OCR：条带的**内边界**是人为切线，
 * 固定高度时可能正好切在气泡中间，拼接图里就会出现半截字。
 * SmartStitch 处理原图时的做法是「在目标高度附近找一行像素几乎一致的位置再切」——
 * 这里只借这个思路挪**条带内边界**这一刀；两张图之间真实的接缝仍交给接缝逻辑。
 *
 * ## 判据
 *
 * 一行里相邻像素的每个通道（R/G/B）差都不超过 [DEFAULT_TOLERANCE] 即视为「空白行」。
 * 文字/气泡描边那一行必然有强跳变，不会入选。横向按 [MAX_SAMPLES] 抽样，控制开销。
 *
 * 纯 Kotlin，可 JVM 单测（像素缓冲由调用方从 Bitmap 取）。
 */
object StripEdgeSnapper {

    /** 相邻像素通道差上限（0-255）。抗锯齿/渐变不至于误判成「有内容」。 */
    const val DEFAULT_TOLERANCE = 24

    /** 最多向目标位置两侧找多少像素。 */
    const val MAX_SHIFT_PX = 96

    /** 条带最小高度（保证仍有上下文，不会缩成一条线）。 */
    const val MIN_STRIP_PX = 32

    /** 每行最多抽样多少个像素。 */
    private const val MAX_SAMPLES = 256

    /**
     * 在 [targetRow] 附近找最近的一条空白行；找不到返回夹紧后的 [targetRow]。
     *
     * @param pixels 从 [firstRow] 开始的连续行像素（ARGB，row-major，长度 = width × rowCount）
     * @param firstRow [pixels] 第一行在原图中的行号
     * @param targetRow 期望的边界行（原图行号）
     * @param maxShift 最多偏离多少行
     */
    fun snap(
        pixels: IntArray,
        width: Int,
        rowCount: Int,
        firstRow: Int,
        targetRow: Int,
        maxShift: Int,
        tolerance: Int = DEFAULT_TOLERANCE
    ): Int {
        if (width <= 0 || rowCount <= 0) return targetRow
        val lastRow = firstRow + rowCount - 1
        val clampedTarget = targetRow.coerceIn(firstRow, lastRow)
        val minRow = max(firstRow, clampedTarget - maxShift)
        val maxRow = min(lastRow, clampedTarget + maxShift)
        // 从目标行向外搜：0, +1, -1, +2, -2 ……（就近优先，不偏向任何一侧）。
        for (shift in 0..(maxRow - minRow)) {
            val forward = clampedTarget + shift
            if (forward <= maxRow && isSafeRow(pixels, width, rowCount, firstRow, forward, tolerance)) {
                return forward
            }
            if (shift == 0) continue
            val backward = clampedTarget - shift
            if (backward >= minRow && isSafeRow(pixels, width, rowCount, firstRow, backward, tolerance)) {
                return backward
            }
        }
        return clampedTarget
    }

    /** 一行是否「空白」：相邻抽样像素的通道差都不超过容差。 */
    fun isSafeRow(
        pixels: IntArray,
        width: Int,
        rowCount: Int,
        firstRow: Int,
        row: Int,
        tolerance: Int = DEFAULT_TOLERANCE
    ): Boolean {
        val offset = (row - firstRow) * width
        if (width <= 0 || offset < 0 || offset + width > pixels.size) return false
        val step = max(1, width / MAX_SAMPLES)
        var previous = pixels[offset]
        var x = step
        while (x < width) {
            val current = pixels[offset + x]
            if (channelDistance(previous, current) > tolerance) return false
            previous = current
            x += step
        }
        return true
    }

    private fun channelDistance(a: Int, b: Int): Int {
        val dr = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF))
        val dg = abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))
        val db = abs((a and 0xFF) - (b and 0xFF))
        return max(dr, max(dg, db))
    }
}
