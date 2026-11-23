package com.manga.translator.translate

import com.manga.translator.translate.TextInkBounds.MIN_INK_PIXELS
import kotlin.math.abs

/**
 * 行框墨迹收紧 v2：取色极性 + 行列投影（2026-11-20 修「旁白文字偏左 + 字号偏大」真机回归）。
 *
 * 为什么不用 OTSU（[TextInkBounds]）：发光字旁白的行框里辉光占掉大半面积，OTSU 的
 * 「少数派 = 墨迹」会把辉光甚至背景当成墨迹 → 收紧框 ≈ 原框（被调用方的「面积 <92%
 * 才采用」闸门拒绝）或框直接撑满。真机 6 个气泡的 `ink_tilt` 日志里 v1 一条都没触发。
 *
 * v2 的口径：
 * - **极性来自取色**（textColor/bgColor 的亮度，不走 OTSU 猜方向）：字核阈值 = 从背景
 *   亮度向文字亮度走 [CORE_BIAS]（55%，过中点偏向字色）——辉光亮度居中，被挡在字核外；
 * - **行列投影**：逐列/逐行数字核像素数，边缘上「投影数不过峰值 15%」的列/行直接裁掉
 *   ——散落的噪声像素（个别亮斑/暗纹）不再把边界撑出去，这是 OTSU 包围盒做不到的。
 *
 * ## 2026-11-20 晚：为什么「取色不可靠就整框放弃」会让字号随机
 *
 * 上一版在 `|textLuma − bgLuma| < [MIN_CONTRAST_LUMA]` 时直接返回 null，调用方回退到
 * OTSU 口径 —— 而 OTSU 在发光字上恰好是失效的（见上）。于是**同一页里**：
 * 对比度够的气泡收紧成功 → 字号准；辉光把取色对比压到 40 以内的气泡收紧失败 →
 * 行高仍是含辉光的原框 → 字号大 1.3 倍。用户看到的就是「字号很随机，有时差不多，
 * 有时偏大」。
 *
 * 现在低对比度不再直接放弃：改用**框内亮度分布自己定极性**（[adaptiveCore]）——
 * 行框里就是「一行文字 + 背景」，p5/p95 的差通常远大于两色取色的差；墨迹取**少数派**
 * 那一侧（文字占比远低于背景）。真的没有分布（全框一个亮度）才返回
 * [Reason.NO_CONTRAST]，且失败原因会带出去给 `ink_tilt` 日志（`lit=3/7[ok,contrast,…]`），
 * 下次真机直接看出是「哪一档没收紧」。
 *
 * 纯 Kotlin、无 android 依赖，JVM 单测直接跑（同目录 `LineBoxInkTightenerTest`）。
 */
object LineBoxInkTightener {

    /** 字核亮度分位：从背景亮度向文字亮度走 55%（过中点），把辉光/抗锯齿挡在外面。 */
    const val CORE_BIAS = 0.55f

    /** 列/行闸门：投影数少于峰值 15% 的边缘列/行视为噪声裁掉（但至少 2 像素）。 */
    const val PROFILE_GATE_RATIO = 0.15f

    /** 整框连一列像样的字核都没有时放弃（防把纯噪点当字形）。 */
    const val MIN_PEAK_COLUMN_INK = 3

    /** 收紧结果不足原框 20% 面积视为极性错/量到噪点，放弃（宁可不动）。 */
    const val MIN_AREA_RATIO = 0.20f

    /** 文字与背景亮度差低于该值时判据不可靠，放弃。 */
    const val MIN_CONTRAST_LUMA = 40

    /** 收紧后的外扩余量（盖抗锯齿边），比例基于收紧框的宽/高，至少 1px。 */
    const val MARGIN_RATIO = 0.03f

    /** 自适应极性时排序采样的上限（行框通常几千像素，采样只为求分位，不必全排）。 */
    private const val ADAPTIVE_SAMPLE_LIMIT = 4096

    /** 自适应极性：中位数到墨迹那一端至少要有这么多亮度余量，否则框里没有「字 vs 底」两极。 */
    private const val ADAPTIVE_MIN_END_SPAN = 8

    /**
     * 失败/成功原因码。只用于诊断（`ink_tilt` 的 `lit=` 后缀），不参与任何判定。
     *
     * - `ok` 收紧生效；
     * - `small` 框太小（< 4px）；
     * - `contrast` 取色对比不足且框内分布也分不出两极；
     * - `core` 投影峰值 / 总字核太少（判不出字形）；
     * - `collapsed` 投影把某一维裁空了；
     * - `tight` 收紧过狠（面积 < 20%），多半极性错；
     * - `nocol` 没拿到文字/背景取色（调用方未走本函数）。
     */
    enum class Reason(val code: String) {
        OK("ok"),
        SMALL_BOX("small"),
        NO_CONTRAST("contrast"),
        NO_CORE("core"),
        COLLAPSED("collapsed"),
        OVER_TIGHT("tight"),
        NO_COLORS("nocol")
    }

    /** 收紧结果 + 原因码（[bounds] 为 null 时看 [reason]）。 */
    data class Outcome(val bounds: IntArray?, val reason: Reason)

    /**
     * 在 luma 区域（`[left, top, right, bottom)` 的像素，行优先）里找字核紧包围盒。
     *
     * @param textLuma 文字取色亮度（`colorLuma` 口径，0-255）
     * @param bgLuma 背景取色亮度
     * @param edgeGateRatio 边缘列/行闸门比例（默认 [PROFILE_GATE_RATIO]）。
     *   传 0 表示「只问有没有字核，不问密不密」—— 给**遮罩补齐**用（见 [tightenDetailed]）。
     * @return `intArrayOf(左, 上, 右, 下)`（区域坐标系，含少量外扩、夹在区域内）；
     *   判据不可靠（对比度不足/字核太少/收紧过狠）时返回 null，调用方保留原框。
     */
    fun tighten(
        luma: IntArray,
        width: Int,
        height: Int,
        textLuma: Int,
        bgLuma: Int,
        edgeGateRatio: Float = PROFILE_GATE_RATIO
    ): IntArray? = tightenDetailed(luma, width, height, textLuma, bgLuma, edgeGateRatio).bounds

    /**
     * 与 [tighten] 同口径，额外带回失败原因（诊断用）。
     *
     * ## edgeGateRatio = 0 是什么场景（2026-11-23）
     *
     * 默认 15% 的闸门是给「字号/排版收紧」用的：把辉光、暗纹这种**稀疏散布**的像素挡在外面。
     * 但它同时会系统性地裁掉**行尾标点** —— 一个 `..` 的点直径约 11px，逐列投影只有 3~4 个
     * 像素，而这一行的峰值列（竖笔画）有 40+，3/40 = 7.5% < 15% → 点被当成噪声裁掉。
     * 于是行框停在倒数第二个点，遮罩/盖板跟着短 40px，原文的点露在译文旁边
     * （真机 `알았습니다...`，用户：「红色标记包含省略号，但最后没有包含进去」）。
     *
     * 遮罩补齐要的恰恰是「这里有墨吗」而不是「这里墨够密吗」，所以那一档传 0：
     * 闸门退化成「至少 2 个像素」，点能过；辉光仍然过不了 —— 它挡在**字核阈值**外面
     * （[CORE_BIAS] 偏向字色），跟投影密度无关。两个机制各管一件事。
     */
    fun tightenDetailed(
        luma: IntArray,
        width: Int,
        height: Int,
        textLuma: Int,
        bgLuma: Int,
        edgeGateRatio: Float = PROFILE_GATE_RATIO
    ): Outcome {
        val size = width * height
        if (width < 4 || height < 4 || luma.size < size) {
            return Outcome(null, Reason.SMALL_BOX)
        }
        val core = resolveCore(luma, size, textLuma, bgLuma)
            ?: return Outcome(null, Reason.NO_CONTRAST)

        val colInk = IntArray(width)
        val rowInk = IntArray(height)
        var totalInk = 0
        for (y in 0 until height) {
            val base = y * width
            for (x in 0 until width) {
                val value = luma[base + x]
                val isInk = if (core.inkIsBright) value >= core.threshold else value <= core.threshold
                if (!isInk) continue
                colInk[x]++
                rowInk[y]++
                totalInk++
            }
        }
        val peakCol = colInk.max()
        val peakRow = rowInk.max()
        if (peakCol < MIN_PEAK_COLUMN_INK || totalInk < MIN_INK_PIXELS) {
            return Outcome(null, Reason.NO_CORE)
        }

        val gate = edgeGateRatio.coerceAtLeast(0f)
        val colGate = maxOf(2, (peakCol * gate).toInt())
        val rowGate = maxOf(2, (peakRow * gate).toInt())
        var x0 = 0
        while (x0 < width && colInk[x0] < colGate) x0++
        var x1 = width - 1
        while (x1 > x0 && colInk[x1] < colGate) x1--
        var y0 = 0
        while (y0 < height && rowInk[y0] < rowGate) y0++
        var y1 = height - 1
        while (y1 > y0 && rowInk[y1] < rowGate) y1--
        if (x1 <= x0 || y1 <= y0) return Outcome(null, Reason.COLLAPSED)
        if ((x1 - x0 + 1f) * (y1 - y0 + 1f) < size * MIN_AREA_RATIO) {
            return Outcome(null, Reason.OVER_TIGHT)
        }

        val marginX = maxOf(1, ((x1 - x0 + 1) * MARGIN_RATIO).toInt())
        val marginY = maxOf(1, ((y1 - y0 + 1) * MARGIN_RATIO).toInt())
        val outLeft = (x0 - marginX).coerceAtLeast(0)
        val outTop = (y0 - marginY).coerceAtLeast(0)
        val outRight = (x1 + 1 + marginX).coerceAtMost(width)
        val outBottom = (y1 + 1 + marginY).coerceAtMost(height)
        if (outRight <= outLeft || outBottom <= outTop) return Outcome(null, Reason.COLLAPSED)
        return Outcome(intArrayOf(outLeft, outTop, outRight, outBottom), Reason.OK)
    }

    /** 字核判定的两个参数（极性 + 阈值）。 */
    private data class Core(val inkIsBright: Boolean, val threshold: Float)

    /**
     * 决定「亮像素算墨迹还是暗像素算墨迹」以及阈值。
     *
     * 取色对比够（≥ [MIN_CONTRAST_LUMA]）时用取色（老口径，行为逐像素不变）；
     * 不够时**极性仍用取色方向**（幅度不准不代表方向错），阈值改由框内亮度分布定
     * （[adaptiveCore]）。
     */
    private fun resolveCore(luma: IntArray, size: Int, textLuma: Int, bgLuma: Int): Core? {
        val span = abs(textLuma - bgLuma)
        if (span >= MIN_CONTRAST_LUMA) {
            val inkIsBright = textLuma > bgLuma
            val threshold = if (inkIsBright) {
                bgLuma + (textLuma - bgLuma) * CORE_BIAS
            } else {
                bgLuma - (bgLuma - textLuma) * CORE_BIAS
            }
            return Core(inkIsBright, threshold)
        }
        // 取色两色完全相等 = 连方向都没有，自适应也救不了。
        if (textLuma == bgLuma) return null
        return adaptiveCore(luma, size, inkIsBright = textLuma > bgLuma)
    }

    /**
     * 低对比度兜底：极性来自取色，**阈值改由行框自己的亮度分布定**。
     *
     * 做法：采样求 p5 / p50 / p95，把 p50 当背景（框里背景像素远多于笔画），
     * 从 p50 向墨迹那一端走 [CORE_BIAS] 得到字核阈值：
     * - 墨迹偏亮：`p50 + (p95 − p50) × 0.55`（辉光亮度居中 → 挡在阈值外）；
     * - 墨迹偏暗：`p50 − (p50 − p5) × 0.55`。
     *
     * 为什么能修「字号随机」：上一版 `|text − bg| < 40` 直接放弃，回退的 OTSU 在发光字
     * 上同样失效 → 那一类气泡的行高永远含辉光（字号大 1.3 倍），而对比度够的气泡正常。
     * 现在幅度问题由局部分布接管，方向沿用取色，**同一页里所有气泡都会走同一条收紧**。
     *
     * 两端之一没有余量（`p95 − p50` 或 `p50 − p5` < 8）说明框里根本没有「字 vs 底」两极，
     * 返回 null 让调用方保留原框。
     */
    private fun adaptiveCore(luma: IntArray, size: Int, inkIsBright: Boolean): Core? {
        val step = maxOf(1, size / ADAPTIVE_SAMPLE_LIMIT)
        val sampleCount = (size + step - 1) / step
        val samples = IntArray(sampleCount)
        var index = 0
        var cursor = 0
        while (cursor < size && index < sampleCount) {
            samples[index++] = luma[cursor]
            cursor += step
        }
        if (index < 8) return null
        samples.sort()
        val used = index
        val p5 = samples[((used - 1) * 0.05f).toInt()]
        val p50 = samples[used / 2]
        val p95 = samples[((used - 1) * 0.95f).toInt()]
        if (p95 - p5 < MIN_CONTRAST_LUMA) return null
        if (inkIsBright) {
            if (p95 - p50 < ADAPTIVE_MIN_END_SPAN) return null
            return Core(inkIsBright = true, threshold = p50 + (p95 - p50) * CORE_BIAS)
        }
        if (p50 - p5 < ADAPTIVE_MIN_END_SPAN) return null
        return Core(inkIsBright = false, threshold = p50 - (p50 - p5) * CORE_BIAS)
    }
}
