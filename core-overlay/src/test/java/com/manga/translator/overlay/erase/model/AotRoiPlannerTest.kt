package com.manga.translator.overlay.erase.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AotRoiPlanner] 纯逻辑单测（2026-11-20）。
 *
 * 这个类决定「送进模型的是哪一块」，出错的代价很高：
 * - 框大了 → 模型没有上下文之外的信息，补出来是平均色块（实测整块矩形 88% 覆盖 → 灰褐色平涂）；
 * - 框偏了 → 字擦不干净，边缘留残影；
 * - 闸门失效 → 单枚气泡推理 3.8–7.3 秒，整页卡死。
 */
class AotRoiPlannerTest {

    private val config = AotInpaintConfig()

    @Test
    fun usesUnionOfLineBoxesInsteadOfContentRect() {
        // 内容框故意给得很宽（很多气泡的 content 框会外扩到整个对话框），
        // ROI 必须收窄到逐行框并集，否则覆盖率高、耗时也高。
        val plan = AotRoiPlanner.plan(
            sourceWidth = 1000,
            sourceHeight = 1000,
            contentRect = AotRect(0, 0, 900, 900),
            lineBoxes = listOf(AotRect(400, 400, 600, 440)),
            config = config
        )
        assertNull(plan.skipReason)
        // 行框并集 400..600 × 400..440，各边外扩 roiPadPx，高度补到最小边。
        assertEquals(400 - config.roiPadPx, plan.roi.left)
        assertEquals(600 + config.roiPadPx, plan.roi.right)
        assertTrue("h=${plan.roi.height}", plan.roi.height >= config.minSidePx)
    }

    @Test
    fun fallsBackToContentRectWhenNoLineBoxes() {
        val plan = AotRoiPlanner.plan(
            sourceWidth = 1000,
            sourceHeight = 1000,
            contentRect = AotRect(100, 100, 300, 200),
            lineBoxes = emptyList(),
            config = config
        )
        assertNull(plan.skipReason)
        assertEquals(100 - config.roiPadPx, plan.roi.left)
        assertEquals(300 + config.roiPadPx, plan.roi.right)
        // 没有逐行框就没有本地行框；mask 阶段会判 no_lines 交回 OpenCV。
        assertTrue(plan.localLineRects.isEmpty())
    }

    @Test
    fun expandsTinyRegionToMinSideBecause64pxInputFails() {
        // 探针实测：33×33 pad 到 64 直接失败，97×97 pad 到 128 正常。
        val plan = AotRoiPlanner.plan(
            sourceWidth = 500,
            sourceHeight = 500,
            contentRect = AotRect(200, 200, 220, 220),
            lineBoxes = emptyList(),
            config = config
        )
        assertNull(plan.skipReason)
        assertTrue("min side ${plan.roi.width}x${plan.roi.height}", plan.roi.width >= config.minSidePx)
        assertTrue("min side ${plan.roi.width}x${plan.roi.height}", plan.roi.height >= config.minSidePx)
    }

    @Test
    fun clampsToSourceBounds() {
        val plan = AotRoiPlanner.plan(
            sourceWidth = 300,
            sourceHeight = 300,
            contentRect = AotRect(0, 0, 20, 20),
            lineBoxes = emptyList(),
            config = config
        )
        assertTrue(plan.roi.left >= 0)
        assertTrue(plan.roi.top >= 0)
        assertTrue(plan.roi.right <= 300)
        assertTrue(plan.roi.bottom <= 300)
    }

    @Test
    fun skipsWhenMaxSideExceeded() {
        val plan = AotRoiPlanner.plan(
            sourceWidth = 2000,
            sourceHeight = 2000,
            contentRect = AotRect(0, 0, 900, 300),
            lineBoxes = emptyList(),
            config = config
        )
        assertTrue("skip=${plan.skipReason}", plan.skipReason.orEmpty().startsWith("too_side"))
    }

    @Test
    fun skipsWhenAreaExceeded() {
        // 边长都在 640 以内，但 640×620 超过 300k 面积闸门（真机上的 OOM 边界）。
        val tall = AotInpaintConfig(maxSidePx = 640, maxAreaPx = 100_000, maxAspect = 4f)
        val plan = AotRoiPlanner.plan(
            sourceWidth = 2000,
            sourceHeight = 2000,
            contentRect = AotRect(100, 100, 500, 500),
            lineBoxes = emptyList(),
            config = tall
        )
        assertTrue("skip=${plan.skipReason}", plan.skipReason.orEmpty().startsWith("too_area"))
    }

    @Test
    fun skipsExtremeAspectBecauseModelHasNoContext() {
        val plan = AotRoiPlanner.plan(
            sourceWidth = 2000,
            sourceHeight = 2000,
            contentRect = AotRect(0, 300, 600, 340),
            lineBoxes = emptyList(),
            config = config
        )
        assertTrue(plan.skipReason.orEmpty().startsWith("aspect"))
    }

    @Test
    fun localLineRectsAreRelativeToRoiAndClipped() {
        val plan = AotRoiPlanner.plan(
            sourceWidth = 1000,
            sourceHeight = 1000,
            contentRect = AotRect(100, 100, 400, 400),
            lineBoxes = listOf(
                AotRect(150, 150, 350, 190),
                AotRect(150, 210, 350, 250)
            ),
            config = config
        )
        assertNull(plan.skipReason)
        assertEquals(2, plan.localLineRects.size)
        val first = plan.localLineRects[0]
        assertEquals(150 - plan.roi.left, first.left)
        assertEquals(190 - plan.roi.top, first.bottom)
    }

    @Test
    fun reportsNoSourceAndEmptyBase() {
        assertEquals(
            "no_source",
            AotRoiPlanner.plan(0, 0, AotRect(10, 10, 20, 20), emptyList(), config).skipReason
        )
        assertEquals(
            "empty_base",
            AotRoiPlanner.plan(500, 500, AotRect(10, 10, 10, 10), emptyList(), config).skipReason
        )
    }

    /**
     * 密排两行（行距小于行高）时「ROI = 行框并集 + 12px」的覆盖率会顶穿 85% 上限，
     * 这时 `createModelPatch` 会用 extraPadPx 扩大一圈重试。这条测试把重试的效果钉住：
     * 不扩 → 超上限（会被跳过、退回清理图）；扩 48px → 掉到能用的区间。
     */
    @Test
    fun extraPadIsWhatMakesDenseTextPassTheCoverageGate() {
        val lines = listOf(
            AotRect(140, 300, 580, 360),
            AotRect(140, 370, 580, 430)
        )
        val maskBuilder = AotMaskBuilder()
        val tight = AotRoiPlanner.plan(720, 900, AotRect(120, 280, 600, 450), lines, config)
        val tightMask = maskBuilder.build(tight.roi.width, tight.roi.height, tight.localLineRects)
        assertTrue(
            "紧贴行框的覆盖率应该超上限，实际 cov=${tightMask.coverage} skip=${tightMask.skipReason}",
            tightMask.coverage > 0.85f
        )

        val loose = AotRoiPlanner.plan(
            720, 900, AotRect(120, 280, 600, 450), lines, config, extraPadPx = 48
        )
        assertNull(loose.skipReason)
        val looseMask = maskBuilder.build(loose.roi.width, loose.roi.height, loose.localLineRects)
        assertNull(looseMask.skipReason)
        assertTrue("扩一圈后 cov=${looseMask.coverage}", looseMask.coverage < 0.7f)
    }
}
