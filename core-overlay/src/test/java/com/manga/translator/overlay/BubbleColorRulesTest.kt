package com.manga.translator.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 气泡配色规则单测（2026-09-28，对齐 C:\homework\translator `rendering/bubble-colors.js`）。
 *
 * 用户要求「字体颜色尽量和原来一样」：对比度 ≥ 4.5 **或彩色（色度 ≥ 40）** 就保留原墨色，
 * 否则按对比度在黑/白里选。
 */
class BubbleColorRulesTest {

    private val extractor = BubbleColorExtractor()

    @Test
    fun highContrastInkIsKept() {
        // 黑字白底：对比度足够 → 原色
        assertEquals(0xFF000000.toInt(), extractor.chooseReadableTextColor(0xFF000000.toInt(), 0xFFFFFFFF.toInt()))
    }

    @Test
    fun coloredInkIsKeptEvenWhenBrightnessIsClose() {
        // 蓝色字压在中灰蓝底上：亮度接近（对比度很低），但色度足够 → 仍保留原色
        val blue = 0xFF1E6BFF.toInt()
        val greyBlue = 0xFF3A4A66.toInt()
        assertTrue("前提：这组颜色对比度确实低", extractor.colorChroma(blue) >= 40)
        assertEquals(blue, extractor.chooseReadableTextColor(blue, greyBlue))
    }

    @Test
    fun greyInkWithLowContrastFallsBackToBlackOrWhite() {
        // 中灰字压中灰底：无彩色 + 对比度不足 → 按对比度取黑/白
        val result = extractor.chooseReadableTextColor(0xFF808080.toInt(), 0xFF8A8A8A.toInt())
        assertTrue(result == 0xFF000000.toInt() || result == 0xFFFFFFFF.toInt())
    }

    @Test
    fun colorChromaMatchesChannelSpread() {
        assertEquals(0, extractor.colorChroma(0xFF808080.toInt()))
        assertEquals(255, extractor.colorChroma(0xFFFF0000.toInt()))
        assertEquals(100, extractor.colorChroma(0xFF64C864.toInt()))
    }

    // ------------------------------------------------------------------
    // 采样密度（2026-10-31 用户反馈「有的时候颜色会不对」）
    //
    // ⚠️ 历史实现墨色步长是 `面积 / 8192`，实际采样数只有 ≈ 8192²/面积：
    // 640×420 的框只有 ~280 个采样位置、几十个墨色像素，颜色会被抗锯齿/噪声带偏；
    // 外圈采样超上限时直接截断，大框只剩上边一条边。这两条锁住修复后的口径。
    // ------------------------------------------------------------------

    @Test
    fun inkSampleStepKeepsSamplingDenseForLargeBoxes() {
        // 小框逐像素（与历史行为一致）
        assertEquals(1, extractor.inkSampleStep(90, 90))
        // 100×100 刚过上限：步长 2（2500 个采样点，仍远高于旧的「面积/8192」算法）
        assertEquals(2, extractor.inkSampleStep(100, 100))
        // 640×420：sqrt(268800/8192) = 5.73 → 6，采样位置 ≈ 106×70 = 7420（历史是 20×14）
        assertEquals(6, extractor.inkSampleStep(640, 420))
        // 1080×1920（整页长条）：约 16px 一格，仍能覆盖上万像素里的细笔画
        val tall = extractor.inkSampleStep(1080, 1920)
        assertTrue("长条图步长过大：$tall", tall in 1..24)
        assertTrue(
            "大框采样位置应接近上限",
            (1080 / tall) * (1920 / tall) <= 8192 * 2
        )
    }

    @Test
    fun ringSamplingStrideSpreadsOverAllFourEdges() {
        // 640×420 框（8% 环厚 33×12）：环像素 43080，按 6 取 1 → 7180 个样本
        val stride = extractor.ringSampleStride(43080)
        assertEquals(6, stride)
        assertTrue(43080 / stride <= 8192)
        // 小框不抽样，保持逐像素
        assertEquals(1, extractor.ringSampleStride(2000))
    }

    // ------------------------------------------------------------------
    // 实底气泡的容器边带（2026-11-01）：底色不再只从文字框外圈采。
    // ------------------------------------------------------------------

    @Test
    fun solidBackgroundBandExcludesTextBoxAndKeepsMargin() {
        // 容器 100..500，文字框 180..420：内缩 8%+8px = 32px → 边带 132..468；
        // 文字框外扩 2px 后 178..422，边带仍有足够面积。
        val boxes = extractor.solidBackgroundBandBoxes(
            contentLeft = 180, contentTop = 180, contentRight = 420, contentBottom = 420,
            regionLeft = 100, regionTop = 100, regionRight = 500, regionBottom = 500
        )
        assertTrue(boxes != null)
        val b = boxes!!
        assertEquals(132, b[0])
        assertEquals(132, b[1])
        assertEquals(468, b[2])
        assertEquals(468, b[3])
        assertEquals(178, b[4])
        assertEquals(178, b[5])
        assertEquals(422, b[6])
        assertEquals(422, b[7])
    }

    @Test
    fun solidBackgroundBandFallsBackWhenTextBoxFillsContainer() {
        // 文字框几乎填满容器（只看得到 8px 内缩）：没有可靠边带 → null，调用方回退文字框环。
        val boxes = extractor.solidBackgroundBandBoxes(
            contentLeft = 100, contentTop = 100, contentRight = 300, contentBottom = 300,
            regionLeft = 100, regionTop = 100, regionRight = 300, regionBottom = 300
        )
        assertEquals(null, boxes)
    }

    @Test
    fun saturatedColorKeepsOriginalEvenOnWhiteBackground() {
        // 白底上的蓝字：对比度本就够 → 原色
        val blue = 0xFF2563EB.toInt()
        assertEquals(blue, extractor.chooseReadableTextColor(blue, 0xFFFFFFFF.toInt()))
    }

    // ------------------------------------------------------------------
    // 墨色量化桶值域（2026-09-29 用户反馈「粉红色的字没有变红」的回归锁）
    //
    // 历史 bug：桶数组只开了 16384 个格子（应是 64³ = 262144），配合越界守卫等于
    // 丢弃所有红通道 >= 16 的像素 —— 彩色墨色永远统计不到，一律退化成 #181818。
    // 这里的断言保证「任何 RGB 都落在桶数组范围内」，把这类静默截断钉死。
    // ------------------------------------------------------------------

    @Test
    fun everyRgbMapsInsideTheInkBucketArray() {
        val bucketCount = INK_BUCKET_COUNT
        assertEquals(64 * 64 * 64, bucketCount)
        for (r in 0..255 step 17) {
            for (g in 0..255 step 17) {
                for (b in 0..255 step 17) {
                    val index = extractor.inkBucketIndex(r, g, b)
                    assertTrue(
                        "RGB($r,$g,$b) 的桶下标 $index 越界（桶总数 $bucketCount）",
                        index >= 0 && index < bucketCount
                    )
                }
            }
        }
    }

    @Test
    fun saturatedColorsGetTheirOwnBuckets() {
        // 粉字（用户反馈的那个颜色）与深蓝字必须落在不同的桶里，且都不是「近黑桶」。
        val pink = extractor.inkBucketIndex(0xE0, 0x44, 0x7C)
        val darkBlue = extractor.inkBucketIndex(0x14, 0x3C, 0x6E)
        val black = extractor.inkBucketIndex(0x02, 0x02, 0x02)
        assertTrue("粉字桶下标不能是近黑桶", pink != black)
        assertTrue("深蓝字桶下标不能是近黑桶", darkBlue != black)
        assertTrue("粉字必须落在红通道高位的桶区", pink > 16384)
    }

    // ------------------------------------------------------------------
    // 原文自带描边的识别（2026-09-30）：用户要求「除了背景复杂，还有就是原文有的时候，
    // 也需要黑边白边」——译文风格必须跟原文一致，不能被「背景恰好单色」吞掉。
    // ------------------------------------------------------------------

    @Test
    fun plainDeepColoredTextHasNoOutline() {
        // 真机素材实测值（斜排韩文旁白，深蓝 #163E6E 压在浅蓝渐变上）：
        // 墨迹 3808 个像素里近白 0、近黑 0 → 原文没有描边，译文也不该有。
        val sampling = BubbleColorExtractor.InkSampling(
            color = 0xFF163E6E.toInt(),
            inkPixels = 3808,
            nearWhitePixels = 0,
            nearBlackPixels = 0
        )
        assertTrue(
            "纯深色字一个近白像素都没有，不能判成有白边",
            !extractor.originalHadOutline(sampling, 0xFF163E6E.toInt())
        )
    }

    @Test
    fun darkTextWithWhiteHaloCountsAsOutline() {
        val sampling = BubbleColorExtractor.InkSampling(
            color = 0xFF163E6E.toInt(),
            inkPixels = 1000,
            nearWhitePixels = 250,   // 白边环占墨迹 25%
            nearBlackPixels = 0
        )
        assertTrue(
            "白边环占比两成以上 → 原文有白边",
            extractor.originalHadOutline(sampling, 0xFF163E6E.toInt())
        )
    }

    @Test
    fun pureWhiteTextIsNotMistakenForWhiteOutline() {
        // 白字本身也是「近白一大批」，但那是字身不是描边 —— 用「文字色是不是近白」排除。
        val sampling = BubbleColorExtractor.InkSampling(
            color = 0xFFFFFFFF.toInt(),
            inkPixels = 1000,
            nearWhitePixels = 900,
            nearBlackPixels = 0
        )
        assertTrue(
            "白字不能因为「近白多」被当成有白边",
            !extractor.originalHadOutline(sampling, 0xFFFFFFFF.toInt())
        )
    }

    @Test
    fun whiteTextWithBlackOutlineCountsAsOutline() {
        // 漫画旁白常见组合：白字 + 黑描边。白字那一侧被排除，但黑边那一侧必须命中。
        val sampling = BubbleColorExtractor.InkSampling(
            color = 0xFFFFFFFF.toInt(),
            inkPixels = 1000,
            nearWhitePixels = 700,
            nearBlackPixels = 250
        )
        assertTrue(
            "白字 + 黑描边要能被识别出来（否则译文的黑边会被吞掉）",
            extractor.originalHadOutline(sampling, 0xFFFFFFFF.toInt())
        )
    }

    @Test
    fun blackTextWithWhiteOutlineCountsAsOutline() {
        val sampling = BubbleColorExtractor.InkSampling(
            color = 0xFF111111.toInt(),
            inkPixels = 1000,
            nearWhitePixels = 300,
            nearBlackPixels = 600
        )
        assertTrue(
            "黑字 + 白描边：白边侧命中",
            extractor.originalHadOutline(sampling, 0xFF111111.toInt())
        )
    }

    @Test
    fun outlineNeedsEnoughInkToJudge() {
        // 墨迹样本太少时不下「有描边」的结论（免得几个噪点就把描边打开）。
        val sampling = BubbleColorExtractor.InkSampling(
            color = 0xFF163E6E.toInt(),
            inkPixels = 4,
            nearWhitePixels = 4,
            nearBlackPixels = 0
        )
        assertTrue(!extractor.originalHadOutline(sampling, 0xFF163E6E.toInt()))
    }

    @Test
    fun deepColoredTextIsNotNearBlack() {
        // ⚠️ 深蓝字 #163E6E（max 通道 110）绝不能被算成「近黑」，否则会被当成黑描边。
        assertTrue(!extractor.isNearBlackPixel(0x16, 0x3E, 0x6E))
        // 中性深灰才是近黑
        assertTrue(extractor.isNearBlackPixel(0x20, 0x20, 0x20))
        // 深红也不该算近黑（色度高）
        assertTrue(!extractor.isNearBlackPixel(0x60, 0x10, 0x10))
    }

    @Test
    fun nearWhiteUsesChannelFloorAndChroma() {
        assertTrue(extractor.isNearWhitePixel(0xFF, 0xFF, 0xFF))
        assertTrue(extractor.isNearWhitePixel(0xD8, 0xE0, 0xE4))
        // 灰到 180 就不算近了
        assertTrue(!extractor.isNearWhitePixel(0xB4, 0xB4, 0xB4))
        // 够亮但有色（浅蓝底）也不算
        assertTrue(!extractor.isNearWhitePixel(0xC8, 0xE0, 0xFF))
    }

    // ------------------------------------------------------------------
    // 彩色字让位守卫（2026-11-19）：旁白发光字（紫字 + 亮紫光晕）的外圈采样把
    // 「光晕亮色」当背景，字行间露出的深色画面像素成了墨色主导桶，紫字被渲染成
    // 黑字。主导桶中性而桶里有达标的彩色桶时，让位给彩色桶。
    // ------------------------------------------------------------------

    /** 造一桶：返回桶下标并把计数写进数组（[ranked] 按计数降序手工排好）。 */
    private fun bucketOf(buckets: IntArray, r: Int, g: Int, b: Int, count: Int): Int {
        val index = extractor.inkBucketIndex(r, g, b)
        buckets[index] = count
        return index
    }

    @Test
    fun colouredGuard_letsPurpleGlyphWinOverDarkImagePixels() {
        // 真机案例形态：主导桶 = 字行间的深色画面像素（中性），紫色字身/光晕分散在
        // 多个量化桶里（渐变），每个桶计数都远小于主导桶但仍达标 → 让位给彩色。
        val buckets = IntArray(INK_BUCKET_COUNT)
        val dominant = bucketOf(buckets, 30, 20, 25, count = 1000) // 深色画面，chroma 10
        val purpleA = bucketOf(buckets, 180, 120, 255, count = 260)
        val purpleB = bucketOf(buckets, 150, 100, 235, count = 180)
        val purpleC = bucketOf(buckets, 120, 80, 210, count = 120)
        val ranked = listOf(dominant, purpleA, purpleB, purpleC)
        // 采样背景 = 亮紫光晕（真机案例里外圈采到的是它）
        val bgColor = (0xFF shl 24) or (220 shl 16) or (200 shl 8) or 255
        val winner = extractor.resolveColouredInkSuspicion(ranked, dominant, buckets, bgColor)
        assertTrue(
            "紫色桶应让位获胜：$winner",
            winner == purpleA || winner == purpleB || winner == purpleC
        )
    }

    @Test
    fun colouredGuard_keepsBlackTextOnWhiteBubble() {
        // 黑字白泡：墨色里只有中性桶（灰抗锯齿边），没有达标的彩色桶 → 不干预。
        val buckets = IntArray(INK_BUCKET_COUNT)
        val dominant = bucketOf(buckets, 20, 20, 20, count = 1000)
        val greyAa = bucketOf(buckets, 90, 90, 95, count = 200) // chroma 5
        val tinyPurple = bucketOf(buckets, 180, 120, 255, count = 30) // 噪点级
        val ranked = listOf(dominant, greyAa, tinyPurple)
        val winner = extractor.resolveColouredInkSuspicion(ranked, dominant, buckets, 0xFFFFFFFF.toInt())
        assertTrue("黑字不应被彩色噪点劫走", winner == null)
    }

    @Test
    fun colouredGuard_skipsWhenDominantAlreadyColoured() {
        // 主导桶本身已是彩色（正常彩色字）：守卫直接退出。
        val buckets = IntArray(INK_BUCKET_COUNT)
        val dominant = bucketOf(buckets, 180, 120, 255, count = 1000)
        val dark = bucketOf(buckets, 30, 20, 25, count = 200)
        val ranked = listOf(dominant, dark)
        val winner = extractor.resolveColouredInkSuspicion(ranked, dominant, buckets, 0xFFFFFFFF.toInt())
        assertTrue(winner == null)
    }

    // ------------------------------------------------------------------
    // 字身核心色（2026-11-19，第五轮调参口径）：风格化文字的墨迹里，白边/光晕
    // （近白）和抗锯齿混色（贴着背景）都比**字身填充**更靠近背景色 —— 五个真机
    // 案例的众数全部失守。「离背景最远的彩色簇」稳定落在字身填充上。
    // ------------------------------------------------------------------

    @Test
    fun pickCoreInkColor_picksFarthestChromaticCluster() {
        // 紫光晕暗底形态：白光晕是众数但无色度；紫色桶离暗背景最远 → 获胜。
        val whiteGlow = (0xFF shl 24) or (254 shl 16) or (254 shl 8) or 254
        val midPurple = (0xFF shl 24) or (138 shl 16) or (107 shl 8) or 221
        val lightPurple = (0xFF shl 24) or (160 shl 16) or (130 shl 8) or 235
        val darkBg = (0xFF shl 24) or (25 shl 16) or (19 shl 8) or 19
        val winner = extractor.pickCoreInkColor(
            candidates = listOf(whiteGlow to 562, midPurple to 30, lightPurple to 25),
            bgColor = darkBg
        )
        assertTrue(
            "应选中紫色字身（实际 ${winner?.let { "%06X".format(it and 0xFFFFFF) }}）",
            winner == midPurple || winner == lightPurple
        )
    }

    @Test
    fun pickCoreInkColor_yellowBannerPicksGreenFillOverBlend() {
        // 黄底绿字形态：绿-黄混色桶色度反而更高，但绿填充离黄底更远 → 获胜。
        val blend = (0xFF shl 24) or (194 shl 16) or (226 shl 8) or 102
        val greenFill = (0xFF shl 24) or (91 shl 16) or (200 shl 8) or 90
        val yellowBg = (0xFF shl 24) or (254 shl 16) or (232 shl 8) or 134
        assertEquals(
            greenFill,
            extractor.pickCoreInkColor(
                candidates = listOf(blend to 253, greenFill to 40),
                bgColor = yellowBg
            )
        )
    }

    @Test
    fun pickCoreInkColor_blackTextHasNoChromaticCandidate() {
        // 黑字白泡：抗锯齿灰边色度不足 → null，回退众数（保持黑字）。
        val black = (0xFF shl 24) or (2 shl 16) or (2 shl 8) or 2
        val greyAa = (0xFF shl 24) or (90 shl 16) or (90 shl 8) or 95
        val whiteBg = 0xFFFFFFFF.toInt()
        assertEquals(
            null,
            extractor.pickCoreInkColor(
                candidates = listOf(black to 656, greyAa to 76),
                bgColor = whiteBg
            )
        )
    }
}
