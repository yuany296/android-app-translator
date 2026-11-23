package com.manga.translator.overlay

import android.graphics.Bitmap

import com.manga.translator.translate.Bubble

import com.manga.translator.translate.BubbleGeometry

import kotlin.math.ceil

import kotlin.math.max

import kotlin.math.min

import kotlin.math.abs

import kotlin.math.sqrt

/**

 * 像素源抽象（2026-11-19）：把采样与 `android.graphics.Bitmap` 解耦，

 * JVM 单元测试可以直接喂 `BufferedImage` 的真实截图（见 colorcases 调参用例），

 * 不必开 Robolectric。

 */

fun interface PixelSource {

    fun pixel(x: Int, y: Int): Int

}

/** [Bitmap] 适配器：生产链路继续传 Bitmap。 */

private class BitmapPixelSource(private val bitmap: Bitmap) : PixelSource {

    override fun pixel(x: Int, y: Int): Int = bitmap.getPixel(x, y)

}

data class BubbleColors(

    val textColor: Int,

    val strokeColor: Int,

    val bgColor: Int = 0xFFFFFFFF.toInt(),

    /**

     * 原文本身有没有描边（白边/黑边）。

     *

     * 2026-09-30 用户要求：「除了背景复杂，还有就是原文有的时候，也需要黑边白边」——

     * 原作者给文字加了描边就是一种排版意图，译文的风格要跟原文一致，

     * 不能因为「这次背景恰好是单色」就把描边吞掉。

     */

    val originalHadOutline: Boolean = false,

    /**

     * 外圈/容器边带一致率（0..1）：采样里贴着采样底色（距离 ≤ 24）的像素占比。

     *

     * 为什么要它（2026-10-13 用户反馈「这个截页处的气泡框是纯色背景，但是它用的是清理图。

     * 希望处理为 solid」）：区域检测没命中时气泡一律被当成复杂背景（`bg_type=none`），

     * 盖板从**清理图**（inpaint 产物）裁切 —— 白气泡边上于是出现擦不干净的灰痕。

     * 外圈一致率就是「这一圈到底是不是一条平底色」的量测值，见 [flatBackground]。

     */

    val bgCoverage: Float = 0f,

    /** 墨色采样到的像素数（诊断用；太少说明颜色是退化值，见 `sampled_colors` 日志）。 */

    val inkSamples: Int = 0,

    /** 底色采样到的像素数（诊断用；实底气泡走容器边带，样本数应足够）。 */

    val bgSamples: Int = 0,

    /**

     * 墨色候选桶 Top3（2026-11-19 诊断）：`(颜色, 像素数)` 按像素数降序。

     * 旁白发光字「该取多亮的紫」靠这行日志裁决 —— 众数桶被描边/抗锯齿边带偏时，

     * 候选列表里能直接看到亮色填充桶差多少票。

     */

    val inkTopCandidates: List<InkCandidate> = emptyList()

) {

    /** 墨色候选桶（诊断用，见 [inkTopCandidates]）。 */

    data class InkCandidate(val color: Int, val count: Int)

    /**

     * 这块底是不是一条「亮的平底色」→ 允许把盖板换成纯色平涂（`bg_type=solid`），

     * 不必再走清理图。判据与阈值见 [BubbleBackgroundPolicy]（对齐参考项目

     * `bubble-colors.js` 的 `adaptiveBackground` 升级）。

     */

    val flatBackground: Boolean

        get() = BubbleBackgroundPolicy.isFlatBrightBackground(bgColor, bgCoverage)

}

/** 外圈采样结果：底色 + 一致率（见 [BubbleColors.bgCoverage]）。 */

data class BubbleBackground(

    val color: Int,

    val coverage: Float,

    /** 参与统计的采样像素数（诊断用）。 */

    val samples: Int = 0

) {

    /** 这条外圈量出来是「亮的平底色」→ 可以把盖板换成纯色平涂（见 [BubbleColors.flatBackground]）。 */

    val flatBackground: Boolean

        get() = BubbleBackgroundPolicy.isFlatBrightBackground(color, coverage)

}

/**

 * 墨色量化桶总数：每通道 6 bit（256 / 4 = 64 级）→ 64³。

 * 桶数组**必须**开这么大；开小了就会静默丢掉大半色彩空间（见 [BubbleColorExtractor.sampleInkColor] 注释）。

 */

internal const val INK_BUCKET_COUNT = 64 * 64 * 64

/**

 * 参考 C:\homework\translator 的 kakaopage 设计（`extension/src/rendering/bubble-colors.js`）：

 * 1. 背景色 = 纯色气泡取「容器内边带」、其余取文字框外圈，4bit 众数桶 + 桶内均值；

 * 2. 墨色 = 与背景 RGB 欧氏距离 >= 42 的像素，量化到 24 级桶取主导桶中心（支持彩色文字）；

 * 3. 可读性：墨色与背景对比度 >= 4.5 **或彩色（色度 >= 40）** 时保留原墨色

 *    （彩色字的可读性由必渲染的描边保证），否则取对比度更高的纯黑/纯白；

 * 4. 描边 = 文字亮度 < 0.45 用白，否则用黑（与背景无关，保证文字轮廓清晰）；

 * 5. 白描边守卫：主导桶若「无彩且近白」，说明采到的是白描边而不是笔画，

 *    在其余桶里找「有色度 + 离背景够远 + 像素数够」的彩色候选让位（2026-09-28 对齐 v4）。

 */

class BubbleColorExtractor {

    /**

     * 只采背景色与外圈一致率（比 [extract] 便宜：不跑墨色桶统计）。

     *

     * 用途：`bg_type=none` 的气泡在**擦字/渲染之前**做一次「这块是不是平底色」的复核

     * （见 [BubbleColors.flatBackground]）—— 是的话升级成 solid，盖板走纯色平涂，

     * 不再从清理图裁（inpaint 的灰痕正是用户看到的「气泡边上不干净」）。

     */

    fun sampleBackground(bitmap: Bitmap, bubble: Bubble): BubbleBackground? {

        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null

        return sampleBackground(BitmapPixelSource(bitmap), bitmap.width, bitmap.height, bubble)

    }

    fun sampleBackground(source: PixelSource, width: Int, height: Int, bubble: Bubble): BubbleBackground? {

        val box = contentBoxPx(width, height, bubble) ?: return null

        return sampleBackgroundColor(

            source,

            box[0],

            box[1],

            box[2],

            box[3],

            box[2] - box[0],

            box[3] - box[1]

        )

    }

    fun extract(bitmap: Bitmap, bubble: Bubble): BubbleColors {

        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {

            return fallbackColors()

        }

        return extract(BitmapPixelSource(bitmap), bitmap.width, bitmap.height, bubble)

    }

    fun extract(

        source: PixelSource,

        width: Int,

        height: Int,

        bubble: Bubble,

        /** 调参诊断（可空）：字身核心色的候选明细，仅测试 harness 使用。 */

        inkDebugLog: ((String) -> Unit)? = null

    ): BubbleColors {

        val box = contentBoxPx(width, height, bubble) ?: return fallbackColors()

        val left = box[0]

        val top = box[1]

        val right = box[2]

        val bottom = box[3]

        val boxW = right - left

        val boxH = bottom - top

        val sampled = sampleBackgroundForBubble(source, width, height, bubble, left, top, right, bottom, boxW, boxH)

            ?: return fallbackColors()

        // 内部底色复核（2026-11-22）：环采样假设「环 = 文字背后的底色」。OCR 内容框
        // 比真实文字/气泡大一圈时该假设失效 —— 环整圈落在气泡外的画面上，底色被采成
        // 画面暗色（真机：红字 + 白→粉渐变泡 → 黑盖板 + 粉白字）。底色必须真实
        // **出现在文字背后**才算数，见 [sampleInteriorBackground]。

        val interior = sampleInteriorBackground(source, left, top, right, bottom, sampled.color, inkDebugLog)

        val bgColor: Int

        val bgCoverage: Float

        if (interior != null) {

            inkDebugLog?.invoke(

                "interior ring_share=%.2f mode=#%06X mode_cov=%.2f n=%d".format(

                    interior.ringShare,

                    interior.modeColor and 0xFFFFFF,

                    interior.modeCoverage,

                    interior.samples

                )

            )

        }

        val useInterior = interior != null &&

            interior.ringShare < INTERIOR_RING_SHARE_MIN &&

            interior.modeCoverage >= INTERIOR_MIN_MODE_COVERAGE &&

            rgbDistance(interior.modeColor, sampled.color) >= INTERIOR_SWITCH_MIN_DISTANCE

        if (useInterior && interior != null) {

            bgColor = interior.modeColor

            bgCoverage = interior.modeCoverage

        } else {

            bgColor = sampled.color

            bgCoverage = sampled.coverage

        }

        val inkColor = sampleInkColor(source, left, top, right, bottom, bgColor, inkDebugLog)

        val textColor = chooseReadableTextColor(inkColor.color, bgColor)

        // 描边色（2026-11-19 调参改口径）：彩色字一律白边 —— 黄底绿字案例的填充

        // 是浅绿（亮度 > 0.45），旧阈值把它判成黑边，与原文白边相反。只对

        // 「近白的字」用黑边（白字在深底上的常规描边）。

        val strokeColor = if (relativeLuminance(textColor) >= STROKE_BLACK_MIN_LUMA) {

            0xFF000000.toInt()

        } else {

            0xFFFFFFFF.toInt()

        }

        return BubbleColors(

            textColor = textColor,

            strokeColor = strokeColor,

            bgColor = bgColor,

            originalHadOutline = originalHadOutline(inkColor, textColor),

            // 内部复核胜出时，一致率跟着换成「内部众数色的一致率」——
            // flatBackground 的语义是「这块底是不是一条平底色」，底色换了量测源也要换。

            bgCoverage = bgCoverage,

            inkSamples = inkColor.inkPixels,

            bgSamples = sampled.samples,

            inkTopCandidates = inkColor.topBuckets.map { (bucket, count) ->

                BubbleColors.InkCandidate(color = bucketColor(bucket), count = count)

            }

        )

    }

    /**

     * 底色采样源选择（2026-11-01）：

     *

     * - `bgType=solid`：优先从**气泡容器内边带**采（容器框内缩 8%+8px，排除文字框），

     *   因为文字框紧贴字形，外圈容易被笔画/描边污染；边带是真正的气泡底色。

     * - 其他（旁白/复杂背景）：保持原来的文字框外圈采样。

     *

     * 边距不足、样本不够时都回退原路径 —— 不改变行为，只是多一次有上限的尝试。

     */

    private fun sampleBackgroundForBubble(

        source: PixelSource,

        width: Int,

        height: Int,

        bubble: Bubble,

        left: Int,

        top: Int,

        right: Int,

        bottom: Int,

        boxW: Int,

        boxH: Int

    ): BubbleBackground? {

        if (bubble.bgType.equals("solid", ignoreCase = true)) {

            sampleSolidBackgroundBand(source, width, height, bubble, left, top, right, bottom)?.let { return it }

        }

        return sampleBackgroundColor(source, left, top, right, bottom, boxW, boxH)

    }

    /**

     * 实底气泡：从「容器框内缩后的边带 − 文字框」采样。

     *

     * 采样点有上限（[MAX_BAND_SAMPLES]），按边带面积开方取步长；边带太窄或样本不足返回 null，

     * 调用方回退文字框环。纯像素读取，不新增 OCR/翻译请求。

     */

    private fun sampleSolidBackgroundBand(

        source: PixelSource,

        width: Int,

        height: Int,

        bubble: Bubble,

        contentLeft: Int,

        contentTop: Int,

        contentRight: Int,

        contentBottom: Int

    ): BubbleBackground? {

        val outer = BubbleGeometry.outerRect(bubble)

        val regionLeft = ((outer.left / 100f) * width).toInt().coerceIn(0, width - 1)

        val regionTop = ((outer.top / 100f) * height).toInt().coerceIn(0, height - 1)

        val regionRight = ((outer.right / 100f) * width).toInt().coerceIn(regionLeft + 1, width)

        val regionBottom = ((outer.bottom / 100f) * height).toInt().coerceIn(regionTop + 1, height)

        val boxes = solidBackgroundBandBoxes(

            contentLeft = contentLeft,

            contentTop = contentTop,

            contentRight = contentRight,

            contentBottom = contentBottom,

            regionLeft = regionLeft,

            regionTop = regionTop,

            regionRight = regionRight,

            regionBottom = regionBottom

        ) ?: return null

        val bandLeft = boxes[0]

        val bandTop = boxes[1]

        val bandRight = boxes[2]

        val bandBottom = boxes[3]

        val textLeft = boxes[4]

        val textTop = boxes[5]

        val textRight = boxes[6]

        val textBottom = boxes[7]

        val bandArea = (bandRight - bandLeft).toLong() * (bandBottom - bandTop).toLong()

        val stride = ceil(sqrt(bandArea.toDouble() / MAX_BAND_SAMPLES)).toInt().coerceAtLeast(1)

        val rs = IntArray(MAX_BAND_SAMPLES)

        val gs = IntArray(MAX_BAND_SAMPLES)

        val bs = IntArray(MAX_BAND_SAMPLES)

        var count = 0

        var y = bandTop

        while (y < bandBottom) {

            var x = bandLeft

            while (x < bandRight) {

                val inText = x >= textLeft && x < textRight && y >= textTop && y < textBottom

                if (!inText) {

                    val pixel = source.pixel(x, y)

                    if (pixel ushr 24 >= ALPHA_THRESHOLD && count < rs.size) {

                        rs[count] = (pixel shr 16) and 0xFF

                        gs[count] = (pixel shr 8) and 0xFF

                        bs[count] = pixel and 0xFF

                        count++

                    }

                }

                x += stride

            }

            y += stride

        }

        if (count < MIN_BG_SAMPLES) return null

        return backgroundFromSamples(rs, gs, bs, count)

    }

    /**

     * 容器边带框（像素，左闭右开）：

     * `[bandLeft, bandTop, bandRight, bandBottom, textLeft, textTop, textRight, textBottom]`。

     *

     * 返回 null = 边距太窄（文字框几乎填满容器），调用方回退文字框环。

     * 纯函数，便于 JVM 单测（不依赖 Bitmap）。

     */

    internal fun solidBackgroundBandBoxes(

        contentLeft: Int,

        contentTop: Int,

        contentRight: Int,

        contentBottom: Int,

        regionLeft: Int,

        regionTop: Int,

        regionRight: Int,

        regionBottom: Int

    ): IntArray? {

        val regionW = regionRight - regionLeft

        val regionH = regionBottom - regionTop

        if (regionW < MIN_BAND_REGION_PX || regionH < MIN_BAND_REGION_PX) return null

        val insetX = max(MIN_BAND_INSET_PX, (regionW * BAND_INSET_RATIO).toInt())

        val insetY = max(MIN_BAND_INSET_PX, (regionH * BAND_INSET_RATIO).toInt())

        val bandLeft = regionLeft + insetX

        val bandTop = regionTop + insetY

        val bandRight = regionRight - insetX

        val bandBottom = regionBottom - insetY

        if (bandRight - bandLeft < 2 || bandBottom - bandTop < 2) return null

        val textLeft = contentLeft - BAND_TEXT_PAD_PX

        val textTop = contentTop - BAND_TEXT_PAD_PX

        val textRight = contentRight + BAND_TEXT_PAD_PX

        val textBottom = contentBottom + BAND_TEXT_PAD_PX

        val overlapLeft = max(bandLeft, textLeft)

        val overlapTop = max(bandTop, textTop)

        val overlapRight = min(bandRight, textRight)

        val overlapBottom = min(bandBottom, textBottom)

        val overlapArea = if (overlapRight > overlapLeft && overlapBottom > overlapTop) {

            (overlapRight - overlapLeft).toLong() * (overlapBottom - overlapTop).toLong()

        } else {

            0L

        }

        val bandArea = (bandRight - bandLeft).toLong() * (bandBottom - bandTop).toLong()

        if (bandArea - overlapArea < MIN_BAND_AREA_PX) return null

        return intArrayOf(

            bandLeft, bandTop, bandRight, bandBottom,

            textLeft, textTop, textRight, textBottom

        )

    }

    /** 文字内容框（像素，左闭右开）；退化到 <3px 时返回 null。 */

    private fun contentBoxPx(width: Int, height: Int, bubble: Bubble): IntArray? {

        val rect = BubbleGeometry.contentRect(bubble)

        val left = ((rect.left / 100f) * width).toInt().coerceIn(0, width - 1)

        val top = ((rect.top / 100f) * height).toInt().coerceIn(0, height - 1)

        val right = ((rect.right / 100f) * width).toInt().coerceIn(left + 1, width)

        val bottom = ((rect.bottom / 100f) * height).toInt().coerceIn(top + 1, height)

        if (right - left < 3 || bottom - top < 3) return null

        return intArrayOf(left, top, right, bottom)

    }

    private fun sampleBackgroundColor(

        source: PixelSource,

        left: Int,

        top: Int,

        right: Int,

        bottom: Int,

        boxW: Int,

        boxH: Int

    ): BubbleBackground? {

        val thicknessX = (boxW * RING_RATIO).toInt().coerceAtLeast(1)

        val thicknessY = (boxH * RING_RATIO).toInt().coerceAtLeast(1)

        // ⚠️ 历史实现：数组只开 MAX_BG_SAMPLES 格，先遍历上/下边、再遍历左/右边，

        // 环像素超上限时**直接丢弃**剩余部分 —— 大框只剩上边一条（640×420 的框里

        // 上边就已占满 8192），底色于是被「上边框/相邻画面」带偏，墨色距离筛选也跟着偏。

        // 改为按固定间隔对整条环抽样：四条边都参与，样本数仍受 8192 约束。

        val estimatedRing = boxW * 2 * thicknessY + boxH * 2 * thicknessX

        val ringStride = ringSampleStride(estimatedRing)

        val rs = IntArray(estimatedRing.coerceAtMost(MAX_BG_SAMPLES).coerceAtLeast(1))

        val gs = IntArray(rs.size)

        val bs = IntArray(rs.size)

        var count = 0

        var seen = 0

        fun addRingPixel(pixel: Int) {

            if (pixel ushr 24 < ALPHA_THRESHOLD) return

            if (seen++ % ringStride != 0) return

            if (count >= rs.size) return

            rs[count] = (pixel shr 16) and 0xFF

            gs[count] = (pixel shr 8) and 0xFF

            bs[count] = pixel and 0xFF

            count++

        }

        for (y in top until bottom) {

            val inTopRing = y < top + thicknessY

            val inBottomRing = y >= bottom - thicknessY

            if (!inTopRing && !inBottomRing) continue

            for (x in left until right) {

                addRingPixel(source.pixel(x, y))

            }

        }

        for (x in left until right) {

            val inLeftRing = x < left + thicknessX

            val inRightRing = x >= right - thicknessX

            if (!inLeftRing && !inRightRing) continue

            for (y in top until bottom) {

                addRingPixel(source.pixel(x, y))

            }

        }

        if (count < MIN_BG_SAMPLES) return null

        return backgroundFromSamples(rs, gs, bs, count)

    }

    /**

     * 由采样像素求主导底色 + 一致率（环采样与容器边带共用）。

     *

     * 主导色桶（2026-10-11 用户：「白气泡上贴了一块灰的」）：环采样常被污染 ——

     * 框比气泡的锯齿轮廓大时，底部环采到气泡外的灰天空；逐通道中位数取到

     * 「白 × 灰」的混合色 → 盖板变成灰的。改为 4bit/通道量化取**众数桶**，

     * 再对桶内真实像素求均值：纯净环时与中位数一致，被污染时众数 = 气泡真正的底色。

     */

    private fun backgroundFromSamples(

        rs: IntArray,

        gs: IntArray,

        bs: IntArray,

        count: Int

    ): BubbleBackground? {

        val bucketCounts = IntArray(BG_BUCKET_COUNT)

        val bucketR = IntArray(BG_BUCKET_COUNT)

        val bucketG = IntArray(BG_BUCKET_COUNT)

        val bucketB = IntArray(BG_BUCKET_COUNT)

        for (index in 0 until count) {

            val r = rs[index]

            val g = gs[index]

            val b = bs[index]

            val bucket = (r shr 4) shl 8 or ((g shr 4) shl 4) or (b shr 4)

            bucketCounts[bucket]++

            bucketR[bucket] += r

            bucketG[bucket] += g

            bucketB[bucket] += b

        }

        var best = 0

        for (bucket in 1 until BG_BUCKET_COUNT) {

            if (bucketCounts[bucket] > bucketCounts[best]) best = bucket

        }

        val bestCount = bucketCounts[best]

        if (bestCount == 0) return null

        val color = packRgb(bucketR[best] / bestCount, bucketG[best] / bestCount, bucketB[best] / bestCount)

        // 一致率：贴着主导色的采样像素占比。这是「这块底是不是一条平底色」

        // 的唯一量测依据（见 [BubbleColors.flatBackground]），所以直接在**原始采样**上算 ——

        // 与主导色同源，纯净白气泡 ≈ 1.0，被插画/网点污染的外圈会明显低于阈值。

        val ring = IntArray(count)

        for (index in 0 until count) {

            ring[index] = packRgb(rs[index], gs[index], bs[index])

        }

        return BubbleBackground(

            color = color,

            coverage = BubbleBackgroundPolicy.ringCoverage(ring, count, color),

            samples = count

        )

    }

    /** 内容框内部底色复核结果（2026-11-22，见 [sampleInteriorBackground]）。 */

    internal data class InteriorSampling(

        /** 内部众数色 = 文字之间露出的真实底色候选。 */

        val modeColor: Int,

        /** 内部一致率：贴着 [modeColor]（≤24）的内部像素占比。 */

        val modeCoverage: Float,

        /** 内部像素里贴着「环底色」的占比 —— 环底色是否真实出现在文字背后。 */

        val ringShare: Float,

        /** 参与统计的内部采样像素数。 */

        val samples: Int

    )

    /**
     * 内容框内部底色复核（2026-11-22 真机案例驱动）：
     *
     * 环采样的隐含假设是「内容框外的紧邻一圈 = 文字背后的底色」。OCR 内容框比真实
     * 文字/气泡大一圈（ML Kit 行框噪声、断行合并外扩）时，环整圈落在气泡**外**的
     * 画面上 —— 红字白粉渐变泡悬在暗色场景里，底色被采成 #020203，随后墨色采样把
     * 气泡的粉底当成「墨迹」，最终渲染成「黑盖板 + 粉白字」，完全不可读。
     *
     * 这条复核只量一个事实：**环底色是否真的出现在文字背后**。
     * - 对内容框内部采样（与墨色同款步长，样本数同上限）；
     * - ringShare = 内部像素贴着环底色（≤[BubbleBackgroundPolicy.RING_UNIFORM_DISTANCE]）的占比
     *   —— 真底色必然大量出现在字行之间，环底色是画面色时该占比趋近 0；
     * - modeColor/modeCoverage = 内部 4bit 众数桶（与 [backgroundFromSamples] 同口径）
     *   及其一致率 —— 环不可信时用它替代：文字之间露出的颜色就是盖板该用的颜色。
     *
     * 纯像素读取；调用方按 [INTERIOR_RING_SHARE_MIN] / [INTERIOR_MIN_MODE_COVERAGE] /
     * [INTERIOR_SWITCH_MIN_DISTANCE] 三道闸决定是否换底色，全部通过才换。
     */

    internal fun sampleInteriorBackground(

        source: PixelSource,

        left: Int,

        top: Int,

        right: Int,

        bottom: Int,

        ringColor: Int,

        debugLog: ((String) -> Unit)? = null

    ): InteriorSampling? {

        val step = inkSampleStep(right - left, bottom - top)

        val rs = IntArray(MAX_INK_SAMPLES)

        val gs = IntArray(MAX_INK_SAMPLES)

        val bs = IntArray(MAX_INK_SAMPLES)

        var count = 0

        var y = top

        while (y < bottom) {

            var x = left

            while (x < right) {

                val pixel = source.pixel(x, y)

                if (pixel ushr 24 >= ALPHA_THRESHOLD && count < rs.size) {

                    rs[count] = (pixel shr 16) and 0xFF

                    gs[count] = (pixel shr 8) and 0xFF

                    bs[count] = pixel and 0xFF

                    count++

                }

                x += step

            }

            y += step

        }

        if (count < MIN_BG_SAMPLES) return null

        val bucketCounts = IntArray(BG_BUCKET_COUNT)

        val bucketR = IntArray(BG_BUCKET_COUNT)

        val bucketG = IntArray(BG_BUCKET_COUNT)

        val bucketB = IntArray(BG_BUCKET_COUNT)

        var ringMatched = 0

        for (index in 0 until count) {

            val r = rs[index]

            val g = gs[index]

            val b = bs[index]

            val bucket = (r shr 4) shl 8 or ((g shr 4) shl 4) or (b shr 4)

            bucketCounts[bucket]++

            bucketR[bucket] += r

            bucketG[bucket] += g

            bucketB[bucket] += b

            val pixel = packRgb(r, g, b)

            if (BubbleBackgroundPolicy.rgbDistance(pixel, ringColor) <= BubbleBackgroundPolicy.RING_UNIFORM_DISTANCE) {

                ringMatched++

            }

        }

        var best = 0

        for (bucket in 1 until BG_BUCKET_COUNT) {

            if (bucketCounts[bucket] > bucketCounts[best]) best = bucket

        }

        val bestCount = bucketCounts[best]

        if (bestCount == 0) return null

        val modeColor = packRgb(bucketR[best] / bestCount, bucketG[best] / bestCount, bucketB[best] / bestCount)

        val ring = IntArray(count)

        for (index in 0 until count) {

            ring[index] = packRgb(rs[index], gs[index], bs[index])

        }

        return InteriorSampling(

            modeColor = modeColor,

            modeCoverage = BubbleBackgroundPolicy.ringCoverage(ring, count, modeColor),

            ringShare = ringMatched.toFloat() / count.toFloat(),

            samples = count

        )

    }

    /**

     * 「离背景足够远」的像素（= 笔画 + 描边）统计。

     *

     * 为什么要把近白/近黑单独数出来：描边在**墨迹像素**里的占比是它唯一的可靠特征

     * —— 白边环 + 深色笔画时，近白像素会占到墨迹的两三成，而纯深色字一个近白像素都没有。

     * 见 [originalHadOutline]。

     */

    internal data class InkSampling(

        val color: Int,

        val inkPixels: Int,

        val nearWhitePixels: Int,

        val nearBlackPixels: Int,

        /** 像素数 Top3 的非零墨色桶 `(bucket, count)`（诊断，见 [BubbleColors.inkTopCandidates]）。 */

        val topBuckets: List<Pair<Int, Int>> = emptyList()

    )

    private fun sampleInkColor(

        source: PixelSource,

        left: Int,

        top: Int,

        right: Int,

        bottom: Int,

        bgColor: Int,

        inkDebugLog: ((String) -> Unit)? = null

    ): InkSampling {

        val bgR = (bgColor shr 16) and 0xFF

        val bgG = (bgColor shr 8) and 0xFF

        val bgB = bgColor and 0xFF

        // 量化桶空间必须是完整的 64³ = 262144。

        // ⚠️ 历史 bug（2026-09-29 用户反馈「粉红色的字没有变红」）：这里曾写成

        // `IntArray(bucketCount.coerceAtMost(MAX_INK_SAMPLES * 2))` → 数组只有 16384 个格子，

        // 而 bucket 索引最大到 262143，配合下面的 `if (bucket < buckets.size)` 守卫，

        // 等于**把所有红通道 >= 16 的像素全部丢掉** —— 只有接近纯黑（r<16）的墨色能被统计到。

        // 后果：彩色文字（粉字 #e0447c、深蓝 #143c6e…）永远凑不够 MIN_INK_SAMPLES，

        // 一律退化到 DARK_TEXT #181818，看起来就是「彩色字被压成黑色」。

        val buckets = IntArray(INK_BUCKET_COUNT)

        var total = 0

        // 描边证据：在「离背景足够远」的像素里，近白/近黑的各有多少（见 [originalHadOutline]）。

        var nearWhite = 0

        var nearBlack = 0

        // ⚠️ 历史实现是 `area / MAX_INK_SAMPLES`，实际采样数 ≈ MAX² / area：

        // 640×420 的框只剩 20×14 个位置、真正的墨色像素只有几十个（同一张图里的深蓝字

        // #143C6E 会被采成 #42628A），大旁白/合并块更稀。按面积开方取步长，样本数才真的

        // 落在 8192 附近；小框仍然逐像素（开方后为 1）。

        val step = inkSampleStep(right - left, bottom - top)

        var y = top

        while (y < bottom) {

            var x = left

            while (x < right) {

                val pixel = source.pixel(x, y)

                if (pixel ushr 24 >= ALPHA_THRESHOLD) {

                    val r = (pixel shr 16) and 0xFF

                    val g = (pixel shr 8) and 0xFF

                    val b = pixel and 0xFF

                    val dr = r - bgR

                    val dg = g - bgG

                    val db = b - bgB

                    val distance = sqrt((dr * dr + dg * dg + db * db).toFloat())

                    if (distance >= INK_DISTANCE_THRESHOLD) {

                        val bucket = inkBucketIndex(r, g, b)

                        buckets[bucket]++

                        total++

                        if (isNearWhitePixel(r, g, b)) nearWhite++

                        if (isNearBlackPixel(r, g, b)) nearBlack++

                    }

                }

                x += step

            }

            y += step

        }

        if (total < MIN_INK_SAMPLES) {

            val bgLuma = luma(bgColor)

            return InkSampling(

                color = if (bgLuma >= LUMA_SPLIT) DARK_TEXT else LIGHT_TEXT,

                inkPixels = total,

                nearWhitePixels = 0,

                nearBlackPixels = 0

            )

        }

        // 先按像素数降序，跳过「与背景对比度 < 2」的桶（浅底上的白描边必然被跳过），

        // 再套白描边守卫；两者都不满足时回退像素数最多者。

        val ranked = buckets.indices

            .filter { buckets[it] > 0 }

            .sortedByDescending { buckets[it] }

        val dominant = ranked.firstOrNull { index ->

            contrastRatio(bucketColor(index), bgColor) >= INK_BACKGROUND_MIN_CONTRAST

        } ?: ranked.firstOrNull() ?: return InkSampling(

            color = fallbackInk(bgColor),

            inkPixels = total,

            nearWhitePixels = nearWhite,

            nearBlackPixels = nearBlack

        )

        // 字身核心色（2026-11-19，第五轮调参的最终口径）：在彩色桶（色度 ≥

        // [CORE_INK_MIN_CHROMA]、像素数 ≥ max(16, 总墨量 [CORE_INK_MIN_RATIO])）里

        // 取**离背景最远**的那桶。

        //

        // 为什么取最远：风格化文字（白边字/光晕字/彩底上的彩字）的墨迹里，

        // 白边光晕（近白）和抗锯齿混色（贴着背景）都比**字身填充**更靠近背景色。

        // 五个真机案例的墨迹众数全部失守——白边像素（绿字羊皮纸 top 桶 #FEFEFEx568）、

        // 光晕（紫光晕暗底 #FEFEFEx562）、混色桶（黄底绿字 #C2E266 色度反而最高）——

        // 只有「离背景最远的彩色簇」稳定落在字身填充上。纯黑白字没有任何彩色桶

        // → null，回退众数（保持黑字行为不变）。

        val coreInk = pickCoreInkColor(

            candidates = ranked.map { bucketColor(it) to buckets[it] },

            bgColor = bgColor,

            debugLog = inkDebugLog,
            dominantColor = bucketColor(dominant),
            // 族级证据（2026-11-20）：单桶路线的「族票弱」「光晕混色」闸要用。
            // 族票数与「背景同色相强族」对单桶/族回退两条路线是同一份事实。
            familyVotes = hueFamilyVotes(ranked.map { bucketColor(it) to buckets[it] }),
            sameHueBackgroundReps = strongSameHueBackgroundReps(
                candidates = ranked.map { bucketColor(it) to buckets[it] },
                bgColor = bgColor,
                dominantColor = bucketColor(dominant)
            )
        )

        // ⚠️ coreInk 已经是**颜色值**（pickCoreInkColor 返回 bucketColor 后的 RGB）；

        // 两个守卫返回的是**桶下标**，要各自 bucketColor。2026-11-19 真机调参时

        // 曾把 coreInk 的颜色再过一次 bucketColor() 二次量化，选对的字身色被搅成

        // 浅薄荷绿（调参日志 winner=#529E2A、上屏 #A6E2AA 的怪象即此）。

        val candidates = ranked.map { bucketColor(it) to buckets[it] }

        val familyFallback = pickCoreInkByHueFamily(
            candidates = candidates,
            bgColor = bgColor,
            dominantColor = bucketColor(dominant),
            debugLog = inkDebugLog
        )

        val resolvedInk = if (coreInk == null) {
            // 色相族回退（2026-11-20）：字身填充在压缩/渐变截图里会摊成几十个小桶，
            // 每个都过不了单桶门槛（红橙字灰斑底：红族 1712 票，最大单桶仅 14 票）。
            // 族内票数求和后重新竞争，见 [pickCoreInkByHueFamily]。
            familyFallback
                ?: resolveWhiteOutlineSuspicion(ranked, dominant, buckets, bgColor)?.let { bucketColor(it) }
                ?: resolveColouredInkSuspicion(ranked, dominant, buckets, bgColor)?.let { bucketColor(it) }
                ?: bucketColor(dominant)
        } else {
            // 色相族争议守卫（2026-11-22，见 [resolveCoreInkFamilyDispute]）：单桶胜者
            // 所在族只是画面杂色的小族、而另一族票数远超它时，采纳族回退的代表色。
            resolveCoreInkFamilyDispute(
                singleWinner = coreInk,
                familyWinner = familyFallback,
                candidates = candidates,
                debugLog = inkDebugLog
            )
        }

        inkDebugLog?.invoke(
                "resolved=#%06X core=%s family=%s dominant=#%06X".format(
                    resolvedInk and 0xFFFFFF,
                    coreInk?.let { "%06X".format(it and 0xFFFFFF) } ?: "null",
                    familyFallback?.let { "%06X".format(it and 0xFFFFFF) } ?: "null",
                    bucketColor(dominant) and 0xFFFFFF
                )
            )

        return InkSampling(

            color = resolvedInk,

            inkPixels = total,

            nearWhitePixels = nearWhite,

            nearBlackPixels = nearBlack,

            topBuckets = ranked.take(3).map { it to buckets[it] }

        )

    }

    /**

     * 字身核心色（纯函数，2026-11-19）：在彩色候选桶（色度 ≥ [CORE_INK_MIN_CHROMA]、

     * 像素数 ≥ max([CORE_INK_MIN_COUNT], 总墨量 × [CORE_INK_MIN_RATIO])）里取

     * **离背景最远**的那桶；没有彩色候选返回 null（调用方回退众数，黑字行为不变）。

     */

    internal fun pickCoreInkColor(

        candidates: List<Pair<Int, Int>>,

        bgColor: Int,

        /** 调参诊断（可空）：qualified 候选与落选原因（仅测试 harness 使用）。 */

debugLog: ((String) -> Unit)? = null,

        /** 主导墨色（众数桶颜色）：字身候选的距离下限基准（见 CORE_INK_DOMINANT_DIST_RATIO）。 */
        dominantColor: Int = 0xFFFFFFFF.toInt(),

        /**
         * 色相族 → 族内总票数（2026-11-20 新增）：[族票数] 闸用。
         * 由 [hueFamilyVotes] 从同一份 candidates 算出；空 map = 不启用该闸（老测试直调）。
         */
        familyVotes: Map<Int, Int> = emptyMap(),

        /**
         * 「背景同色相」强族的代表色列表（2026-11-20 新增）：[光晕混色] 闸用。
         * 这些族票数达标、但被「与背景同色相」判成背景花纹 —— 候选贴在
         * 众数 ↔ 这些代表色的混色线段上时，是描边/光晕的过渡色不是字身。
         */
        sameHueBackgroundReps: List<Int> = emptyList()
    ): Int? {

        val total = candidates.sumOf { it.second }

        if (total <= 0) return null

        val minimumCount = maxOf(CORE_INK_MIN_COUNT, (total * CORE_INK_MIN_RATIO).toInt())

        // 两步筛选（2026-11-19）：

        // 1. **混色淘汰**：白边↔字身、底色↔字身的抗锯齿混色必然位于色空间

        //    「背景 → 填充」的连线上，到背景的距离 ≤ 最远彩桶 × [CORE_INK_MAX_DIST_RATIO]

        //    （黄底绿字案例：混色桶 253 票、色度反而最高，但距离只有填充的 40%）。

        // 2. **加权选择**： qualified 里取 距离 × 票数^0.5 最高者 —— 纯距离会被

        //    画面杂色（远处小噪声桶）劫持，纯票数会被白边/光晕抢占（青字案例）。

        val qualified = candidates.mapNotNull { (color, count) ->

            if (count < minimumCount) return@mapNotNull null

            if (colorChroma(color) < CORE_INK_MIN_CHROMA) return@mapNotNull null

            color to Pair(count, rgbDistance(color, bgColor))

        }

        val maxDistance = qualified.maxOfOrNull { it.second.second } ?: return null
        // 主导墨色的离背景距离：字身候选的距离下限基准（2026-11-19 第九轮）。
        // 纯白字 + 暗爆炸泡：蓝色尖刺噪声桶的距离只有白字本身的 ~35% → 排除；
        // 光晕字的填充紫达到白边距离的 ~55% → 保留。
        val dominantDistance = rgbDistance(dominantColor, bgColor)
        val dominantFloor = dominantDistance * CORE_INK_DOMINANT_DIST_RATIO
        // 背景同色相否决的预计算（2026-11-20，与族回退路线同口径）：
        // white-on-darkred 现场（白字 + 暗红花纹泡）里，唯一的远距候选是粉色光晕桶
        // #CE568E（13 票）——它比背景远得多，混色淘汰/主导距离/同亮度全都拦不住；
        // 它与背景同在红相（±25°），是背景花纹/光晕的提亮像素不是字身。
        val bgChroma = colorChroma(bgColor)
        val bgHue = hueDegrees(bgColor)

        var best: Int? = null

        var bestScore = -1f

        qualified.forEach { (color, meta) ->

            val (count, distance) = meta

            // 三信号加权（2026-11-19 第七轮）：距离（混色贴背景）× 色度（灰边/白边
            // 无色度）× 票数（噪点桶票少）。
            val score = (distance * (colorChroma(color) / 100f) *
                Math.pow(count.toDouble(), CORE_INK_COUNT_WEIGHT.toDouble())).toFloat()

            debugLog?.invoke(

                "  cand=#%06X count=%d dist=%.0f score=%.0f %s".format(

                    color and 0xFFFFFF, count, distance, score,

                    if (distance < maxDistance * CORE_INK_MAX_DIST_RATIO) "[混色淘汰]" else ""

                )

            )

            if (distance < maxDistance * CORE_INK_MAX_DIST_RATIO) return@forEach
            if (distance < dominantFloor) return@forEach

            // 同上的亮度距离过滤：与背景几乎同亮度的候选是背景本体不是字身。

            if (abs(relativeLuminance(color) - relativeLuminance(bgColor)) < FILL_MIN_LUMA_DELTA) return@forEach
            // [背景同色相]（2026-11-20，与族回退同口径）：候选与有色度的背景同在
            // ±25° 色相带里时，它是背景的花纹/光晕被提亮的像素，不是字身填充。
            //
            // ⚠️ 已知盲区（用户 2026-11-20 指出）：「字身与背景同色相 + 白边」的合法
            // 形态（暗红泡上的亮红字描白边）会被这条否决挡掉 → 回退众数（白边色，
            // 可读但不是真实填充）。族回退路线同样挡它。要区分「同色相填充」与
            // 「同色相背景花纹」需要空间证据（填充聚在字形笔画内、花纹铺满内容框），
            // 现有桶统计分不开 —— 等真机案例进 colorcases 再定逃生门。
            val candidateHue = hueDegrees(color)
            if (bgChroma >= HUE_FAMILY_BG_MIN_CHROMA && bgHue >= 0f &&
                candidateHue >= 0f &&
                hueDistance(candidateHue, bgHue) <= HUE_FAMILY_BG_MAX_DELTA_DEG
            ) {
                debugLog?.invoke(
                    "  cand=#%06X count=%d [背景同色相]".format(color and 0xFFFFFF, count)
                )
                return@forEach
            }
            // [族票弱]（2026-11-20）：候选所在色相族的总票数没到族门槛 = 画面杂物
            // （紫发/贴纸/邻泡边角越进内容框的几个像素），不是字身。真字身哪怕单桶
            // 只有十几票（紫光晕案例填充 14 票），所在族也有上千票。
            val familyMin = maxOf(CORE_INK_MIN_COUNT, (total * CORE_INK_MIN_FAMILY_RATIO).toInt())
            val candidateFamilyVotes = if (candidateHue >= 0f) {
                familyVotes[(candidateHue / HUE_FAMILY_WIDTH_DEG).toInt()] ?: 0
            } else {
                0
            }
            if (familyVotes.isNotEmpty() && candidateFamilyVotes < familyMin) {
                debugLog?.invoke(
                    "  cand=#%06X count=%d [族票弱 fam=%d votes=%d min=%d]".format(
                        color and 0xFFFFFF, count,
                        (candidateHue / HUE_FAMILY_WIDTH_DEG).toInt(), candidateFamilyVotes, familyMin
                    )
                )
                return@forEach
            }
            // [光晕混色]（2026-11-20）：候选贴在「众数 ↔ 背景同色相强色」的混色线段上
            // = 白描边/白字身与背景花纹之间的过渡色（white-on-darkred：粉 #CE568E
            // 距「白 ↔ #C20821」线段仅 ~31）。它比背景远、色度也不低，混色淘汰
            // （对背景）拦不住，但对「众数 ↔ 背景强色」的线段量就现形了。
            if (sameHueBackgroundReps.any { rep ->
                    distanceToSegment(color, dominantColor, rep) <= CORE_INK_GLOW_MIX_MAX_DIST
                }
            ) {
                debugLog?.invoke(
                    "  cand=#%06X count=%d [光晕混色]".format(color and 0xFFFFFF, count)
                )
                return@forEach
            }

            if (score > bestScore) {

                best = color

                bestScore = score

            }

        }

        return best

    }

    /**
     * 字身核心色·色相族回退（2026-11-20，纯函数）：
     * 把彩色桶按色相每 [HUE_FAMILY_WIDTH_DEG] 度分族，**族内票数求和**后再过
     * max([CORE_INK_MIN_COUNT], 总墨量 × [CORE_INK_MIN_RATIO]) 的门槛。
     *
     * 为什么需要它：字身填充在真机截图里常被 JPEG 噪声/渐变/抗锯齿摊成几十个量化桶，
     * 单桶票数全部低于门槛（红橙字灰斑底：红族 1712 票、最大单桶仅 14 票；
     * 白描边反而占满众数位）。逐个桶门槛永远选不出它，按族求和就能浮上来。
     *
     * 族代表色 = 族内色度 ≥ [HUE_FAMILY_CORE_CHROMA_RATIO] × 族内最大色度的成员
     * 按票数加权平均 —— 取「填充核心」，不把白边↔字身、底色↔字身的混色平均进来
     * （否则红橙 #C83A00 会被拉成灰粉 #B76D55）。
     *
     * 否决项（与单桶路线同口径 + 一条新否决）：
     * - 族代表无彩度 / 与背景亮度几乎相同（背景本体）；
     * - 族代表到背景的距离 < 主导墨色距离 × [CORE_INK_DOMINANT_DIST_RATIO]；
     * - **族色相 ≈ 背景色相且背景本身有色度** → 这是背景的明暗/光照梯度，不是字身色。
     *   纯白字 + 深蓝爆炸泡的「蓝色尖刺噪声」正是深蓝底被提亮的噪声，靠这条挡住，
     *   所以族回退不会把白字染成蓝紫。
     *
     * 未设「混色淘汰」比例：族代表已由最饱和成员构成，再按最远距离比例淘汰会把
     * 「字身比白描边暗得多」的红橙字一起淘汰（红橙 dist 137 vs 白边 306）。
     */
    internal fun pickCoreInkByHueFamily(
        candidates: List<Pair<Int, Int>>,
        bgColor: Int,
        dominantColor: Int,
        debugLog: ((String) -> Unit)? = null
    ): Int? {
        val total = candidates.sumOf { it.second }
        if (total <= 0) return null
        // 族门槛（2026-11-20 从 0.3% 收紧到 [CORE_INK_MIN_FAMILY_RATIO] = 2%）：
        // white-on-darkred 现场（白字 + 暗红花纹泡，松内容框）里，画面杂物
        // （紫发/贴纸越进内容框的像素）凑出 22 票的小族也能过 0.3% 的旧门槛，
        // 把白字顶成紫灰。真填充族（9 个案例）都占总墨量 40% 以上，2% 不伤它们。
        val minimumVotes = maxOf(CORE_INK_MIN_COUNT, (total * CORE_INK_MIN_FAMILY_RATIO).toInt())

        val families = HashMap<Int, MutableList<Pair<Int, Int>>>()
        candidates.forEach { (color, count) ->
            if (colorChroma(color) < CORE_INK_MIN_CHROMA) return@forEach
            val hue = hueDegrees(color)
            if (hue < 0f) return@forEach
            families.getOrPut((hue / HUE_FAMILY_WIDTH_DEG).toInt()) { mutableListOf() }
                .add(color to count)
        }
        if (families.isEmpty()) return null

        val dominantDistance = rgbDistance(dominantColor, bgColor)
        val bgChroma = colorChroma(bgColor)
        val bgHue = hueDegrees(bgColor)

        var best: Int? = null
        var bestScore = -1f

        families.forEach { (family, members) ->
            val votes = members.sumOf { it.second }
            if (votes < minimumVotes) return@forEach

            val representative = familyRepresentative(members)
            val chroma = colorChroma(representative)
            val distance = rgbDistance(representative, bgColor)
            val score = distance * (chroma / 100f) *
                Math.pow(votes.toDouble(), CORE_INK_COUNT_WEIGHT.toDouble()).toFloat()

            val rejection = when {
                chroma < CORE_INK_MIN_CHROMA -> "[无色度]"
                bgChroma >= HUE_FAMILY_BG_MIN_CHROMA && bgHue >= 0f &&
                    hueDistance(hueDegrees(representative), bgHue) <= HUE_FAMILY_BG_MAX_DELTA_DEG ->
                    "[背景同色相]"
                abs(relativeLuminance(representative) - relativeLuminance(bgColor)) < FILL_MIN_LUMA_DELTA ->
                    "[背景同亮度]"
                distance < dominantDistance * CORE_INK_DOMINANT_DIST_RATIO -> "[主导距离]"
                else -> ""
            }

            debugLog?.invoke(
                "  fam=%d votes=%d rep=#%06X chroma=%d dist=%.0f score=%.0f %s".format(
                    family, votes, representative and 0xFFFFFF, chroma, distance, score, rejection
                )
            )

            if (rejection.isNotEmpty()) return@forEach
            if (score > bestScore) {
                best = representative
                bestScore = score
            }
        }

        return best

    }

    /**
     * 色相族争议守卫（2026-11-22，纯函数）：单桶路线已有胜者、但它的色相族只是
     * **画面杂色的小族**，而另一族票数远超它时，采纳族回退的代表色。
     *
     * 现场驱动（红字 + 白粉渐变泡，内容框松出泡外）：环底色被内部复核换成泡内
     * 粉白后，墨迹里除红字身外还混着泡外暗景 —— 蓝灰杂物桶 #668AAE 以 21 票
     * 通过单桶门槛成为 coreInk（它的 30° 族边界恰好把蓝色系拆成 fam6/fam7 两半），
     * 而红字身族有 1242 票。守卫把胜者 ±1 相邻族的票数并起来对比「其他最强族」：
     * 对方 ≥ 总墨量 [CORE_INK_FAMILY_DISPUTE_TOTAL_RATIO] 且 ≥ 胜者族票数的
     * [CORE_INK_FAMILY_DISPUTE_VOTE_RATIO] 倍 → 胜者是杂色，改用族回退代表色
     * （该路线自带全部否决闸）。既有案例里两条路线同色或族回退被否决，不受影响。
     */

    internal fun resolveCoreInkFamilyDispute(

        singleWinner: Int,

        familyWinner: Int?,

        candidates: List<Pair<Int, Int>>,

        debugLog: ((String) -> Unit)? = null

    ): Int {

        if (familyWinner == null) return singleWinner

        if (rgbDistance(singleWinner, familyWinner) < CORE_INK_FAMILY_DISPUTE_MIN_DISTANCE) return singleWinner

        val total = candidates.sumOf { it.second }

        if (total <= 0) return singleWinner

        val winnerHue = hueDegrees(singleWinner)

        if (winnerHue < 0f) return singleWinner

        val winnerFamily = (winnerHue / HUE_FAMILY_WIDTH_DEG).toInt()

        val votes = hueFamilyVotes(candidates)

        var winnerVotes = 0

        var otherMax = 0

        var otherFamily = -1

        votes.forEach { (family, count) ->

            val offset = Math.abs(family - winnerFamily)

            val circular = minOf(offset, HUE_FAMILY_COUNT - offset)

            if (circular <= 1) {

                winnerVotes += count

            } else if (count > otherMax) {

                otherMax = count

                otherFamily = family

            }

        }

        val contested = otherMax >= total * CORE_INK_FAMILY_DISPUTE_TOTAL_RATIO &&
            otherMax >= winnerVotes * CORE_INK_FAMILY_DISPUTE_VOTE_RATIO

        debugLog?.invoke(

            "dispute single_fam=%d votes=%d other_fam=%d votes=%d total=%d -> %s".format(

                winnerFamily, winnerVotes, otherFamily, otherMax, total,

                if (contested) "family" else "single"

            )

        )

        return if (contested) familyWinner else singleWinner

    }

    /** 族代表色：族内最饱和的一批成员按票数加权平均（见 [pickCoreInkByHueFamily]）。 */
    private fun familyRepresentative(members: List<Pair<Int, Int>>): Int {
        val maxChroma = members.maxOf { colorChroma(it.first) }
        val core = members.filter {
            colorChroma(it.first) >= maxChroma * HUE_FAMILY_CORE_CHROMA_RATIO
        }
        val votes = core.sumOf { it.second }
        if (votes <= 0) return members.maxByOrNull { colorChroma(it.first) }?.first ?: 0

        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        core.forEach { (color, count) ->
            sumR += ((color shr 16) and 0xFF) * count
            sumG += ((color shr 8) and 0xFF) * count
            sumB += (color and 0xFF) * count
        }
        return packRgb((sumR / votes).toInt(), (sumG / votes).toInt(), (sumB / votes).toInt())

    }

    /** 色相（度，0..360）：无彩度颜色返回 -1。 */
    internal fun hueDegrees(color: Int): Float {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        val delta = mx - mn
        if (delta == 0) return -1f
        val hue = when (mx) {
            r -> 60f * (((g - b).toFloat() / delta) % 6f)
            g -> 60f * (((b - r).toFloat() / delta) + 2f)
            else -> 60f * (((r - g).toFloat() / delta) + 4f)
        }
        return if (hue < 0f) hue + 360f else hue

    }

    /** 两个色相之间的最短夹角（度）。 */
    private fun hueDistance(first: Float, second: Float): Float {
        val diff = abs(first - second) % 360f
        return if (diff > 180f) 360f - diff else diff

    }

    /**
     * 色相族 → 族内总票数（2026-11-20）：与 [pickCoreInkByHueFamily] 同一套分组口径
     * （只统计色度 ≥ [CORE_INK_MIN_CHROMA] 的彩色桶）。给单桶路线的「族票弱」闸用。
     */
    internal fun hueFamilyVotes(candidates: List<Pair<Int, Int>>): Map<Int, Int> {
        val map = HashMap<Int, Int>()
        candidates.forEach { (color, count) ->
            if (colorChroma(color) < CORE_INK_MIN_CHROMA) return@forEach
            val hue = hueDegrees(color)
            if (hue < 0f) return@forEach
            val key = (hue / HUE_FAMILY_WIDTH_DEG).toInt()
            map[key] = (map[key] ?: 0) + count
        }
        return map
    }

    /**
     * 「背景同色相」强族的代表色列表（2026-11-20）：族票数达标、但代表色与有色度
     * 的背景同色相（±25°）而被判成背景花纹的那些族。它们的代表色参与
     * 「光晕混色」闸（候选贴在 众数 ↔ 这些代表 的混色线段上 = 过渡色不是字身）。
     */
    internal fun strongSameHueBackgroundReps(
        candidates: List<Pair<Int, Int>>,
        bgColor: Int,
        dominantColor: Int
    ): List<Int> {
        val total = candidates.sumOf { it.second }
        if (total <= 0) return emptyList()
        val bgChroma = colorChroma(bgColor)
        val bgHue = hueDegrees(bgColor)
        if (bgChroma < HUE_FAMILY_BG_MIN_CHROMA || bgHue < 0f) return emptyList()
        val minimumVotes = maxOf(CORE_INK_MIN_COUNT, (total * CORE_INK_MIN_RATIO).toInt())
        val families = HashMap<Int, MutableList<Pair<Int, Int>>>()
        candidates.forEach { (color, count) ->
            if (colorChroma(color) < CORE_INK_MIN_CHROMA) return@forEach
            val hue = hueDegrees(color)
            if (hue < 0f) return@forEach
            families.getOrPut((hue / HUE_FAMILY_WIDTH_DEG).toInt()) { mutableListOf() }
                .add(color to count)
        }
        return families.mapNotNull { (_, members) ->
            val votes = members.sumOf { it.second }
            if (votes < minimumVotes) return@mapNotNull null
            val representative = familyRepresentative(members)
            val repHue = hueDegrees(representative)
            if (repHue < 0f) return@mapNotNull null
            if (hueDistance(repHue, bgHue) > HUE_FAMILY_BG_MAX_DELTA_DEG) return@mapNotNull null
            representative
        }
    }

    /** RGB 点到线段 [first]↔[second] 的最短距离（欧氏）。 */
    private fun distanceToSegment(point: Int, first: Int, second: Int): Float {
        val px = (point shr 16) and 0xFF
        val pg = (point shr 8) and 0xFF
        val pb = point and 0xFF
        val ax = (first shr 16) and 0xFF
        val ay = (first shr 8) and 0xFF
        val ab = first and 0xFF
        val bx = (second shr 16) and 0xFF
        val by = (second shr 8) and 0xFF
        val bb = second and 0xFF
        val dx = bx - ax
        val dy = by - ay
        val dz = bb - ab
        val lenSq = dx * dx + dy * dy + dz * dz
        val wx = px - ax
        val wy = pg - ay
        val wz = pb - ab
        val t = if (lenSq <= 0f) 0f else ((wx * dx + wy * dy + wz * dz).toFloat() / lenSq).coerceIn(0f, 1f)
        val cx = ax + dx * t
        val cy = ay + dy * t
        val cz = ab + dz * t
        val rx = px - cx
        val ry = pg - cy
        val rz = pb - cz
        return sqrt((rx * rx + ry * ry + rz * rz).toFloat())
    }

    /**

     * 原文本身有没有描边（2026-09-30 用户要求「原文有的时候，也需要黑边白边」）。

     *

     * 判据：在「离背景足够远」的像素里，近白/近黑占多大比例。

     * - 纯深色字：一个近白像素都没有 → 判无描边；

     * - 深色字 + 白描边：白边环本身就是一大批近白像素 → 判有描边；

     * - **白字** / **黑字**：近白/近黑占比也很高，但那是字身不是描边 ——

     *   用「文字色本身是不是近白/近黑」把它们排除掉（否则纯白字会被当成「有白边」）。

     * - 黑字 + 白描边、白字 + 黑描边：另一侧的占比照样能命中，所以两种组合都能识别。

     */

    internal fun originalHadOutline(sampling: InkSampling, textColor: Int): Boolean {

        if (sampling.inkPixels < MIN_INK_SAMPLES) return false

        val ratio = { count: Int -> count.toFloat() / sampling.inkPixels.toFloat() }

        val textIsNearWhite = isNearWhitePixel(

            (textColor shr 16) and 0xFF,

            (textColor shr 8) and 0xFF,

            textColor and 0xFF

        )

        val textIsNearBlack = isNearBlackPixel(

            (textColor shr 16) and 0xFF,

            (textColor shr 8) and 0xFF,

            textColor and 0xFF

        )

        val whiteOutline = !textIsNearWhite &&

            ratio(sampling.nearWhitePixels) >= OUTLINE_MIN_RATIO

        val blackOutline = !textIsNearBlack &&

            ratio(sampling.nearBlackPixels) >= OUTLINE_MIN_RATIO

        return whiteOutline || blackOutline

    }

    /** 近白：无彩且每个通道都够亮（与 [WHITE_OUTLINE_MAX_CHROMA]/[NEAR_WHITE_MIN_CHANNEL] 同口径）。 */

    internal fun isNearWhitePixel(r: Int, g: Int, b: Int): Boolean {

        return minOf(r, g, b) >= NEAR_WHITE_MIN_CHANNEL && maxOf(r, g, b) - minOf(r, g, b) < WHITE_OUTLINE_MAX_CHROMA

    }

    /**

     * 近黑：够暗**且无彩**。用「无彩」把深蓝/深红这类**彩色深字**排除掉

     * ——否则深蓝字（#163E6E，max 通道 110）会被误认成黑描边。

     */

    internal fun isNearBlackPixel(r: Int, g: Int, b: Int): Boolean {

        return maxOf(r, g, b) <= NEAR_BLACK_MAX_CHANNEL &&

            maxOf(r, g, b) - minOf(r, g, b) < BLACK_OUTLINE_MAX_CHROMA

    }

    private fun bucketColor(bucket: Int): Int {

        val cr = ((bucket shr 12) and 63) * QUANT_STEP + QUANT_STEP / 2

        val cg = ((bucket shr 6) and 63) * QUANT_STEP + QUANT_STEP / 2

        val cb = (bucket and 63) * QUANT_STEP + QUANT_STEP / 2

        return packRgb(cr, cg, cb)

    }

    /** 手工打包 RGB（等价 `Color.rgb`，alpha=255）：采样/规则函数要能在 JVM 单测里跑。 */

    private fun packRgb(r: Int, g: Int, b: Int): Int {

        return (0xFF shl 24) or

            (r.coerceIn(0, 255) shl 16) or

            (g.coerceIn(0, 255) shl 8) or

            b.coerceIn(0, 255)

    }

    /**

     * 墨色采样步长（像素）。

     *

     * 目标：框内采样点数量 ≈ [MAX_INK_SAMPLES]，不为大框做无意义的逐像素扫描，也不能

     * 像历史实现那样为了「不超过上限」把实际采样数压到上限的几十分之一。

     * 步长 = ceil(sqrt(面积 / 上限))；积小于上限的小框仍返回 1（逐像素）。

     */

    internal fun inkSampleStep(width: Int, height: Int): Int {

        val area = width.toLong().coerceAtLeast(1L) * height.toLong().coerceAtLeast(1L)

        if (area <= MAX_INK_SAMPLES) return 1

        return ceil(sqrt(area.toDouble() / MAX_INK_SAMPLES)).toInt().coerceAtLeast(1)

    }

    /**

     * 外圈采样步长（每 N 个环像素取 1 个）。

     *

     * 环像素超过 [MAX_BG_SAMPLES] 时**均匀抽样**，而不是「先到先得、后面的全丢」——

     * 后者在大框上只采到上边一条边，底色会偏向上边框/相邻画面。

     */

    internal fun ringSampleStride(ringSize: Int): Int {

        if (ringSize <= MAX_BG_SAMPLES) return 1

        return ((ringSize + MAX_BG_SAMPLES - 1) / MAX_BG_SAMPLES).coerceAtLeast(1)

    }

    /** `(r,g,b)` → 量化桶下标；值域恒在 `0 until INK_BUCKET_COUNT` 内（由单测锁定）。 */

    internal fun inkBucketIndex(r: Int, g: Int, b: Int): Int {

        val qr = (r / QUANT_STEP).coerceIn(0, 63)

        val qg = (g / QUANT_STEP).coerceIn(0, 63)

        val qb = (b / QUANT_STEP).coerceIn(0, 63)

        return (qr shl 12) or (qg shl 6) or qb

    }

    private fun fallbackInk(bgColor: Int): Int {

        return if (luma(bgColor) >= LUMA_SPLIT) DARK_TEXT else LIGHT_TEXT

    }

    /**

     * 白描边守卫（对齐参考项目 `resolveWhiteOutlineSuspicion`）：

     * 主导桶「无彩（chroma < 20）且近白（min 通道 >= 200）」时，找彩色笔画候选

     * —— 色度 >= 40、与背景 RGB 距离 >= 60、像素数 >= max(64, 全部墨色像素的 0.5%)

     * 且 >= 主导桶的 4% —— 找到就让位给色度最高者。没有就维持主导桶。

     */

    private fun resolveWhiteOutlineSuspicion(

        ranked: List<Int>,

        dominant: Int,

        buckets: IntArray,

        bgColor: Int

    ): Int? {

        val dominantColor = bucketColor(dominant)

        if (minChannel(dominantColor) < NEAR_WHITE_MIN_CHANNEL) return null

        if (colorChroma(dominantColor) >= WHITE_OUTLINE_MAX_CHROMA) return null

        val totalInk = ranked.sumOf { buckets[it] }

        val minimumByInk = maxOf(STROKE_GUARD_MIN_BUCKET_COUNT, (totalInk * STROKE_GUARD_TOTAL_INK_RATIO).toInt())

        val minimumByTop = (buckets[dominant] * STROKE_GUARD_TOP_COUNT_RATIO).toInt()

        var best: Int? = null

        ranked.forEach { bucket ->

            if (bucket == dominant) return@forEach

            if (buckets[bucket] < minimumByInk || buckets[bucket] < minimumByTop) return@forEach

            val color = bucketColor(bucket)

            if (colorChroma(color) < STROKE_GUARD_COLOURED_CHROMA) return@forEach

            if (rgbDistance(color, bgColor) < STROKE_GUARD_MIN_BG_DISTANCE) return@forEach

            // 亮度距离过滤（2026-11-19 第六轮）：候选与背景亮度几乎相同 = 那只是

            // 「泡内更多背景」，不是字身填充 —— 真机案例：纯白字 + 暗色爆炸泡，

            // 暗紫色的泡内像素被当成字身填充，白字被渲成背景色 + 白边。

            if (abs(relativeLuminance(color) - relativeLuminance(bgColor)) < FILL_MIN_LUMA_DELTA) return@forEach

            val current = best?.let { bucketColor(it) }

            val better = current == null ||

                colorChroma(color) > colorChroma(current) ||

                (colorChroma(color) == colorChroma(current) && buckets[bucket] > buckets[best!!])

            if (better) best = bucket

        }

        return best

    }

    /**

     * 彩色字让位守卫（2026-11-19，与 [resolveWhiteOutlineSuspicion] 同思路）：

     *

     * 主导墨色桶是**中性色**（黑/灰/白，色度 < 40）而桶里另有「彩色 + 离背景够远 +

     * 样本够多」的桶时，让位给彩色桶。真机案例：旁白发光字（紫字 + 亮紫光晕）的

     * 外圈采样把「光晕亮色」当成了背景，字行间露出的深色画面像素成了墨色主导桶，

     * 紫色字被渲染成黑字。

     *

     * 为什么要「聚合」不逐桶卡门槛：光晕/渐变字的彩色像素分散在多个量化桶里，

     * 单桶计数经常不到主导桶的零头，逐桶卡比例会把真正的字身色全部筛掉。这里

     * 把所有达标的彩色桶一起看，按「像素数 × 色度」选赢家（又大又艳者优先）。

     *

     * 黑字白泡不受影响：黑字场景里根本没有达标的彩色桶（抗锯齿灰边色度不足）。

     */

    internal fun resolveColouredInkSuspicion(

        ranked: List<Int>,

        dominant: Int,

        buckets: IntArray,

        bgColor: Int

    ): Int? {

        val dominantColor = bucketColor(dominant)

        // 主导桶本身已是彩色：不存在「被中性色抢走」的问题。

        if (colorChroma(dominantColor) >= STROKE_GUARD_COLOURED_CHROMA) return null

        val totalInk = ranked.sumOf { buckets[it] }

        if (totalInk <= 0) return null

        val dominantCount = buckets[dominant]

        val minimumCount = maxOf(

            COLOURED_GUARD_MIN_BUCKET_COUNT,

            (totalInk * COLOURED_GUARD_TOTAL_INK_RATIO).toInt(),

            (dominantCount * COLOURED_GUARD_DOMINANT_RATIO).toInt()

        )

        var best: Int? = null

        var bestScore = 0f

        ranked.forEach { bucket ->

            if (bucket == dominant) return@forEach

            if (buckets[bucket] < minimumCount) return@forEach

            val color = bucketColor(bucket)

            if (colorChroma(color) < STROKE_GUARD_COLOURED_CHROMA) return@forEach

            if (rgbDistance(color, bgColor) < STROKE_GUARD_MIN_BG_DISTANCE) return@forEach

            val score = buckets[bucket] * colorChroma(color).toFloat()

            if (best == null || score > bestScore) {

                best = bucket

                bestScore = score

            }

        }

        return best

    }

    /**

     * 保留原墨色的判据（对齐参考项目 `chooseReadableTextColors`）：

     * 对比度 >= 4.5 **或** 彩色（色度 >= 40）→ 直接用原墨色；

     * 否则按对比度在黑/白里选（彩色字即便与背景亮度接近也保留原色，可读性交给描边）。

     */

    internal fun chooseReadableTextColor(ink: Int, background: Int): Int {

        if (contrastRatio(ink, background) >= MIN_CONTRAST_RATIO || colorChroma(ink) >= COLOURED_CHROMA) {

            return ink

        }

        val blackContrast = contrastRatio(0xFF000000.toInt(), background)

        val whiteContrast = contrastRatio(0xFFFFFFFF.toInt(), background)

        return if (blackContrast >= whiteContrast) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()

    }

    /** 色度 = max 通道 - min 通道（参考项目 `colorChroma`）。 */

    internal fun colorChroma(color: Int): Int = maxChannel(color) - minChannel(color)

    private fun maxChannel(color: Int): Int {

        return maxOf((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF)

    }

    private fun minChannel(color: Int): Int {

        return minOf((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF)

    }

    private fun rgbDistance(first: Int, second: Int): Float {

        val dr = ((first shr 16) and 0xFF) - ((second shr 16) and 0xFF)

        val dg = ((first shr 8) and 0xFF) - ((second shr 8) and 0xFF)

        val db = (first and 0xFF) - (second and 0xFF)

        return sqrt((dr * dr + dg * dg + db * db).toFloat())

    }

    private fun relativeLuminance(color: Int): Float {

        val r = channelLinear((color shr 16) and 0xFF)

        val g = channelLinear((color shr 8) and 0xFF)

        val b = channelLinear(color and 0xFF)

        return 0.2126f * r + 0.7152f * g + 0.0722f * b

    }

    private fun channelLinear(channel: Int): Float {

        val value = channel / 255f

        return if (value <= 0.04045f) {

            value / 12.92f

        } else {

            java.lang.Math.pow((value + 0.055f) / 1.055f.toDouble(), 2.4).toFloat()

        }

    }

    private fun contrastRatio(first: Int, second: Int): Float {

        val high = maxOf(relativeLuminance(first), relativeLuminance(second))

        val low = minOf(relativeLuminance(first), relativeLuminance(second))

        return (high + 0.05f) / (low + 0.05f)

    }

    private fun luma(color: Int): Int {

        return ((299 * ((color shr 16) and 0xFF)) +

            (587 * ((color shr 8) and 0xFF)) +

            (114 * (color and 0xFF))) / 1000

    }

    private fun fallbackColors(): BubbleColors {

        return BubbleColors(textColor = DEFAULT_TEXT, strokeColor = DEFAULT_STROKE, bgColor = 0xFFFFFFFF.toInt())

    }

    private companion object {

        const val RING_RATIO = 0.08f

        const val MAX_BG_SAMPLES = 8192

        const val MIN_BG_SAMPLES = 16

        /**

         * 容器边带采样上限：2048 足够求众数底色，又比文字框环的 8192 便宜 ——

         * solid 气泡走边带时**替代**原环采样，总耗时反而更低。

         */

        const val MAX_BAND_SAMPLES = 2048

        /** 实底气泡的容器边带：容器框先内缩 8%+8px，避开气泡描边。 */

        const val BAND_INSET_RATIO = 0.08f

        const val MIN_BAND_INSET_PX = 8

        /** 文字框外扩 2px 再排除，避开抗锯齿笔画。 */

        const val BAND_TEXT_PAD_PX = 2

        /** 边带可用面积下限：文字框几乎填满容器时直接回退文字框环。 */

        const val MIN_BAND_AREA_PX = 64L

        /** 容器框最短边下限：太小不值得走容器边带。 */

        const val MIN_BAND_REGION_PX = 24

        /** 背景主导色桶数：4bit/通道 → 16³（见 [sampleBackgroundMedian] 的众数桶口径）。 */

        const val BG_BUCKET_COUNT = 16 * 16 * 16

        // 内部底色复核（2026-11-22，见 [sampleInteriorBackground]）三道闸：

        /**
         * 环底色「出现在文字背后」的占比下限：高于它 = 环可信（既有全部案例都远超，
         * 真底色在字行间随处可见）；低于它 = 环采到的是气泡外的画面色，考虑换内部众数色。
         */
        const val INTERIOR_RING_SHARE_MIN = 0.30f

        /**
         * 内部众数色的一致率下限：内部本身要是一条**成规模的平底色**才够格当底色。
         * 全部 17 档真机标定：该换的两档粉泡内部众数 0.47/0.33；必须挡住的
         * 「白字占满内部」假底色只有 0.13~0.20（white-on-darkred / purple-glow /
         * magenta-neon），0.30 落在判别空档里。
         */
        const val INTERIOR_MIN_MODE_COVERAGE = 0.30f

        /**
         * 内部众数色与环底色的最小距离：两者几乎相同时换与不换无意义（也说明环没采错）；
         * 只在环色与内部色**严重背离**（黑画面 vs 白气泡）时才动底色。
         */
        const val INTERIOR_SWITCH_MIN_DISTANCE = 60f

        const val MAX_INK_SAMPLES = 8192

        const val MIN_INK_SAMPLES = 8

        const val INK_DISTANCE_THRESHOLD = 42f

        const val QUANT_STEP = 4

        const val MIN_CONTRAST_RATIO = 4.5f

        const val LUMINANCE_SPLIT = 0.45f

        /**

         * 描边改黑的字身亮度下限（2026-11-19）：只有**近白的字**才配黑边；

         * 彩色字（哪怕很亮，如黄底上的浅绿字）一律白边，与原文排版一致。

         */

        const val STROKE_BLACK_MIN_LUMA = 0.7f

        const val ALPHA_THRESHOLD = 200

        const val LUMA_SPLIT = 128

        const val DEFAULT_TEXT = 0xFF181818.toInt()

        const val DEFAULT_STROKE = 0xFFFFFFFF.toInt()

        // 彩色字保留线 / 白描边守卫（与参考项目同名常量同值）

        const val COLOURED_CHROMA = 40

        const val INK_BACKGROUND_MIN_CONTRAST = 2f

        const val WHITE_OUTLINE_MAX_CHROMA = 20

        const val NEAR_WHITE_MIN_CHANNEL = 200

        const val STROKE_GUARD_MIN_BUCKET_COUNT = 64

        const val STROKE_GUARD_COLOURED_CHROMA = 40

        const val STROKE_GUARD_MIN_BG_DISTANCE = 60f

        const val STROKE_GUARD_TOTAL_INK_RATIO = 0.005

        const val STROKE_GUARD_TOP_COUNT_RATIO = 0.04

        // 彩色字让位守卫（2026-11-19，见 [resolveColouredInkSuspicion]）：

        // 渐变/光晕字的彩色像素分散在多个量化桶，单桶门槛取「绝对 64 + 总墨量 4%」；

        // 相对主导桶的门槛放宽到 12%（主导桶常是字行间的深色画面像素，本身很大）。

        const val COLOURED_GUARD_MIN_BUCKET_COUNT = 64

        const val COLOURED_GUARD_TOTAL_INK_RATIO = 0.04

        const val COLOURED_GUARD_DOMINANT_RATIO = 0.12

        // 字身核心色（2026-11-19，见 [pickCoreInkColor]）：彩色桶至少要有这点像素

        // 才算「真有彩色字身」。门槛刻意低：渐变/光晕字身的彩色像素分散在几十个

        // 量化桶里（真机：绿字桶仅 13/4399、粉字桶 ~20/4783），1% 一级的门槛会

        // 把真字身筛掉；抗锯齿混色/噪点靠「色度 ≥ 30 + 离背景最远」两条挡住。

        const val CORE_INK_MIN_CHROMA = 30

        const val CORE_INK_MIN_COUNT = 12

        const val CORE_INK_MIN_RATIO = 0.003f

        /** 核心色得分里票数的权重指数（见 [pickCoreInkColor] 的注释）。 */

        const val CORE_INK_COUNT_WEIGHT = 0.5

        /**

         * 混色淘汰线：候选彩桶到背景的距离低于「最远彩桶距离」的这个比例时，

         * 视为背景↔填充的抗锯齿混色，不参加字身色竞争（见 [pickCoreInkColor]）。

         */

        const val CORE_INK_MAX_DIST_RATIO = 0.6

        /**
         * 字身候选的距离下限（相对主导墨色距离，2026-11-19 第九轮）：纯白字 +
         * 暗色爆炸泡的蓝色尖刺噪声距离只有白字本身的 ~35%，由此排除；
         * 光晕字的填充紫（≈55%）保留。
         */
        const val CORE_INK_DOMINANT_DIST_RATIO = 0.4

        /**
         * 「族票弱」闸：候选所在色相族的票数下限，相对**总墨量**（2026-11-20）。
         *
         * 真字身哪怕单桶只有十几票（紫光晕案例填充 14 票），所在族也有上千票
         * （压缩把填充摊成几十个桶）；画面杂物（紫发/贴纸边角越进内容框）只有
         * 孤零零一小撮同色像素。取 0.02：全部 9 个案例的合法填充族都在 40% 以上，
         * white-on-darkred 的紫灰杂物族只有 0.8%。
         */
        const val CORE_INK_MIN_FAMILY_RATIO = 0.02f

        /**
         * 「光晕混色」闸：候选到「众数 ↔ 背景同色相强色」混色线段的距离上限
         * （2026-11-20）。white-on-darkred 的粉色光晕桶 #CE568E 到
         * 「白 ↔ #C20821」线段实测 ~31；合法填充离所有这类线段都远（>100）。
         */
        const val CORE_INK_GLOW_MIX_MAX_DIST = 48f

        // 色相族回退（2026-11-20，见 [pickCoreInkByHueFamily]）：单桶票数被噪声摊薄时，
        // 按 30° 色相族求和再判。族代表只取族内色度 ≥ 65% 最大色度的成员，
        // 避免把白边↔字身的混色平均进填充色（红橙会被拉成灰粉）。
        /** 色相族宽度（度）。 */
        const val HUE_FAMILY_WIDTH_DEG = 30f

        /** 族代表色只保留族内色度 ≥ 该比例 × 族内最大色度的成员。 */
        const val HUE_FAMILY_CORE_CHROMA_RATIO = 0.65f

        /** 背景本身「有色度」的门槛：低于它的背景视为中性（灰/白/黑），不启用同色相否决。 */
        const val HUE_FAMILY_BG_MIN_CHROMA = 25

        /** 族色相与背景色相夹角不超过它 → 视为背景明暗梯度，不作字身色。 */
        const val HUE_FAMILY_BG_MAX_DELTA_DEG = 25f

        /** 色相族总数 = 360 / [HUE_FAMILY_WIDTH_DEG]（争议守卫的环形相邻判断用）。 */
        const val HUE_FAMILY_COUNT = 12

        /**
         * 争议守卫：胜者族与挑战族票数比（挑战族 ≥ 胜者族的 3 倍才算「远超」）。
         */
        const val CORE_INK_FAMILY_DISPUTE_VOTE_RATIO = 3

        /**
         * 争议守卫：挑战族占总墨量的比例下限（20%）—— 太小的挑战族不足为凭。
         */
        const val CORE_INK_FAMILY_DISPUTE_TOTAL_RATIO = 0.2f

        /**
         * 争议守卫：单桶胜者与族代表色的最小距离 —— 两者本是同一颜色时不触发。
         */
        const val CORE_INK_FAMILY_DISPUTE_MIN_DISTANCE = 60f

        /**

         * 字身候选与背景的最小亮度差（相对亮度，2026-11-19 第六轮）：亮度几乎

         * 等于背景的候选=「更多背景」而不是填充。真机：纯白字 + 暗色爆炸泡，

         * 暗紫泡内像素（亮度 ≈ 背景）曾被白描边守卫当成字身填充。

         */

        /**
         * 取值依据（2026-11-19 真机两案定标）：紫光晕暗底案例的字身紫 Δ亮度 ≈ 0.099
         * （须保留）；纯白字+暗爆炸泡案例的泡内暗紫 Δ亮度 ≈ 0.066（须排除）。
         * 0.08 落在两者之间。
         */
        /**
         * 取值依据（2026-11-19 真机两案定标）：紫光晕暗底案例的字身紫 Δ亮度 ≈ 0.06
         * （须保留）；纯白字+暗爆炸泡案例的泡内暗紫 Δ亮度 ≈ 0.004（须排除，
         * 另有主导距离下限挡住）。0.05 落在判别空档内。
         */
        const val FILL_MIN_LUMA_DELTA = 0.05f

        /**

         * 判定「原文自带描边」所需的近白/近黑像素占墨迹的最小比例。

         *

         * 取值依据：白描边环的面积 ≈ 字形周长 × 边宽 ≈ 4×字高×边宽，字身面积 ≈ 0.5×字高²

         * —— 边宽取字高的 8%（项目渲染描边比例）时环/字身 ≈ 0.6，即描边像素占墨迹两成以上；

         * 而无描边时该比例是 0。0.15 落在这个巨大空档里，留了抗锯齿/压缩噪声的余量。

         */

        const val OUTLINE_MIN_RATIO = 0.15f

        /** 近黑判据：三通道都不超过它。 */

        const val NEAR_BLACK_MAX_CHANNEL = 64

        /** 近黑判据：三通道极差不超过它（保证是中性黑，不是深彩色）。 */

        const val BLACK_OUTLINE_MAX_CHROMA = 40

        val DARK_TEXT = 0xFF181818.toInt()

        val LIGHT_TEXT = 0xFFE6E2DB.toInt()

    }

}