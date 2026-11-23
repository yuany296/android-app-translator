package com.manga.translator.app

import com.manga.translator.app.BrowserSceneBuilder.Scene
import com.manga.translator.app.BrowserSceneBuilder.SceneBubble

/**
 * 接缝带「下一侧半块 id」的解析（2026-11-21 残影根修）。
 *
 * ## 现场（真机 RIDI「单页截页的识别结果和合成图的识别重叠了」）
 *
 * 接缝带的 [SeamBandScene.nextBubbleIds] 由 `WebtoonImageTranslator` 在**本图**翻译时生成：
 * `c${crossOut.size}` —— 它假定「下一张图稍后翻译时，会拿着这份移交（incoming）建出
 * `c0/c1…` 的半块气泡」。**正向顺序**（上一张先翻）下这个假定成立。
 *
 * 但阅读器支持任意顺序滚动（`BrowserImageOrder` 阅读位置优先调度），**倒序**时
 * （下一张先翻）下一张图的场景在接缝带生成前就已经定稿：
 *
 * - 它翻译时上一张还没处理 → `topH = 0`，没收到任何移交 → 场景里没有 `c*`；
 * - 顶边被截断的那半句是它自己 OCR 出来的**独立气泡**（`EdgeCut` 后仍入场景，id = `b*`）。
 *
 * 于是接缝带下发的 `next_bubble_ids=["c0"]` 指向**不存在的节点**：渲染层摘了 0 个，
 * 下一张图自己那半（含盖板 + 译文）原样留在屏上，叠在接缝带上面 —— 用户看到的
 * 「单页截页的识别结果又出来了，和合成图的识别重叠了（重影）」。
 *
 * ## 修法
 *
 * 接缝带下发前（[EmbeddedBrowserScreen.afterScenePlaced]），若下一张图的场景**已渲染**，
 * 按几何解析出它场景里**真实存在**的半块 id：
 *
 * 1. 接缝带伸进下一张图的高度（像素）=
 *    `(band_top_px + band_height_px - top_h_px) - source_height_px`
 *    （带坐标是本图**拼接系**；减 `top_h_px` 得本图源图系，再减源图高 = 越过下缝的深度。
 *    下条带本就从下一张图顶部裁出、显示宽度一致（渲染层 `width_mismatch` 闸），
 *    所以这个像素深度在下一张图上同刻度）；
 * 2. 带在下一张图上的投影 = x ∈ [band_left, band_left+band_width]（本图源图宽的百分比，
 *    y ∈ [0, 越缝深度 ÷ 下一张图源图高]；
 * 3. **中心点**落进投影的下一张场景气泡，就是要摘的半块（用中心而不是相交判定：
 *    接缝带框含排版外扩，相邻气泡可能碰到边，但中心不会）。
 *
 * 解析不出（带没伸进下一张 / 几何不命中）时原样返回 payload，行为与改动前一致。
 */
internal object SeamNextBubbleResolver {

    /**
     * @param payloadNextIds 翻译管线生成的下一侧 id（`c0…`；正向顺序下下一张场景会有的）
     * @param nextScene 下一张图**已渲染**的场景；null = 还没翻（正向顺序），原样返回 payload
     * @param bandLeftPx / bandTopPx / bandWidthPx / bandHeightPx 带在**本图拼接系**里的像素几何
     * @param topHPx 本图拼接图里顶部条带的高度
     * @param ownSourceWidthPx / ownSourceHeightPx 本图源图（不含条带）的像素尺寸
     * @param nextSourceHeightPx 下一张图源图的像素高度（投影换百分比分母）
     * @return 应下发给渲染层的 `next_bubble_ids`
     */
    fun resolve(
        payloadNextIds: List<String>,
        nextScene: Scene?,
        bandLeftPx: Int,
        bandTopPx: Int,
        bandWidthPx: Int,
        bandHeightPx: Int,
        topHPx: Int,
        ownSourceWidthPx: Int,
        ownSourceHeightPx: Int,
        nextSourceHeightPx: Int
    ): List<String> {
        if (nextScene == null || payloadNextIds.isEmpty()) return payloadNextIds
        // 场景认识 payload 的 id（正向顺序重翻 / 场景里真有移交半块）→ 不动。
        val haveIds = nextScene.bubbles.mapTo(HashSet()) { it.id }
        if (payloadNextIds.all { it in haveIds }) return payloadNextIds
        // 带越过本图下缝的深度（本图源图像素；≤0 = 带完全在本图内，下一侧没有半块）。
        val ownScaleOk = ownSourceWidthPx > 0 && ownSourceHeightPx > 0 && nextSourceHeightPx > 0
        if (!ownScaleOk || bandWidthPx <= 0 || bandHeightPx <= 0) return payloadNextIds
        val overlapPx = (bandTopPx + bandHeightPx - topHPx) - ownSourceHeightPx
        if (overlapPx <= 0f) return payloadNextIds
        val leftPct = bandLeftPx.toFloat() / ownSourceWidthPx * 100f
        val rightPct = (bandLeftPx + bandWidthPx).toFloat() / ownSourceWidthPx * 100f
        val bottomPct = (overlapPx.toFloat() / nextSourceHeightPx * 100f).coerceIn(0f, 100f)
        val matched = nextScene.bubbles.filter { bubble -> bubble.centerIn(leftPct, rightPct, bottomPct) }
        // 几何一个都没命中：维持 payload（老行为），宁可多登记也不误伤。
        return if (matched.isEmpty()) payloadNextIds else matched.map { it.id }
    }

    /** 气泡**中心**是否落在带在下一张图上的投影内（百分比坐标）。 */
    private fun SceneBubble.centerIn(leftPct: Float, rightPct: Float, bottomPct: Float): Boolean {
        val centerX = x + w / 2f
        val centerY = y + h / 2f
        return centerX in leftPct..rightPct && centerY in 0f..bottomPct
    }
}
