package com.manga.translator.overlay.erase.model

import android.graphics.Bitmap
import kotlin.math.roundToInt

/**
 * 「墨迹级」mask：只把**笔画**（连同描边膨胀几像素）挖掉，行距里的背景全部保留。
 *
 * 为什么还要第三个方案（2026-11-20 实测驱动）：
 * - 整块行框：洞占 ROI 的 70–85%，模型没有上下文，补出来是灰块 / 竖条；
 * - 整块矩形（用户提议）：更糟，补出一大片灰黑色块，且因为要外扩 ROI 拖到 12 秒；
 * - 墨迹级：洞只剩笔画粗细，模型要做的事从「凭空画一片网点」变成「在细缝里接上纹理」，
 *   这是 GAN 类修补最擅长的量级。
 *
 * 定位仍然只来自 OCR 行框：[lineRects] 限定了搜索范围，**不在框内做全图判断** ——
 * 全图墨迹判据在渐变/多彩背景上会把 55%–72% 的像素判成墨迹（2026-11-20 踩过）。
 */
class AotInkMaskBuilder {

    /**
     * @param dilatePx 墨迹膨胀半径：描边字/外发光字的高光边比笔画本体宽 3–6px，
     *   不膨胀就会留一圈彩色轮廓。
     * @param minInkRatio 单个行框内墨迹占比低于此值时认为判据失效（字太浅/背景太花），
     *   该框退化成整块矩形，交给模型整块补 —— 保守回退，不冒险只擦一半。
     */
    fun build(
        roi: Bitmap,
        lineRects: List<AotRect>,
        dilatePx: Int = 5,
        minInkRatio: Float = 0.03f,
        maxCoverage: Float = 0.85f
    ): AotMaskBuilder.Result {
        val width = roi.width
        val height = roi.height
        if (width <= 0 || height <= 0) {
            return AotMaskBuilder.Result(ByteArray(0), 0f, "empty_roi")
        }
        if (lineRects.isEmpty()) {
            return AotMaskBuilder.Result(ByteArray(0), 0f, "no_lines")
        }
        val pixels = IntArray(width * height)
        roi.getPixels(pixels, 0, width, 0, 0, width, height)

        val mask = ByteArray(width * height)
        var covered = 0
        for (box in lineRects) {
            if (box.isEmpty) continue
            val left = box.left.coerceIn(0, width - 1)
            val right = box.right.coerceIn(left + 1, width)
            val top = box.top.coerceIn(0, height - 1)
            val bottom = box.bottom.coerceIn(top + 1, height)

            val background = medianColor(pixels, width, left, top, right, bottom)
            val ink = markInk(pixels, width, left, top, right, bottom, background)
            val boxArea = (right - left) * (bottom - top)
            val inkCount = ink.count { it }
            if (inkCount == 0 || inkCount.toFloat() / boxArea.toFloat() < minInkRatio) {
                // 判据失效：整块挖掉，宁可多擦也不留半截字。
                for (y in top until bottom) {
                    val rowStart = y * width
                    for (x in left until right) {
                        if (mask[rowStart + x].toInt() == 0) {
                            mask[rowStart + x] = 0xFF.toByte()
                            covered++
                        }
                    }
                }
                continue
            }
            for (y in top until bottom) {
                val rowStart = y * width
                val inkRow = (y - top) * (right - left)
                for (x in left until right) {
                    if (!ink[inkRow + (x - left)]) continue
                    if (mask[rowStart + x].toInt() == 0) {
                        mask[rowStart + x] = 0xFF.toByte()
                        covered++
                    }
                }
            }
        }
        if (covered == 0) {
            return AotMaskBuilder.Result(mask, 0f, "empty_mask")
        }
        val dilated = if (dilatePx > 0) dilate(mask, width, height, dilatePx) else mask
        var dilatedCount = 0
        for (value in dilated) if (value.toInt() != 0) dilatedCount++
        val coverage = dilatedCount.toFloat() / (width * height).toFloat()
        if (coverage > maxCoverage) {
            return AotMaskBuilder.Result(dilated, coverage, "coverage:${"%.2f".format(coverage)}")
        }
        return AotMaskBuilder.Result(dilated, coverage, null)
    }

    /** 框内「与背景差异大」的像素。距离阈值与清理图墨迹判据一致（RGB 欧氏距离 45）。 */
    private fun markInk(
        pixels: IntArray,
        width: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        background: Int
    ): BooleanArray {
        val br = (background shr 16) and 0xFF
        val bg = (background shr 8) and 0xFF
        val bb = background and 0xFF
        val boxWidth = right - left
        val out = BooleanArray(boxWidth * (bottom - top))
        for (y in top until bottom) {
            val rowStart = y * width
            val inkRow = (y - top) * boxWidth
            for (x in left until right) {
                val pixel = pixels[rowStart + x]
                val dr = ((pixel shr 16) and 0xFF) - br
                val dg = ((pixel shr 8) and 0xFF) - bg
                val db = (pixel and 0xFF) - bb
                out[inkRow + (x - left)] = dr * dr + dg * dg + db * db > INK_DISTANCE_SQUARED
            }
        }
        return out
    }

    /** 框内像素的中位色；采样步长随面积自适应，避免上万次排序。 */
    private fun medianColor(
        pixels: IntArray,
        width: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): Int {
        val stepX = ((right - left) / 32).coerceAtLeast(1)
        val stepY = ((bottom - top) / 32).coerceAtLeast(1)
        val rs = ArrayList<Int>()
        val gs = ArrayList<Int>()
        val bs = ArrayList<Int>()
        var y = top
        while (y < bottom) {
            val rowStart = y * width
            var x = left
            while (x < right) {
                val pixel = pixels[rowStart + x]
                rs += (pixel shr 16) and 0xFF
                gs += (pixel shr 8) and 0xFF
                bs += pixel and 0xFF
                x += stepX
            }
            y += stepY
        }
        if (rs.isEmpty()) return 0xFFFFFFFF.toInt()
        rs.sort()
        gs.sort()
        bs.sort()
        val mid = rs.size / 2
        return (0xFF shl 24) or (rs[mid] shl 16) or (gs[mid] shl 8) or bs[mid]
    }

    /** 方形膨胀：先横后纵各扫一遍（等价于方形核，比二维核快一个量级）。 */
    private fun dilate(mask: ByteArray, width: Int, height: Int, radius: Int): ByteArray {
        val horizontal = ByteArray(mask.size)
        for (y in 0 until height) {
            val rowStart = y * width
            for (x in 0 until width) {
                if (mask[rowStart + x].toInt() == 0) continue
                val from = (x - radius).coerceAtLeast(0)
                val to = (x + radius).coerceAtMost(width - 1)
                for (i in from..to) horizontal[rowStart + i] = 0xFF.toByte()
            }
        }
        val out = ByteArray(mask.size)
        for (y in 0 until height) {
            val rowStart = y * width
            for (x in 0 until width) {
                if (horizontal[rowStart + x].toInt() == 0) continue
                val from = (y - radius).coerceAtLeast(0)
                val to = (y + radius).coerceAtMost(height - 1)
                for (i in from..to) out[i * width + x] = 0xFF.toByte()
            }
        }
        return out
    }

    private companion object {
        /** RGB 欧氏距离 45（与 `INK_RGB_DISTANCE` 同口径）。 */
        const val INK_DISTANCE = 45
        val INK_DISTANCE_SQUARED: Int = INK_DISTANCE * INK_DISTANCE
    }
}
