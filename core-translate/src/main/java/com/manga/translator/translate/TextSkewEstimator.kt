package com.manga.translator.translate

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 墨迹**行投影**倾角估计（2026-11-21，倾斜文字兜底）。
 *
 * 为什么需要它：ML Kit 的逐行 `cornerPoints` 只对部分块给出（真机一页 5 块里只有
 * 1 块带四边形），没给时链路就没有 polygon/倾角 → 斜置面板上的台词被拍平。
 * 现有的 [TextTiltEstimator]（墨迹最小外接矩形）对**多行文字块**不可靠：
 * 块接近方形时最小外接矩形的方向是退化的（真机 3 行块 728×429，长宽比 1.7）。
 *
 * 做法（经典 deskew）：把墨迹点投影到「旋转 θ 后的行方向」，按投影直方图计锐度
 * `Σ h_i²`；文字行的角度让直方图最尖锐。扫描 ±[MAX_ABS_DEG]，再细扫 0.5°。
 *
 * **置信闸**：[MIN_PROFILE_GAIN] —— 最佳角度的锐度必须明显高于 0°（水平）。
 * 实测：水平文字 gain ≈ 1.00；真机倾斜面板 1.14~1.51；合成 4°/6°/9° 为
 * 1.37/1.65/2.33。闸门保证「正常横排一个字都不转」。
 *
 * 纯 Kotlin（灰度数组输入），JVM 单测见 `TextSkewEstimatorTest`。
 */
object TextSkewEstimator {

    /** 小于这个角度不值得转（避免把正常横排抖斜）。 */
    const val MIN_ABS_DEG = 2.0f

    /** 大于这个角度已接近竖排/单字，不作为横排倾角使用。 */
    const val MAX_ABS_DEG = 24.0f

    /** 最佳角度相对 0° 的锐度增益下限（水平文字 ≈1.0）。 */
    const val MIN_PROFILE_GAIN = 1.10

    /** 参与计算的最大墨迹点数；超过时按扫描顺序截断（不做等步长抽样：会与字间周期混叠）。 */
    private const val MAX_SAMPLES = 200000

    private const val COARSE_STEP_DEG = 2f
    private const val FINE_STEP_DEG = 0.5f

    // ---- inkRowBands 的分带参数 ----
    /** 行带打开阈值 = 平滑直方图峰值 × 它（2026-11-22 真机匾额调出）。 */
    private const val BAND_OPEN_RATIO = 0.10

    /** 行带最小跨度（px）：低于它的墨迹段当噪声丢弃。 */
    private const val BAND_MIN_SPAN_PX = 10

    /** 行带最小跨度相对最大带的下限比例：碎段（标点/噪声）不单独立带。 */
    private const val BAND_MIN_SPAN_RATIO = 0.15

    /** 一条行带至少要有这么多墨迹点。 */
    private const val BAND_MIN_INK_PX = 80

    /**
     * @param luma 行优先灰度（0..255），长度至少 `width * height`
     * @param width 宽（像素）
     * @param height 高（像素）
     * @return 倾角（度，屏幕坐标：正值 = 文字行向右下倾斜，与 CSS `rotate()` 同号）；
     *         水平/估不出/置信不足时返回 null。
     */
    fun estimateFromLuma(luma: IntArray, width: Int, height: Int): Float? {
        val points = extractInkPoints(luma, width, height) ?: return null
        val count = points.size
        val pointX = points.x
        val pointY = points.y

        var bestDeg = 0f
        var bestScore = 0.0
        var deg = -MAX_ABS_DEG
        while (deg <= MAX_ABS_DEG + 0.001f) {
            val score = profileSharpness(pointX, pointY, count, deg)
            if (score > bestScore) {
                bestScore = score
                bestDeg = deg
            }
            deg += COARSE_STEP_DEG
        }
        var fineDeg = bestDeg - COARSE_STEP_DEG
        val fineEnd = bestDeg + COARSE_STEP_DEG
        while (fineDeg <= fineEnd + 0.001f) {
            val score = profileSharpness(pointX, pointY, count, fineDeg)
            if (score > bestScore) {
                bestScore = score
                bestDeg = fineDeg
            }
            fineDeg += FINE_STEP_DEG
        }
        if (abs(bestDeg) < MIN_ABS_DEG || abs(bestDeg) > MAX_ABS_DEG) return null

        // 置信：必须明显比「按水平投影」更尖锐，否则就是正常横排/噪声。
        val zeroScore = profileSharpness(pointX, pointY, count, 0f)
        if (zeroScore <= 0.0 || bestScore / zeroScore < MIN_PROFILE_GAIN) return null
        return round(bestDeg * 2f) / 2f
    }

    /** 墨迹点集（少数派类；x/y 平行数组）。 */
    private class InkPoints(val x: IntArray, val y: IntArray, val size: Int)

    private fun extractInkPoints(luma: IntArray, width: Int, height: Int): InkPoints? {
        if (width < 8 || height < 8 || luma.size < width * height) return null
        val threshold = otsu(luma, width, height)
        var darkCount = 0
        val total = width * height
        for (i in 0 until total) {
            if (luma[i] <= threshold) darkCount++
        }
        if (darkCount == 0 || darkCount == total) return null
        // 与 TextTiltEstimator 同口径：少数派当墨迹（白字黑底时同样成立）。
        val inkIsDark = darkCount * 2 <= total

        val capacity = total.coerceAtMost(MAX_SAMPLES)
        val pointX = IntArray(capacity)
        val pointY = IntArray(capacity)
        var count = 0
        for (y in 0 until height) {
            val rowBase = y * width
            for (x in 0 until width) {
                val isInk = if (inkIsDark) luma[rowBase + x] <= threshold else luma[rowBase + x] > threshold
                if (!isInk) continue
                if (count >= capacity) break
                pointX[count] = x
                pointY[count] = y
                count++
            }
            if (count >= capacity) break
        }
        if (count < 60) return null
        return InkPoints(pointX, pointY, count)
    }

    /**
     * 一条墨迹行带（2026-11-22）。
     *
     * @param rect 行带的窗口坐标轴对齐包围盒 `[l, t, r, b]`（斜排行的 AABB 高度含倾斜跨度，
     *   会与相邻行的 AABB 重叠——这正是调用方必须用 [ryLo]/[ryHi] 屏蔽带外像素的原因）
     * @param ryLo / [ryHi] 行带在「旋转 ry = y·cosθ − x·sinθ」坐标系里的取值范围
     *   （与 [angleDeg] 同一 θ；带外像素 = 相邻行的墨迹，量角前必须抹掉）
     */
    class InkBand(
        val rect: FloatArray,
        val ryLo: Double,
        val ryHi: Double
    )

    /**
     * 在窗口内按给定倾角找「**墨迹行带**」（2026-11-22，倾斜文本透视梯形用）。
     *
     * 为什么需要它：OCR 的逐行框会被「斜排 + 断行拼接」合并成**跨行大框**
     * （真机匾额：ML Kit 把 3 行并成 2 框，大框的 AABB 跨了 3 行）——拿这种框当
     * 「首行 / 末行」去拼透视梯形，底边角度就是「两行混合」的值（实测下发 8.5°，
     * 末行真值 7.25°，用户「最后一行斜度不对」）。
     *
     * 做法（对齐参考项目的逐行几何）：把墨迹点旋转到「行方向 = 水平」的坐标系
     * （[angleDeg] 用块级投影角，[estimateFromLuma] 的结果），按 1px 行直方图找
     * 占据带（平滑桥接字间空隙），每条带给出窗口坐标 AABB 与 ry 区间。
     *
     * @param luma 行优先灰度（0..255），长度至少 `width * height`
     * @param angleDeg 块级倾角（度，屏幕坐标正值 = 右下倾）；null/越界按 0 处理
     * @return 行带列表（自上而下）；墨迹不足 / 无法分带时返回空表（调用方退回 OCR 行框路径）。
     */
    fun inkRowBands(luma: IntArray, width: Int, height: Int, angleDeg: Float?): List<InkBand> {
        val points = extractInkPoints(luma, width, height) ?: return emptyList()
        val theta = Math.toRadians((angleDeg ?: 0f).toDouble().coerceIn(-MAX_ABS_DEG.toDouble(), MAX_ABS_DEG.toDouble()))
        val cosT = cos(theta)
        val sinT = sin(theta)
        val n = points.size
        // 旋转后的「行坐标」ry = y·cosθ − x·sinθ（同一条文字行上的点 ry 近似相等）。
        val ry = DoubleArray(n)
        var ryMin = Double.MAX_VALUE
        var ryMax = -Double.MAX_VALUE
        for (i in 0 until n) {
            val value = points.y[i] * cosT - points.x[i] * sinT
            ry[i] = value
            if (value < ryMin) ryMin = value
            if (value > ryMax) ryMax = value
        }
        val span = (ryMax - ryMin).toInt() + 2
        if (span <= 0 || span > 20000) return emptyList()
        val histogram = IntArray(span)
        for (i in 0 until n) {
            val bin = (ry[i] - ryMin).toInt()
            if (bin in 0 until span) histogram[bin]++
        }
        // 平滑（桥接字间/标点造成的细缝），窗口随行高缩放：窄行小窗、宽行大窗。
        val blurRadius = (span / 40).coerceIn(2, 6)
        val blurred = DoubleArray(span)
        var running = 0.0
        for (i in 0 until span) {
            running += histogram[i].toDouble()
            if (i >= blurRadius * 2 + 1) running -= histogram[i - blurRadius * 2 - 1].toDouble()
            blurred[i] = running
        }
        val norm = (blurRadius * 2 + 1).toDouble()
        for (i in 0 until span) blurred[i] /= norm
        val peak = blurred.max()
        if (peak <= 0.0) return emptyList()
        val openThreshold = maxOf(peak * BAND_OPEN_RATIO, 1.0)

        // 连续占据段 = 行带候选；再按最小跨度和墨迹量过滤噪声段。
        val runs = ArrayList<IntArray>()
        var start = -1
        for (i in 0 until span) {
            if (blurred[i] > openThreshold) {
                if (start < 0) start = i
            } else if (start >= 0) {
                runs += intArrayOf(start, i - 1)
                start = -1
            }
        }
        if (start >= 0) runs += intArrayOf(start, span - 1)
        if (runs.isEmpty()) return emptyList()
        val maxRunSpan = runs.maxOf { it[1] - it[0] }
        val minRunSpan = maxOf(BAND_MIN_SPAN_PX, (maxRunSpan * BAND_MIN_SPAN_RATIO).toInt())
        val kept = runs.filter { it[1] - it[0] >= minRunSpan }
        if (kept.size < 2) return emptyList()

        // 每条带取成员点的窗口坐标 AABB，并带上 ry 区间（调用方屏蔽带外像素用）。
        val bands = ArrayList<InkBand>(kept.size)
        for (run in kept) {
            val lo = ryMin + run[0]
            val hi = ryMin + run[1] + 1.0
            var minX = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE
            var minY = Int.MAX_VALUE
            var maxY = Int.MIN_VALUE
            var members = 0
            for (i in 0 until n) {
                if (ry[i] < lo || ry[i] >= hi) continue
                members++
                if (points.x[i] < minX) minX = points.x[i]
                if (points.x[i] > maxX) maxX = points.x[i]
                if (points.y[i] < minY) minY = points.y[i]
                if (points.y[i] > maxY) maxY = points.y[i]
            }
            if (members < BAND_MIN_INK_PX || minX > maxX || minY > maxY) continue
            bands += InkBand(
                rect = floatArrayOf(minX.toFloat(), minY.toFloat(), maxX.toFloat(), maxY.toFloat()),
                ryLo = lo,
                ryHi = hi
            )
        }
        // 已按 ry 升序扫描 → bands 自上而下（θ>0 时 ry 随 y 增大）。
        return bands
    }

    /**
     * 行投影锐度：把点旋转到「行方向 = 水平」的坐标系，统计每一行的点数，
     * 返回 Σ h²（越尖锐越大）。
     */
    private fun profileSharpness(x: IntArray, y: IntArray, count: Int, deg: Float): Double {
        val theta = Math.toRadians(deg.toDouble())
        val cosT = cos(theta)
        val sinT = sin(theta)
        // 投影值范围：|y cosθ| + |x sinθ| 上界。
        var minValue = Double.MAX_VALUE
        var maxValue = -Double.MAX_VALUE
        for (i in 0 until count) {
            val value = y[i] * cosT - x[i] * sinT
            if (value < minValue) minValue = value
            if (value > maxValue) maxValue = value
        }
        val span = (maxValue - minValue).toInt() + 2
        if (span <= 0 || span > 20000) return 0.0
        val histogram = IntArray(span)
        for (i in 0 until count) {
            val value = y[i] * cosT - x[i] * sinT
            val bin = (value - minValue).toInt()
            if (bin in 0 until span) histogram[bin]++
        }
        var score = 0.0
        for (bin in histogram) {
            if (bin > 0) score += bin.toDouble() * bin
        }
        return score
    }

    /** OTSU 阈值（与 TextTiltEstimator 同实现，类间方差最大）。 */
    private fun otsu(luma: IntArray, width: Int, height: Int): Int {
        val histogram = IntArray(256)
        val total = width * height
        for (i in 0 until total) {
            val value = luma[i].coerceIn(0, 255)
            histogram[value]++
        }
        var sumAll = 0.0
        for (t in 0..255) sumAll += t.toDouble() * histogram[t]
        var weightBackground = 0.0
        var sumBackground = 0.0
        var bestThreshold = 0
        var bestVariance = -1.0
        for (t in 0..255) {
            weightBackground += histogram[t]
            if (weightBackground <= 0.0) continue
            val weightForeground = total - weightBackground
            if (weightForeground <= 0.0) break
            sumBackground += t.toDouble() * histogram[t]
            val meanBackground = sumBackground / weightBackground
            val meanForeground = (sumAll - sumBackground) / weightForeground
            val variance = weightBackground * weightForeground *
                (meanBackground - meanForeground) * (meanBackground - meanForeground)
            if (variance > bestVariance) {
                bestVariance = variance
                bestThreshold = t
            }
        }
        return bestThreshold
    }

    /**
     * 行**基线角**（2026-11-22，用户「底边应该取底边的角度」）。
     *
     * 为什么需要它：行投影锐度在真实倾角附近是**宽平台**（真机匾额末行 7.0~9.0° 的
     * Σh² 差 < 2%，扫出 8.5° 还是 9.0° 全凭采样），最小外接矩形又会被 `(0/1)` 这类
     * 高字形「压平」。而**基线是直的**：每一列墨迹的最低点就是基线取样，对字形
     * 高低分布、标点、发光晕都不敏感——离线基线拟合给 8.05°，与人工判读一致。
     *
     * 做法：OTSU 少数派当墨迹 → 每列取墨迹最低点（列取样数不足的跳过）→
     * 线性最小二乘拟合 y = a·x + b，两轮剔除离群列（|残差| > max(1.5σ, 6px)，
     * 下探的描边/分隔点不会拽歪拟合）→ 返回基线角 atan(a)。
     *
     * @param angleDeg 粗略倾角（度）。当前实现用**竖列**取样（基线拟合对个别取到
     *   邻行的列鲁棒剔除，不需要沿倾斜方向找点），参数保留是为了对齐同类入口签名。
     * @return 基线角（度，屏幕坐标正值 = 右下倾）；列覆盖不足 / 拟合退化返回 null。
     */
    fun baselineAngleFromLuma(
        luma: IntArray,
        width: Int,
        height: Int,
        angleDeg: Float?
    ): Float? {
        if (width < 32 || height < 12 || luma.size < width * height) return null
        val threshold = otsu(luma, width, height)
        var darkCount = 0
        val total = width * height
        for (i in 0 until total) {
            if (luma[i] <= threshold) darkCount++
        }
        if (darkCount == 0 || darkCount == total) return null
        val inkIsDark = darkCount * 2 <= total

        // 每列墨迹最低点：沿「垂直于基线」的短线扫，比纯竖列更贴斜排的底缘。
        // 简化实现：直接取竖列最低墨迹点（基线拟合对个别取到邻行的列鲁棒剔除）。
        val colX = ArrayList<Double>(width)
        val colY = ArrayList<Double>(width)
        for (x in 0 until width) {
            var lowest = -1
            for (y in height - 1 downTo 0) {
                val value = luma[y * width + x]
                val isInk = if (inkIsDark) value <= threshold else value > threshold
                if (isInk) {
                    lowest = y
                    break
                }
            }
            if (lowest >= 0) {
                colX.add(x.toDouble())
                colY.add(lowest.toDouble())
            }
        }
        val n = colX.size
        if (n < MIN_BASELINE_COLUMNS || colX[n - 1] - colX[0] < MIN_BASELINE_SPAN_PX) return null

        // 线性最小二乘 + 两轮离群剔除。
        var slope = 0.0
        var intercept = 0.0
        var inlierX = DoubleArray(n)
        var inlierY = DoubleArray(n)
        var inlierN = n
        for (i in 0 until n) {
            inlierX[i] = colX[i]
            inlierY[i] = colY[i]
        }
        for (round in 0 until 3) {
            var sx = 0.0
            var sy = 0.0
            var sxx = 0.0
            var sxy = 0.0
            for (i in 0 until inlierN) {
                sx += inlierX[i]
                sy += inlierY[i]
                sxx += inlierX[i] * inlierX[i]
                sxy += inlierX[i] * inlierY[i]
            }
            val denom = inlierN * sxx - sx * sx
            if (abs(denom) < 1e-9) return null
            slope = (inlierN * sxy - sx * sy) / denom
            intercept = (sy - slope * sx) / inlierN
            if (round == 2) break
            var sumSq = 0.0
            val resid = DoubleArray(inlierN)
            for (i in 0 until inlierN) {
                resid[i] = inlierY[i] - (slope * inlierX[i] + intercept)
                sumSq += resid[i] * resid[i]
            }
            val std = sqrt(sumSq / inlierN)
            val limit = max(std * 1.5, BASELINE_OUTLIER_MIN_PX)
            var kept = 0
            for (i in 0 until inlierN) {
                if (abs(resid[i]) <= limit) {
                    inlierX[kept] = inlierX[i]
                    inlierY[kept] = inlierY[i]
                    kept++
                }
            }
            if (kept < MIN_BASELINE_COLUMNS) break
            inlierN = kept
        }
        val angle = Math.toDegrees(atan2(slope, 1.0))
        if (!angle.isFinite() || abs(angle) > MAX_ABS_DEG) return null
        return angle.toFloat()
    }

    /** 基线拟合最少要有这么多「有墨迹的列」。 */
    private const val MIN_BASELINE_COLUMNS = 40

    /** 基线拟合的最小水平跨度（px）：太短的方向不可信。 */
    private const val MIN_BASELINE_SPAN_PX = 64.0

    /** 基线离群剔除的残差下限（px）：描边/下探笔画允许的范围。 */
    private const val BASELINE_OUTLIER_MIN_PX = 6.0
}
