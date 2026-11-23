package com.manga.translator.translate

import kotlin.math.hypot

/**
 * 检测四边形 → 渲染层数据契约（2026-09-29）。
 *
 * 渲染层（DOM 覆盖层 / canvas 合成）需要「文字四边形 + 倾角」才能让遮罩和译文一起
 * 倾斜；OCR 检测器本来就算出了四边形（透视裁剪用），这里把它翻译成
 * [Bubble.polygon] / [Bubble.rotationDeg] 两个字段。
 *
 * 两条硬规则：
 * 1. **只有单框组合才透传**。多个检测框合并出来的段/行一定是轴对齐的多行块
 *    （见 [PaddleOcrBlockMerger]），拿其中一个框的倾角当整块的倾角会让遮罩歪掉。
 * 2. **四边形存百分比、rotationDeg 存的是同一份四边形的角度**。参考项目明确警告过
 *    「不能拿 rotation_deg 与百分比 polygon 的夹角比对是否一致」——像素坐标和百分比
 *    坐标读出的角度本来就不同。这里两者同源，不存在冲突；渲染层只在四边形缺失时
 *    才使用 rotationDeg。
 *
 * 纯 Kotlin、无 Android 依赖，可 JVM 单测。
 */
object TextQuadGeometry {

    /** 四边形最少/最多顶点数（契约就是 4 点任意四边形）。 */
    const val QUAD_POINT_COUNT = 4

    /**
     * 单框组合的四边形（图片像素 TL/TR/BR/BL）→ 原图百分比。
     * 钳制到 [-100, 200]：跨图气泡的四边形可以略微越界，但不能离谱到把遮罩撑爆。
     */
    fun percentPolygon(
        blocks: List<TextBlock>,
        imageWidth: Int,
        imageHeight: Int
    ): List<QuadPoint>? {
        if (imageWidth <= 0 || imageHeight <= 0) return null
        val quad = blocks.singleOrNull()?.polygon ?: return null
        if (quad.size != QUAD_POINT_COUNT) return null
        val w = imageWidth.toFloat()
        val h = imageHeight.toFloat()
        return quad.map { point ->
            QuadPoint(
                x = (point.x / w * 100f).coerceIn(-100f, 200f),
                y = (point.y / h * 100f).coerceIn(-100f, 200f)
            )
        }
    }

    /** 百分比四边形 → 倾角（度，折到 ±90°）；顶点数不对返回 null。 */
    fun rotationDeg(polygon: List<QuadPoint>?): Float? {
        if (polygon == null || polygon.size != QUAD_POINT_COUNT) return null
        return PaddleQuadGeometry.rotationDeg(
            polygon.map { PaddleQuadGeometry.Point(it.x, it.y) }
        )
    }

    /**
     * 透视梯形的**噪声地板**（2026-11-22，对齐参考项目 3° 死区）。
     *
     * 为什么需要它：透视梯形（`mergeLineQuads` 的产物）画到渲染层就是「整块文字
     * 跟着斜」，而墨迹估计对**水平文字**也能量出 ±2° 的噪声角——用户反馈
     * 「好多图上没有倾斜的地方被误认为有倾斜」。参考项目（BallonsTranslator /
     * manga-image-translator）统一用 3°：|角| < 3° 一律当水平。
     *
     * 判据：上边（[quad] 的 0→1 边）与下边（3→2 边）的**绝对倾角都 ≥ [minEdgeDeg]**
     * 才承认是透视梯形；任何一边接近水平 → 不是（该块按水平处理）。
     */
    fun isPerspectiveQuad(quad: List<QuadPoint>, minEdgeDeg: Float = PERSPECTIVE_NOISE_FLOOR_DEG): Boolean {
        val angles = edgeAnglesDeg(quad) ?: return false
        return kotlin.math.abs(angles.first) >= minEdgeDeg &&
            kotlin.math.abs(angles.second) >= minEdgeDeg
    }

    /** 梯形的上边角（0→1 边）与下边角（3→2 边），度；顶点数不对返回 null。 */
    fun edgeAnglesDeg(quad: List<QuadPoint>): Pair<Float, Float>? {
        if (quad.size != QUAD_POINT_COUNT) return null
        val top = Math.toDegrees(
            kotlin.math.atan2(
                (quad[1].y - quad[0].y).toDouble(),
                (quad[1].x - quad[0].x).toDouble()
            )
        )
        val bottom = Math.toDegrees(
            kotlin.math.atan2(
                (quad[2].y - quad[3].y).toDouble(),
                (quad[2].x - quad[3].x).toDouble()
            )
        )
        return top.toFloat() to bottom.toFloat()
    }

    /** [isPerspectiveQuad] 的噪声地板（度）：参考项目统一取 3°。 */
    const val PERSPECTIVE_NOISE_FLOOR_DEG = 3f

    /** 便捷入口：单框组合 → 四边形与倾角（两者同源，要么都有要么都没有）。 */
    fun quadOf(
        blocks: List<TextBlock>,
        imageWidth: Int,
        imageHeight: Int
    ): Pair<List<QuadPoint>?, Float?> {
        val polygon = percentPolygon(blocks, imageWidth, imageHeight)
        return polygon to rotationDeg(polygon)
    }

    /**
     * 逐行四边形 → 多行文字块的**透视四边形**（2026-11-21）。
     *
     * 为什么需要：ML Kit 的块四边形是平行四边形（同一旋转），画在透视面板上的文字
     * 上下行倾角其实不同 —— 只有取「首行上边 + 末行下边」才带透视信息（渲染层据此
     * 做 matrix3d 变形）。逐行四边形用每行的墨迹最小外接矩形估计（单行是细长块，
     * 估计可靠；多行块整体估计会因接近方形而退化）。
     *
     * ⚠️ 上下边用**同一宽度**（块内最宽那行），只取两行的**角度**表达透视。
     * 直接拿首行的墨迹宽度当上边、末行当下边会出「鱼眼」：居中排版的行长短不一
     * （真机：首行 8 字、末行 14 字），上下边长度差 27% → 齐次变换把上半截横向挤压，
     * 文字看起来是被吸进去的（用户：「感觉是鱼眼透视，不是那种长方体的透视」）。
     * 长方体的透视只改变**行方向**（上边更斜、下边更平），不改变块宽。
     *
     * 每条行四边形先按「离包围盒四角最近」排成 TL/TR/BR/BL（对环序不敏感）。
     *
     * @return 4 个点（TL/TR/BR/BL）的**像素**坐标；行数不足/排序失败/退化时返回 null。
     */
    fun mergeLineQuads(lineQuads: List<List<QuadPoint>>): List<QuadPoint>? {
        if (lineQuads.size < 2) return null
        val ordered = ArrayList<List<QuadPoint>>(lineQuads.size)
        for (quad in lineQuads) {
            ordered += orderCorners(quad) ?: return null
        }
        val first = ordered.minByOrNull { it[0].y } ?: return null
        val last = ordered.maxByOrNull { it[3].y } ?: return null
        if (first === last) return null
        // 块宽 = 最宽那行的墨迹宽度（各行长度不同，取块的实际跨度）。
        var blockWidth = 0f
        ordered.forEach { quad ->
            val width = hypot(quad[1].x - quad[0].x, quad[1].y - quad[0].y)
            if (width > blockWidth) blockWidth = width
        }
        if (blockWidth < 16f) return null
        // 首行上边 / 末行下边的方向（= 该行的文字倾角）。
        val topDx = first[1].x - first[0].x
        val topDy = first[1].y - first[0].y
        val bottomDx = last[2].x - last[3].x
        val bottomDy = last[2].y - last[3].y
        val topLen = hypot(topDx, topDy)
        val bottomLen = hypot(bottomDx, bottomDy)
        if (topLen < 1f || bottomLen < 1f) return null
        val half = blockWidth / 2f
        val topCx = (first[0].x + first[1].x) / 2f
        val topCy = (first[0].y + first[1].y) / 2f
        val bottomCx = (last[2].x + last[3].x) / 2f
        val bottomCy = (last[2].y + last[3].y) / 2f
        val topUx = topDx / topLen
        val topUy = topDy / topLen
        val bottomUx = bottomDx / bottomLen
        val bottomUy = bottomDy / bottomLen
        val merged = listOf(
            QuadPoint(topCx - topUx * half, topCy - topUy * half),
            QuadPoint(topCx + topUx * half, topCy + topUy * half),
            QuadPoint(bottomCx + bottomUx * half, bottomCy + bottomUy * half),
            QuadPoint(bottomCx - bottomUx * half, bottomCy - bottomUy * half)
        )
        // 退化保护：块高太小时不拼（首末行识别错位）。
        val height = hypot(topCx - bottomCx, topCy - bottomCy)
        if (height < 8f) return null
        return merged
    }

    /** 四个点按「离包围盒四角最近」排成 TL / TR / BR / BL；点重复/缺失返回 null。 */
    fun orderCorners(points: List<QuadPoint>): List<QuadPoint>? {
        if (points.size != QUAD_POINT_COUNT) return null
        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        val used = HashSet<Int>(4)
        fun nearest(px: Float, py: Float): Int {
            var best = -1
            var bestDistance = Float.MAX_VALUE
            points.forEachIndexed { index, point ->
                if (index in used) return@forEachIndexed
                val dx = point.x - px
                val dy = point.y - py
                val distance = dx * dx + dy * dy
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = index
                }
            }
            if (best >= 0) used += best
            return best
        }
        val tl = nearest(minX, minY)
        val tr = nearest(maxX, minY)
        val br = nearest(maxX, maxY)
        val bl = nearest(minX, maxY)
        if (tl < 0 || tr < 0 || br < 0 || bl < 0 || used.size != QUAD_POINT_COUNT) return null
        return listOf(points[tl], points[tr], points[br], points[bl])
    }

    /**
     * 拼接图坐标（百分比）→ 原图坐标（百分比）。
     *
     * 覆盖层链路里 OCR 跑在「上图底部条带 + 本图 + 下图顶部条带」拼出来的拼接图上，
     * 而覆盖层挂在**原图**元素上：y 先减去顶部条带的像素高度，再按原图高度折算。
     * 与 [BrowserSceneBuilder.stitchedYPercentToSource] 同一口径，这里只处理四边形。
     */
    fun stitchedPolygonToSource(
        polygon: List<QuadPoint>?,
        stitchedHeightPx: Int,
        topStripHeightPx: Int,
        sourceHeightPx: Int
    ): List<QuadPoint>? {
        if (polygon == null) return null
        if (stitchedHeightPx <= 0 || sourceHeightPx <= 0) return null
        return polygon.map { point ->
            val sourceY = point.y / 100f * stitchedHeightPx - topStripHeightPx
            QuadPoint(
                x = point.x.coerceIn(-100f, 200f),
                y = (sourceY / sourceHeightPx * 100f).coerceIn(-100f, 200f)
            )
        }
    }
}
