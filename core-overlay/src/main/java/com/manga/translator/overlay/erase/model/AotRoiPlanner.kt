package com.manga.translator.overlay.erase.model

import kotlin.math.max
import kotlin.math.min

/**
 * 决定「送进模型的那一块」是哪里（纯函数，可 JVM 单测）。
 *
 * 两条硬约束：
 * 1. **ROI 必须来自检测结果**（OCR 行框 / 气泡内容框），不能用颜色判据猜。
 *    实测在渐变、多彩背景上，颜色判据会把 55%–72% 的像素判成墨迹、包围盒等于整图。
 * 2. **保持 1:1 零缩放**。缩放会把漫画网点糊成灰块；模型输入本身是动态 H/W，没必要缩放。
 */
object AotRoiPlanner {

    data class Plan(
        /** 送进模型的裁切区域（原图像素坐标，已夹到边界内）。 */
        val roi: AotRect,
        /** 文字行框，已换算成 [roi] 的本地坐标。 */
        val localLineRects: List<AotRect>,
        /** 非 null 表示这枚气泡不走模型（原因写日志）。 */
        val skipReason: String? = null
    )

    /**
     * @param contentRect 气泡内容框（原图像素）
     * @param lineBoxes 逐行文字框（原图像素）；为空时退回内容框
     * @param extraPadPx 在 [AotInpaintConfig.roiPadPx] 之外额外外扩的像素。
     *   只有一个用途：mask 覆盖过高（> [AotMaskBuilder] 的上限）时**扩大一圈重试** ——
     *   上下文（洞以外的原始像素）不够时模型只能填平均色，宁可多喂一圈背景。
     */
    fun plan(
        sourceWidth: Int,
        sourceHeight: Int,
        contentRect: AotRect,
        lineBoxes: List<AotRect>,
        config: AotInpaintConfig = AotInpaintConfig(),
        extraPadPx: Int = 0
    ): Plan {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return Plan(AotRect.EMPTY, emptyList(), "no_source")
        }
        val base = if (lineBoxes.isNotEmpty()) {
            AotRect.unionOf(lineBoxes) ?: contentRect
        } else {
            contentRect
        }
        if (base.isEmpty) {
            return Plan(AotRect.EMPTY, emptyList(), "empty_base")
        }

        // 外扩：模型需要上下文才能补出纹理，贴边裁切会让它只能填平均色。
        val pad = config.roiPadPx + extraPadPx.coerceAtLeast(0)
        var left = (base.left - pad).coerceAtLeast(0)
        var top = (base.top - pad).coerceAtLeast(0)
        var right = (base.right + pad).coerceAtMost(sourceWidth)
        var bottom = (base.bottom + pad).coerceAtMost(sourceHeight)

        // 小于最小边时向两侧匀扩（AOT 对 64 边长的输入会直接失败，128 起才稳定）。
        // 撞到图像边界时把剩余额度转给另一侧 —— 页脚的小气泡正好贴在底边，
        // 只往「上」扩一半会永远达不到最小边，模型直接失败。
        val minSide = config.minSidePx.coerceAtLeast(1)
        expandToMinSide(left, right, minSide, sourceWidth).let { (l, r) ->
            left = l
            right = r
        }
        expandToMinSide(top, bottom, minSide, sourceHeight).let { (t, b) ->
            top = t
            bottom = b
        }

        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) {
            return Plan(AotRect.EMPTY, emptyList(), "empty_roi")
        }

        // 闸门：超限一律跳过（v1 不做切块，切块会引入块间纹理相位不连续）。
        val maxSide = max(width, height)
        if (maxSide > config.maxSidePx) {
            return Plan(AotRect(left, top, right, bottom), emptyList(), "too_side:$maxSide")
        }
        val area = width * height
        if (area > config.maxAreaPx) {
            return Plan(AotRect(left, top, right, bottom), emptyList(), "too_area:$area")
        }
        val aspect = max(width, height).toFloat() / min(width, height).toFloat()
        if (aspect > config.maxAspect) {
            return Plan(
                AotRect(left, top, right, bottom), emptyList(),
                "aspect:${"%.1f".format(aspect)}"
            )
        }

        val roi = AotRect(left, top, right, bottom)
        val local = lineBoxes.mapNotNull { box ->
            val clipped = AotRect(
                (box.left - roi.left).coerceIn(0, roi.width),
                (box.top - roi.top).coerceIn(0, roi.height),
                (box.right - roi.left).coerceIn(0, roi.width),
                (box.bottom - roi.top).coerceIn(0, roi.height)
            )
            if (clipped.isEmpty) null else clipped
        }
        return Plan(roi, local, null)
    }

    /** 把 `[start, end)` 扩到至少 [minSide]，两侧匀摊、撞边界就把额度转给另一侧。 */
    private fun expandToMinSide(start: Int, end: Int, minSide: Int, limit: Int): Pair<Int, Int> {
        if (end - start >= minSide) return start to end
        var s = start
        var e = end
        var need = minSide - (e - s)
        val toLeft = (need / 2).coerceAtMost(s)
        s -= toLeft
        need -= toLeft
        val toRight = need.coerceAtMost(limit - e)
        e += toRight
        need -= toRight
        if (need > 0) {
            // 右侧也到边了（图比最小边还小），把剩下的都补给左侧。
            s -= need.coerceAtMost(s)
        }
        return s to e
    }
}
