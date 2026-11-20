package com.manga.translator.app

import com.manga.translator.app.BubbleFitBoxPolicy.Box
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「自适应缩小以对话框为界」的纯几何策略单测（2026-10-16 用户要求）。
 *
 * 规则：默认 = 字形框原样；量到可信容器时绕字形框中点**对称**扩到容器内缩一圈；
 * 只扩不缩；容器不可信/量不到 → 不扩。位置（锚点=字形框中点）绝不挪。
 */
class BubbleFitBoxPolicyTest {

    private fun box(l: Float, t: Float, r: Float, b: Float) = Box(l, t, r, b)

    @Test
    fun nullContainerReturnsGlyphUnchanged() {
        val glyph = box(100f, 200f, 180f, 260f)
        val fit = BubbleFitBoxPolicy.expandSymmetrically(glyph, null, 4f)
        assertEquals(glyph, fit)
    }

    @Test
    fun roomyContainerExpandsSymmetricallyAndKeepsCenter() {
        // 字形框 100..180 x 200..260（中心 140,230）；容器 40..240 x 120..340
        // 内缩 4 → 44..236 x 124..336；近侧半宽 = min(140-44, 236-140) = 96
        // 近侧半高 = min(230-124, 336-230) = 106
        val glyph = box(100f, 200f, 180f, 260f)
        val container = box(40f, 120f, 240f, 340f)
        val fit = BubbleFitBoxPolicy.expandSymmetrically(glyph, container, 4f)
        assertEquals(140f, (fit.left + fit.right) / 2f, 0.01f)
        assertEquals(230f, (fit.top + fit.bottom) / 2f, 0.01f)
        assertEquals(44f, fit.left, 0.01f)
        assertEquals(236f, fit.right, 0.01f)
        assertEquals(124f, fit.top, 0.01f)
        assertEquals(336f, fit.bottom, 0.01f)
    }

    @Test
    fun asymmetricContainerLimitsByNearerSide() {
        // 容器左近右远：左 110（中心 140 → 30），右 400（260）→ 半宽 30（> 字形半宽 40？不，
        // 30 < 40 → 不会缩，保持字形半宽 40）。改一个更宽的容器：左 60（80）、右 400（260）
        // → 近侧 80 > 40 → 半宽 80。
        val glyph = box(100f, 200f, 180f, 260f)
        val fit = BubbleFitBoxPolicy.expandSymmetrically(glyph, box(60f, 140f, 400f, 360f), 0f)
        assertEquals(80f, fit.width / 2f, 0.01f)
        assertEquals(140f, (fit.left + fit.right) / 2f, 0.01f)
        // 近侧比字形半宽还小 → 保持字形（只扩不缩）
        val tight = BubbleFitBoxPolicy.expandSymmetrically(glyph, box(130f, 140f, 400f, 360f), 0f)
        assertEquals(glyph.width, tight.width, 0.01f)
        assertEquals(glyph.left, tight.left, 0.01f)
    }

    @Test
    fun insetShrinksContainerSoFitNeverTouchesOutline() {
        val glyph = box(100f, 200f, 180f, 260f)
        val container = box(40f, 120f, 240f, 340f)
        val tight = BubbleFitBoxPolicy.expandSymmetrically(glyph, container, 8f)
        assertEquals(48f, tight.left, 0.01f)
        assertEquals(232f, tight.right, 0.01f)
        assertEquals(128f, tight.top, 0.01f)
        assertEquals(332f, tight.bottom, 0.01f)
    }

    @Test
    fun degenerateOrInvalidInputsReturnGlyph() {
        val glyph = box(100f, 200f, 180f, 260f)
        assertEquals(glyph, BubbleFitBoxPolicy.expandSymmetrically(glyph, box(200f, 300f, 100f, 150f), 4f))
        assertEquals(glyph, BubbleFitBoxPolicy.expandSymmetrically(glyph, box(140f, 230f, 140.2f, 230.2f), 4f))
        val brokenGlyph = box(100f, 200f, 100.2f, 200.2f)
        assertEquals(brokenGlyph, BubbleFitBoxPolicy.expandSymmetrically(brokenGlyph, box(0f, 0f, 300f, 400f), 4f))
    }

    @Test
    fun insetLargerThanContainerReturnsGlyph() {
        val glyph = box(100f, 200f, 180f, 260f)
        // 内缩 60 → 容器 40..240 内缩后 100..180 仍有空间，但 40..44 内缩会让它退化
        val tiny = box(100f, 200f, 103f, 203f)
        assertEquals(glyph, BubbleFitBoxPolicy.expandSymmetrically(glyph, tiny, 4f))
    }

    // ------------------------------------------------------------------
    // 横向硬上限：字号/行数「和原图一样」（2026-11-20 模拟器实测）
    // ------------------------------------------------------------------

    @Test
    fun widthCapStopsTranslationFromWrappingWiderThanOriginal() {
        // 模拟器现场：字形 542x268@(270,214)，容器把框撑到 996x426（1.84x/1.59x）。
        // 不封顶 → 译文按 996 折行、单行 900+px 戳出 542 宽的椭圆。
        val glyph = box(270f, 214f, 812f, 482f)
        // 容器内缩 4px 后正好落到实测的 fit 框四边 43/135/1039/561
        val container = box(39f, 131f, 1043f, 565f)
        val uncapped = BubbleFitBoxPolicy.expandSymmetrically(glyph, container, 4f)
        assertEquals(542f, glyph.width, 0.01f)
        assertEquals(996f, uncapped.width, 1f)
        assertEquals(426f, uncapped.height, 1f)
        val capped = BubbleFitBoxPolicy.expandSymmetrically(
            glyph = glyph,
            container = container,
            insetPx = 4f,
            maxWidthRatio = 1.15f
        )
        assertEquals(542f * 1.15f, capped.width, 0.5f)
        // 宽度封顶后中心不动（锚点=字形框中点，位置绝不漂）
        assertEquals(541f, (capped.left + capped.right) / 2f, 0.01f)
        assertEquals(348f, (capped.top + capped.bottom) / 2f, 0.01f)
        // 纵向不受横向封顶影响，仍然吃满容器空白
        assertEquals(uncapped.height, capped.height, 0.01f)
    }

    @Test
    fun widthCapNeverShrinksBelowGlyph() {
        // 上限比字形框还窄时（maxWidthRatio < 1）按 1 处理：只扩不缩的规则不能破
        val glyph = box(100f, 200f, 180f, 260f)
        val fit = BubbleFitBoxPolicy.expandSymmetrically(
            glyph = glyph,
            container = box(40f, 120f, 240f, 340f),
            insetPx = 4f,
            maxWidthRatio = 0.5f
        )
        assertEquals(80f, fit.width, 0.01f)
        assertEquals(glyph.left, fit.left, 0.01f)
        assertEquals(glyph.right, fit.right, 0.01f)
    }


    // ------------------------------------------------------------------
    // confineToBubbleBox：容器不许越出气泡框（2026-11-20 用户口径）
    // ------------------------------------------------------------------

    @Test
    fun bubbleBoxClampsContainerThatLeakedOntoThePanel() {
        // 模拟器现场：字形框 542 宽，内壁扫描把容器量到 996（白泡画在白面板上）。
        // 气泡区域框 700 宽才是不越界的那个答案。
        val glyph = box(270f, 214f, 812f, 482f)
        val leaked = box(43f, 135f, 1039f, 561f)
        val bubbleBox = box(190f, 130f, 890f, 560f)
        val confined = BubbleFitBoxPolicy.confineToBubbleBox(glyph, leaked, bubbleBox, 3.0f)
        assertEquals(190f, confined.left, 0.01f)
        assertEquals(890f, confined.right, 0.01f)
        // 纵向不夹（行数只由宽度决定）
        assertEquals(135f, confined.top, 0.01f)
        assertEquals(561f, confined.bottom, 0.01f)
    }

    @Test
    fun bubbleBoxIgnoredWhenItWouldSqueezeBelowGlyph() {
        // 区域框比字形框还窄 → 不能用它夹，否则译文只能缩字号
        val glyph = box(270f, 214f, 812f, 482f)
        val container = box(200f, 130f, 900f, 560f)
        val tooNarrow = box(300f, 130f, 800f, 560f)
        assertEquals(container, BubbleFitBoxPolicy.confineToBubbleBox(glyph, container, tooNarrow, 3.0f))
    }

    @Test
    fun bubbleBoxIgnoredWhenItDoesNotWrapGlyphOrIsAbsurd() {
        val glyph = box(270f, 214f, 812f, 482f)
        val container = box(200f, 130f, 900f, 560f)
        // 右侧没包住
        val notWrapping = box(200f, 130f, 700f, 560f)
        assertEquals(container, BubbleFitBoxPolicy.confineToBubbleBox(glyph, container, notWrapping, 3.0f))
        // 「整片亮区」型假阳性（远超字形框宽）
        val huge = box(0f, 0f, 4000f, 3000f)
        assertEquals(container, BubbleFitBoxPolicy.confineToBubbleBox(glyph, container, huge, 3.0f))
        // 没有区域框
        assertEquals(container, BubbleFitBoxPolicy.confineToBubbleBox(glyph, container, null, 3.0f))
    }

    // ------------------------------------------------------------------
    // credibleContainer：区域框当对话框用的两道闸（2026-10-16 第二级证据）
    // ------------------------------------------------------------------

    @Test
    fun regionContainerPassesWhenItWrapsGlyphWithinLimits() {
        // 真机样本（아.참 气泡）：字形 88×54，区域 246×178 = 2.8×/3.3× → 可用
        val glyph = box(100f, 200f, 188f, 254f)
        val region = box(60f, 130f, 306f, 308f)
        val ok = BubbleFitBoxPolicy.credibleContainer(glyph, region, 3.0f, 4.0f)
        assertEquals(region, ok)
    }

    @Test
    fun regionContainerRejectedWhenWayTooLarge() {
        // 真机事故形态：单字 chip 24×21 配到 597×587 的白色带（约 25 倍）→ 必须拒绝
        val glyph = box(324f, 75f, 348f, 96f)
        val region = box(0f, 0f, 597f, 587f)
        assertEquals(null, BubbleFitBoxPolicy.credibleContainer(glyph, region, 3.0f, 4.0f))
    }

    @Test
    fun regionContainerRejectedWhenItDoesNotWrapGlyph() {
        val glyph = box(100f, 200f, 180f, 260f)
        // 右侧没包住
        assertEquals(null, BubbleFitBoxPolicy.credibleContainer(glyph, box(60f, 130f, 170f, 300f), 3.0f, 4.0f))
        // 上方没包住
        assertEquals(null, BubbleFitBoxPolicy.credibleContainer(glyph, box(60f, 210f, 300f, 300f), 3.0f, 4.0f))
    }

    @Test
    fun regionContainerAcceptsExactGlyphBoxAsNoOp() {
        // 区域=字形框（外部旁白框的常见形态）→ 通过，但对称扩后不变（调用方会退化成原样）
        val glyph = box(100f, 200f, 180f, 260f)
        assertEquals(glyph, BubbleFitBoxPolicy.credibleContainer(glyph, glyph.copy(), 3.0f, 4.0f))
        val fit = BubbleFitBoxPolicy.expandSymmetrically(
            glyph,
            BubbleFitBoxPolicy.credibleContainer(glyph, glyph.copy(), 3.0f, 4.0f),
            4f
        )
        assertEquals(glyph, fit)
    }
}
