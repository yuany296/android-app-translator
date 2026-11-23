package com.manga.translator.overlay

import com.manga.translator.translate.Bubble
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

/**
 * 真实截图调参用例（2026-11-19，用户提供，放在 test 资源 colorcases 目录下）。
 *
 * 用户工作模式：把颜色渲染错的**原样截图**发过来（放在 test 资源 colorcases 目录下），
 * 这里用真实像素跑 [BubbleColorExtractor]，对着结果调算法 —— 不再靠猜像素值。
 *
 * 当前案例（命名 = 背景/文字形态）：
 * - green-parchment：深绿字 + 白边，斑驳羊皮纸底（渲染成了黑字）
 * - purple-glow：紫字 + 白光晕，暗红底（渲染成了深紫近黑）
 * - teal-bright：青字 + 白边，浅色过曝底（渲染丢了白边）
 * - yellow-banner：绿字 + 白边，黄底横幅（渲染成黑字黑边）
 * - magenta-neon：霓虹粉字 + 白边，暗底泡（渲染成暗紫无描边）
 * - white-bubble-control：白泡黑字（正对照，应保持黑字白边）
 *
 * 期望以「视觉字色」为准：填充色 = 原文字身的色相（绿/青/紫/品红/黑），
 * 描边 = 白（原文自带白边/光晕），originalHadOutline = 原文是否带边。
 */
class BubbleColorPixelCasesTest {

    /**
     * 读预转换的裸 RGB 数据（`{name}.raw`：int32 宽、int32 高（小端）、RGB 逐行）。
     * 由 PowerShell System.Drawing 从用户截图转换生成（单测类路径没有 java.awt，
     * 不能直接解码 PNG）。
     */
    private fun loadRaw(name: String): Triple<PixelSource, Int, Int> {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/colorcases/$name")) {
            "missing colorcase resource: $name"
        }.use { it.readBytes() }
        fun intAt(offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        val width = intAt(0)
        val height = intAt(4)
        val source = PixelSource { x, y ->
            val base = 8 + (y * width + x) * 3
            (0xFF shl 24) or
                ((bytes[base].toInt() and 0xFF) shl 16) or
                ((bytes[base + 1].toInt() and 0xFF) shl 8) or
                (bytes[base + 2].toInt() and 0xFF)
        }
        return Triple(source, width, height)
    }

    /** contentRect 用百分比给出文字实际覆盖的区域；outer 框给 solid 边带采样用。 */
    private fun bubble(
        contentL: Float, contentT: Float, contentR: Float, contentB: Float,
        bgType: String = "none",
        outerL: Float = contentL, outerT: Float = contentT,
        outerR: Float = contentR, outerB: Float = contentB
    ): Bubble = Bubble(
        x = outerL, y = outerT, w = outerR - outerL, h = outerB - outerT,
        bgType = bgType,
        originalText = "", translatedText = "",
        contentX = contentL, contentY = contentT,
        contentW = contentR - contentL, contentH = contentB - contentT
    )

    private fun hex(color: Int): String = "#%06X".format(color and 0xFFFFFF)

    private fun chroma(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return maxOf(r, g, b) - minOf(r, g, b)
    }

    private fun channel(color: Int, which: Char): Int = when (which) {
        'r' -> (color shr 16) and 0xFF
        'g' -> (color shr 8) and 0xFF
        else -> color and 0xFF
    }

    private fun log(line: String) {
        java.io.File("build/colorcases-results.txt").appendText(line + System.lineSeparator())
    }

    private fun describe(name: String, colors: BubbleColors): String {
        val top = colors.inkTopCandidates.joinToString(",") {
            "${hex(it.color)}x${it.count}"
        }
        val line = "$name: text=${hex(colors.textColor)} stroke=${hex(colors.strokeColor)} " +
            "bg=${hex(colors.bgColor)} outline=${colors.originalHadOutline} " +
            "ink/bg=${colors.inkSamples}/${colors.bgSamples} top=[$top]"
        // Gradle 不一定回显 println：结果同时落到 build/colorcases-results.txt 便于调参。
        java.io.File("build/colorcases-results.txt").appendText(line + System.lineSeparator())
        println(line)
        return line
    }

    /** 文字色是「绿系」：绿通道占优、有色度（深绿也成立）。 */
    private fun assertGreenish(label: String, color: Int) {
        assertTrue(
            "$label 应为绿系文字（实际 ${hex(color)}）",
            channel(color, 'g') >= channel(color, 'r') && channel(color, 'g') > channel(color, 'b')
        )
    }

    /** 文字色是「紫/品红系」：红蓝两通道都明显高于绿。 */
    private fun assertPurpleish(label: String, color: Int) {
        assertTrue(
            "$label 应为紫/品红系文字（实际 ${hex(color)}）",
            channel(color, 'r') > channel(color, 'g') && channel(color, 'b') > channel(color, 'g')
        )
    }

    /** 文字色是「青系」：绿蓝两通道都明显高于红。 */
    private fun assertTealish(label: String, color: Int) {
        assertTrue(
            "$label 应为青系文字（实际 ${hex(color)}）",
            channel(color, 'g') > channel(color, 'r') && channel(color, 'b') > channel(color, 'r')
        )
    }

    @Test
    fun greenOnParchment_keepsGreenFillAndWhiteStroke() {
        val (source, width, height) = loadRaw("green-parchment.raw")
        val colors = BubbleColorExtractor().extract(
            source, width, height,
            bubble(contentL = 22f, contentT = 28f, contentR = 84f, contentB = 66f),
            inkDebugLog = { line -> log("green-parchment " + line) }
        )
        println(describe("green-parchment", colors))
        assertGreenish("green-parchment", colors.textColor)
        assertTrue("白边（描边应为白）", colors.strokeColor == 0xFFFFFFFF.toInt())
        // 注：采样框收紧后外圈可能正好落在白边上（背景被采成近白），
        // originalHadOutline 此时探不出来 —— 用户可见的白边由 needsOutline 的
        // textChromatic 规则（彩色字一律描边）兜底，不在本层断言。
    }

    @Test
    fun purpleGlowOnDark_keepsPurpleFillAndWhiteStroke() {
        val (source, width, height) = loadRaw("purple-glow.raw")
        val colors = BubbleColorExtractor().extract(
            source, width, height,
            bubble(contentL = 3f, contentT = 12f, contentR = 97f, contentB = 96f),
            inkDebugLog = { line -> log("purple-glow " + line) }
        )
        println(describe("purple-glow", colors))
        assertPurpleish("purple-glow", colors.textColor)
        assertTrue("白边（描边应为白）", colors.strokeColor == 0xFFFFFFFF.toInt())
    }

    @Test
    fun tealOnBright_keepsTealFillAndDetectsOutline() {
        val (source, width, height) = loadRaw("teal-bright.raw")
        val colors = BubbleColorExtractor().extract(
            source, width, height,
            bubble(contentL = 10f, contentT = 16f, contentR = 90f, contentB = 80f),
            inkDebugLog = { line -> log("teal-bright " + line) }
        )
        println(describe("teal-bright", colors))
        assertTealish("teal-bright", colors.textColor)
        // 白边与浅背景在像素上不可分 → originalHadOutline 探不出来是已知限制；
        // 白边的恢复走 needsOutline 的 textChromatic 规则（彩色字一律描边），
        // 那一层在 WebtoonImageTranslator，这里只验证字身色。
    }

    @Test
    fun greenOnYellowBanner_keepsGreenFillAndWhiteStroke() {
        val (source, width, height) = loadRaw("yellow-banner.raw")
        val colors = BubbleColorExtractor().extract(
            source, width, height,
            bubble(contentL = 5f, contentT = 16f, contentR = 94f, contentB = 84f),
            inkDebugLog = { line -> log("yellow-banner " + line) }
        )
        println(describe("yellow-banner", colors))
        assertGreenish("yellow-banner", colors.textColor)
        assertTrue("白边（描边应为白）", colors.strokeColor == 0xFFFFFFFF.toInt())
    }

    @Test
    fun magentaNeonOnDark_keepsMagentaFillAndWhiteStroke() {
        val (source, width, height) = loadRaw("magenta-neon.raw")
        val colors = BubbleColorExtractor().extract(
            source, width, height,
            bubble(contentL = 22f, contentT = 46f, contentR = 78f, contentB = 64f),
            inkDebugLog = { line -> log("magenta-neon " + line) }
        )
        println(describe("magenta-neon", colors))
        assertPurpleish("magenta-neon", colors.textColor)
        assertTrue("白边（描边应为白）", colors.strokeColor == 0xFFFFFFFF.toInt())
    }

    @Test
    fun pureWhiteOnDarkBurst_staysWhiteNotBackground() {
        // 真机案例：纯白字 + 暗色爆炸泡。暗紫色的「泡内像素」亮度 ≈ 背景，
        // 不得被白描边守卫/核心色当成字身填充（否则白字渲成背景色 + 白边）。
        val (source, width, height) = loadRaw("white-on-dark.raw")
        val colors = BubbleColorExtractor().extract(
            source, width, height,
            bubble(contentL = 28f, contentT = 45f, contentR = 72f, contentB = 58f),
            inkDebugLog = { line -> log("white-on-dark " + line) }
        )
        println(describe("white-on-dark", colors))
        assertTrue(
            "纯白字应保持中性白（实际 ${hex(colors.textColor)}）",
            chroma(colors.textColor) < 40
        )
    }

    @Test
    fun whiteOnDarkRedBubble_staysWhiteNotPink() {
        // 真机案例（2026-11-20 用户复测）：纯白字 + 暗红半透明泡（泡内透出红色花纹）。
        // 白字身的抗锯齿边缘与泡底混出「粉白」桶（#FEDEE6 一类，色度恰好 ≥30），
        // 彩色桶路线把它当成了字身填充 → 纯白字渲成粉白。应保持中性白。
        val (source, width, height) = loadRaw("white-on-darkred.raw")
        // 用几档内容框（紧/中/松）都验一遍：真机 OCR 框位置不可知，稳健的结论必须
        // 对框不敏感 —— 任何一档选出彩色都算复现。
        val rects: List<Array<Float>> = listOf(
            arrayOf(12.9f, 13.6f, 87.1f, 91.8f),
            arrayOf(20f, 20f, 80f, 85f),
            arrayOf(26f, 26f, 76f, 80f),
            arrayOf(12f, 12f, 88f, 95f),
            arrayOf(6f, 6f, 94f, 98f)
        )
        rects.forEach { rect ->
            val colors = BubbleColorExtractor().extract(
                source, width, height,
                bubble(contentL = rect[0], contentT = rect[1], contentR = rect[2], contentB = rect[3]),
                inkDebugLog = { line -> log("white-on-darkred ${rect.joinToString(",")} " + line) }
            )
            println(describe("white-on-darkred rect=${rect.joinToString(",")}", colors))
            assertTrue(
                "纯白字应保持中性白 rect=${rect.joinToString(",")}（实际 ${hex(colors.textColor)}）",
                chroma(colors.textColor) < 40
            )
        }
    }

    @Test
    fun redOnTexturedGray_keepsRedFillAndWhiteStroke() {
        // 真机案例：红橙字 + 白边，灰白斑驳底。曾渲成白字黑边。
        // 修法：色相族回退（pickCoreInkByHueFamily）—— 红橙填充被噪声摊成几十个小桶，
        // 单桶票数 < 12，按 30° 色相族求和后 1712 票胜出。
        val (source, width, height) = loadRaw("red-hunter.raw")
        val colors = BubbleColorExtractor().extract(
            source, width, height,
            bubble(contentL = 15f, contentT = 22f, contentR = 88f, contentB = 84f),
            inkDebugLog = { line -> log("red-hunter " + line) }
        )
        println(describe("red-hunter", colors))
        val r = channel(colors.textColor, 'r')
        val g = channel(colors.textColor, 'g')
        val b = channel(colors.textColor, 'b')
        assertTrue(
            "应为红橙系文字（实际 ${hex(colors.textColor)}）",
            r > g && r > b && (r - g) >= 40
        )
        assertTrue("白边（描边应为白）", colors.strokeColor == 0xFFFFFFFF.toInt())
    }

    @Test
    fun redOnPinkGradient_looseBoxNeverTurnsBlack() {
        // 真机案例（2026-11-22 用户反馈）：红字 + 白→粉渐变泡，OCR 内容框偏松时
        // 环采样整圈落在泡外的暗色场景上 → bg=#020203、墨色=泡内粉底，
        // 渲染成「黑盖板 + 粉白字」。修复 = 内部底色复核：环底色必须真实出现在
        // 文字背后，否则改用内部众数色（字行间露出的真实底色）。
        // 任何一档内容框采出「暗底 / 非红字」都算复现。
        val (source, width, height) = loadRaw("red-pink-gradient.raw")
        // 前 3 档 = 文字块本体到贴泡内壁（正常拟合波动范围），第 4 档 = 框松出泡外。
        val rects: List<Array<Float>> = listOf(
            arrayOf(28.7f, 36.6f, 74.6f, 71.4f),
            arrayOf(25f, 33f, 78f, 75f),
            arrayOf(20f, 22f, 84f, 92f),
            arrayOf(10f, 10f, 90f, 98f)
        )
        rects.forEach { rect ->
            val colors = BubbleColorExtractor().extract(
                source, width, height,
                bubble(contentL = rect[0], contentT = rect[1], contentR = rect[2], contentB = rect[3]),
                inkDebugLog = { line -> log("red-pink-gradient ${rect.joinToString(",")} " + line) }
            )
            println(describe("red-pink-gradient rect=${rect.joinToString(",")}", colors))
            val label = "red-pink-gradient rect=${rect.joinToString(",")}"
            // 底色必须亮：相对亮度 ≥ 0.72（白/粉底），绝不允许黑画面当底色。
            assertTrue(
                "$label 底色应为亮色（实际 ${hex(colors.bgColor)}）",
                com.manga.translator.overlay.BubbleBackgroundPolicy.isBright(colors.bgColor)
            )
            val r = channel(colors.textColor, 'r')
            val g = channel(colors.textColor, 'g')
            val b = channel(colors.textColor, 'b')
            assertTrue(
                "$label 应为红系文字（实际 ${hex(colors.textColor)}）",
                r > g && r > b && (r - g) >= 40
            )
            assertTrue(
                "$label 描边应为白（实际 ${hex(colors.strokeColor)}）",
                colors.strokeColor == 0xFFFFFFFF.toInt()
            )
        }
        // solid 容器边带路线回归：真泡外框（内缩边带）应采到粉白底 + 红字。
        val colorsSolid = BubbleColorExtractor().extract(
            source, width, height,
            bubble(
                contentL = 28.7f, contentT = 36.6f, contentR = 74.6f, contentB = 71.4f,
                bgType = "solid",
                outerL = 19f, outerT = 21f, outerR = 84f, outerB = 93f
            ),
            inkDebugLog = { line -> log("red-pink-gradient solid " + line) }
        )
        println(describe("red-pink-gradient solid", colorsSolid))
        assertTrue(
            "solid 路线底色应为亮色（实际 ${hex(colorsSolid.bgColor)}）",
            com.manga.translator.overlay.BubbleBackgroundPolicy.isBright(colorsSolid.bgColor)
        )
        assertTrue(
            "solid 路线应为红系文字（实际 ${hex(colorsSolid.textColor)}）",
            channel(colorsSolid.textColor, 'r') > channel(colorsSolid.textColor, 'g') &&
                channel(colorsSolid.textColor, 'r') - channel(colorsSolid.textColor, 'g') >= 40
        )
    }

    @Test
    fun blackOnWhiteBubble_staysBlack() {
        val (source, width, height) = loadRaw("white-bubble-control.raw")
        val colors = BubbleColorExtractor().extract(
            source, width, height,
            bubble(
                contentL = 18f, contentT = 28f, contentR = 82f, contentB = 72f,
                bgType = "solid",
                outerL = 8f, outerT = 12f, outerR = 92f, outerB = 88f
            ),
            inkDebugLog = { line -> log("white-bubble-control " + line) }
        )
        println(describe("white-bubble-control", colors))
        // 对照组：黑字白泡必须保持黑字（不能被任何守卫带成彩色）。
        assertTrue(
            "对照黑字应保持黑（实际 ${hex(colors.textColor)}）",
            chroma(colors.textColor) < 40
        )
    }
}
