package com.manga.translator.overlay.erase.model

import kotlin.math.roundToInt

/**
 * mask 的填充方式（2026-11-20）。
 *
 * 两者差别只有一个：**行与行之间的原图像素，留不留**。
 */
enum class AotMaskFill {
    /**
     * 逐行矩形（旧，2026-11-20 之前）。
     *
     * 行距里还压着原文的描边与发光尾巴 —— 这些像素留在 mask 外，模型会把它们当成
     * 「要延续的纹理」，于是按行生成一条条横带：真实截图上表现为**一排竖条纹伪影**。
     */
    LINE_BLOCKS,

    /**
     * 行框并集的整块矩形（2026-11-20 用户提议）。
     *
     * 洞内不再有任何原文像素，理论上只剩一个方向要延续。
     * **实测反而更糟**（两张真实韩漫截图）：覆盖率顶到 85% 上限后必须外扩 ROI 才有上下文，
     * ROI 一变大又触发长耗时（723×693 → 11.6 秒），补出来是一大片灰黑色块。
     *
     * 保留这个枚举是为了可复现对比，不作为默认值。
     */
    UNION_RECT,

    /**
     * 墨迹级（当前默认，见 [AotInkMaskBuilder]）：只挖笔画 + 膨胀几像素，
     * 行距里的背景全部保留。洞小一个数量级，模型只需在细缝里接纹理。
     * 需要 ROI 像素，所以走 [AotInkMaskBuilder] 而不是本类。
     */
    INK_DILATED
}

/**
 * 由「OCR 行框」生成模型需要的 mask（纯函数，可 JVM 单测）。
 *
 * 为什么不用「行框 ∩ 墨迹」：描边字、外发光字的高光边比笔画本体宽得多，
 * 墨迹判据（RGB 距离）会把它们漏掉，表现为「字擦掉了但留一圈彩色轮廓」
 * （2026-11-20 实测两张真实韩漫截图）。
 */
class AotMaskBuilder {

    data class Result(
        val data: ByteArray,
        /** mask 覆盖比例，用于闸门与日志。 */
        val coverage: Float,
        /** 非 null 表示跳过模型（原因写日志）。 */
        val skipReason: String? = null
    )

    /**
     * @param lineRects 文字行框（ROI 本地坐标）
     * @param fill 填充方式，见 [AotMaskFill]
     * @param padRatio 按「行高中位数」外扩的比例；0.16 是实测能盖住描边与发光的取值。
     *   注意这里刻意用**行高**而不是矩形高度算外扩：整块模式下矩形高度是行高之和，
     *   按它取 16% 会外扩出几十像素，把气泡外的画面也擦掉。
     * @param maxCoverage 覆盖率上限；超过说明洞太大、模型没有上下文
     */
    fun build(
        width: Int,
        height: Int,
        lineRects: List<AotRect>,
        fill: AotMaskFill = AotMaskFill.LINE_BLOCKS,
        padRatio: Float = 0.16f,
        maxCoverage: Float = 0.85f
    ): Result {
        if (width <= 0 || height <= 0) {
            return Result(ByteArray(0), 0f, "empty_roi")
        }
        if (lineRects.isEmpty()) {
            // 没有逐行框（跨缝合并泡等合成 Bubble）：交回 OpenCV 路径，不冒险让模型猜。
            return Result(ByteArray(0), 0f, "no_lines")
        }
        val holes = when (fill) {
            // 空行框不能进 expand：外扩会把宽度 0 的框撑成一个真矩形，凭空多出一个洞。
            AotMaskFill.LINE_BLOCKS -> lineRects.filterNot { it.isEmpty }
                .map { expand(it, padY(it, padRatio), width, height) }

            AotMaskFill.UNION_RECT -> {
                val union = AotRect.unionOf(lineRects)
                    ?: return Result(ByteArray(0), 0f, "no_lines")
                // 外扩量按「行高中位数」算，与逐行模式同量级（默认约 8px），
                // 这样整块矩形只是把行间缝隙补上，不会顺带吃掉气泡外的背景。
                val pad = medianPad(lineRects, padRatio)
                listOf(AotRect(union.left - pad, union.top - pad, union.right + pad, union.bottom + pad))
            }

            // 需要 ROI 像素，由 AotInkMaskBuilder 处理。
            AotMaskFill.INK_DILATED -> return Result(ByteArray(0), 0f, "needs_bitmap")
        }

        val mask = ByteArray(width * height)
        var covered = 0
        for (box in holes) {
            if (box.isEmpty) continue
            val left = box.left.coerceIn(0, width - 1)
            val right = box.right.coerceIn(left + 1, width)
            val top = box.top.coerceIn(0, height - 1)
            val bottom = box.bottom.coerceIn(top + 1, height)
            for (y in top until bottom) {
                val rowStart = y * width
                for (x in left until right) {
                    if (mask[rowStart + x].toInt() == 0) {
                        mask[rowStart + x] = 0xFF.toByte()
                        covered++
                    }
                }
            }
        }
        val coverage = covered.toFloat() / (width * height).toFloat()
        if (covered == 0) {
            return Result(mask, 0f, "empty_mask")
        }
        if (coverage > maxCoverage) {
            // 覆盖太大时模型没有上下文，只能填平均色 —— 交给 OpenCV 的整页清理图。
            return Result(mask, coverage, "coverage:${"%.2f".format(coverage)}")
        }
        return Result(mask, coverage, null)
    }

    /** 单行外扩：纵向按行高、横向再宽 20%（描边与发光横向更明显）。 */
    private fun padY(box: AotRect, padRatio: Float): Int =
        (box.height * padRatio).roundToInt().coerceAtLeast(2)

    private fun expand(box: AotRect, padY: Int, width: Int, height: Int): AotRect {
        val padX = (padY * 1.2f).roundToInt()
        val left = (box.left - padX).coerceIn(0, width - 1)
        val right = (box.right + padX).coerceIn(left + 1, width)
        val top = (box.top - padY).coerceIn(0, height - 1)
        val bottom = (box.bottom + padY).coerceIn(top + 1, height)
        return AotRect(left, top, right, bottom)
    }

    /** 行高中位数 × padRatio，作为整块模式的外扩量。 */
    private fun medianPad(lineRects: List<AotRect>, padRatio: Float): Int {
        val heights = lineRects.filter { !it.isEmpty }.map { it.height }.sorted()
        if (heights.isEmpty()) return 2
        val median = heights[heights.size / 2]
        return (median * padRatio).roundToInt().coerceAtLeast(2)
    }
}
