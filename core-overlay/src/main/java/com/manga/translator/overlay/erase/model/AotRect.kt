package com.manga.translator.overlay.erase.model

/**
 * 像素矩形（左闭右开），纯 Kotlin 值类型。
 *
 * 为什么不用 `android.graphics.Rect`：这两个 model 类（[AotRoiPlanner] / [AotMaskBuilder]）
 * 是纯逻辑，要求能在 JVM 单测里直接跑。`android.jar` 里的 `Rect` 是桩实现，
 * 构造函数就抛 `RuntimeException("Stub!")`，`returnDefaultValues` 也救不回来（字段会全是 0）。
 * 项目里 `BubbleFirstRegionPlanner` 避开 `android.util.Log` 也是同一个理由。
 *
 * 与 `Rect` 的转换放在调用方（`TieredEraseProcessor`）做，保持本文件零 android 依赖。
 */
data class AotRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    /** 夹到 [0,width] × [0,height] 之内；越界部分直接丢掉。 */
    fun clampTo(width: Int, height: Int): AotRect = AotRect(
        left.coerceIn(0, width),
        top.coerceIn(0, height),
        right.coerceIn(0, width),
        bottom.coerceIn(0, height)
    )

    fun offset(dx: Int, dy: Int): AotRect = AotRect(left + dx, top + dy, right + dx, bottom + dy)

    companion object {
        val EMPTY = AotRect(0, 0, 0, 0)

        /** 按百分比行框换算像素矩形（`[left, top, right, bottom]`，坐标系 0-100）。 */
        fun fromPercentRow(row: FloatArray, width: Int, height: Int): AotRect {
            val l = ((row[0] / 100f) * width).toInt().coerceIn(0, (width - 1).coerceAtLeast(0))
            val t = ((row[1] / 100f) * height).toInt().coerceIn(0, (height - 1).coerceAtLeast(0))
            val r = ((row[2] / 100f) * width).toInt().coerceIn(l + 1, width)
            val b = ((row[3] / 100f) * height).toInt().coerceIn(t + 1, height)
            return AotRect(l, t, r, b)
        }

        /** 多个矩形的并集；全是空矩形时返回 null（调用方要知道「没算出东西」）。 */
        fun unionOf(rects: List<AotRect>): AotRect? {
            var left = Int.MAX_VALUE
            var top = Int.MAX_VALUE
            var right = Int.MIN_VALUE
            var bottom = Int.MIN_VALUE
            var count = 0
            for (rect in rects) {
                if (rect.isEmpty) continue
                if (rect.left < left) left = rect.left
                if (rect.top < top) top = rect.top
                if (rect.right > right) right = rect.right
                if (rect.bottom > bottom) bottom = rect.bottom
                count++
            }
            if (count == 0 || right <= left || bottom <= top) return null
            return AotRect(left, top, right, bottom)
        }
    }
}
