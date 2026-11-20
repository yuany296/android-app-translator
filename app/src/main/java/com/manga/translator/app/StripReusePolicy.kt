package com.manga.translator.app

/**
 * 跨图复用底部条带（`prevBottomStrip` → 下一张图的 topStrip）的几何判定（2026-11-12）。
 *
 * ## 背景（用户报「截页的移位」）
 *
 * 条带是按**上一张图的宽度**缩放裁出的（`cropBottomStrip(prev, prevWidth)`）；
 * 拼接坐标系（`buildStitched`）把条带按原尺寸画在画布顶部、`topH = 条带高度`，
 * 之后盖板/贴片/接缝带全部用 `-topH` 从拼接系换算回本图系。
 *
 * 下一张图与本图**宽度不同**（广告页、异宽章节、混排页）时直接复用旧条带：
 * 条带高度是「按上一张宽的比例」算出来的，不再对应本图比例 —— `topH` 一错，
 * 所有换算跟着整体平移，看起来就是「截页移位」。
 *
 * 纯 Kotlin，可 JVM 单测。
 */
object StripReusePolicy {

    /** 旧条带是否需要按本图宽度重缩放后才能拼进本图的拼接图。 */
    fun needsRescale(stripWidth: Int, targetWidth: Int): Boolean {
        if (stripWidth <= 0 || targetWidth <= 0) return false
        return stripWidth != targetWidth
    }

    /** 等比重缩放后的目标高度（与 cropStrip 的缩放取整口径一致：整除截断，至少 1）。 */
    fun scaledHeight(stripWidth: Int, stripHeight: Int, targetWidth: Int): Int {
        if (stripWidth <= 0 || targetWidth <= 0 || stripHeight <= 0) return stripHeight
        return (stripHeight.toLong() * targetWidth / stripWidth).toInt().coerceAtLeast(1)
    }
}
