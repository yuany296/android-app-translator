package com.manga.translator.app

import com.manga.translator.app.BrowserSceneBuilder.Scene
import com.manga.translator.app.BrowserSceneBuilder.SceneBubble
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 接缝带「下一侧半块 id」的几何解析（2026-11-21 残影根修）。
 *
 * 真机现场（RIDI，倒序处理）：下一张图先翻（`topH=0`，场景只有自己 OCR 的 `b*` 气泡），
 * 上一张后翻产出接缝带，`next_bubble_ids=["c0"]` 指向不存在的节点 → 下半块摘不掉 →
 * 「单页截页的识别结果」叠在接缝带上（用户：「有重影了」）。
 * 用例里的几何数字直接取自那次的 logcat（`MTSEAM id=s0 cover=179x184`、
 * `seam_scene band=185x190@304,1419 bg=cleaned`、mt34 场景 `b0 x=24.53 y=0 w=17.26 h=4.53`）。
 */
class SeamNextBubbleResolverTest {

    /** 最小场景气泡：只填 resolver 用得到的字段。 */
    private fun bubble(id: String, x: Float, y: Float, w: Float, h: Float) = SceneBubble(
        id = id,
        x = x, y = y, w = w, h = h,
        originalText = "", translatedText = "",
        sourceLineCount = 1, vertical = false,
        alignment = "center", bgType = "solid",
        bgColorHex = "#ffffff", textColorHex = "#000000", strokeColorHex = "#000000",
        fontHeightPercent = 3f
    )

    private fun scene(vararg bubbles: SceneBubble) = Scene(cleanedUrl = null, bubbles = bubbles.toList())

    /** 真机现场：带 185x190@304,1419，本图拼接系 topH=256 / 源图 1280x1280，下一张高 1280。 */
    private val ghostBand = listOf(304, 1419, 185, 190)

    private fun resolve(
        payload: List<String>,
        nextScene: Scene?,
        band: List<Int> = ghostBand,
        topH: Int = 256,
        ownW: Int = 1280,
        ownH: Int = 1280,
        nextH: Int = 1280
    ) = SeamNextBubbleResolver.resolve(
        payloadNextIds = payload,
        nextScene = nextScene,
        bandLeftPx = band[0], bandTopPx = band[1], bandWidthPx = band[2], bandHeightPx = band[3],
        topHPx = topH,
        ownSourceWidthPx = ownW, ownSourceHeightPx = ownH,
        nextSourceHeightPx = nextH
    )

    @Test
    fun `正向顺序 - 下一张还没翻 - 原样返回 payload`() {
        val payload = listOf("c0")
        assertEquals(payload, resolve(payload, nextScene = null))
    }

    @Test
    fun `场景认识 payload 的 id 时不做几何解析`() {
        val payload = listOf("c0")
        val nextScene = scene(
            bubble("c0", x = 24f, y = 0f, w = 17f, h = 4f),
            bubble("b1", x = 34f, y = 21f, w = 37f, h = 20f)
        )
        assertEquals(payload, resolve(payload, nextScene))
    }

    @Test
    fun `倒序现场 - payload 指向不存在的 c0 - 几何命中顶边碎片 b0`() {
        // b0 = mt34 自己 OCR 出的顶边截断泡（「日记里」那块，中心 (33.16, 2.27)）
        // b1 = 页面中部的正常气泡（「我现在应该…」，中心 y=31.9，不该被摘）
        val nextScene = scene(
            bubble("b0", x = 24.53f, y = 0f, w = 17.26f, h = 4.53f),
            bubble("b1", x = 34.06f, y = 21.71f, w = 37.34f, h = 20.46f)
        )
        assertEquals(listOf("b0"), resolve(listOf("c0"), nextScene))
    }

    @Test
    fun `带完全落在本图内时不改 payload`() {
        // band 1419+190-256 = 1353 > 1280 会越缝；这里把带压回本图内（越缝深度 ≤ 0）。
        val band = listOf(304, 1200, 185, 200) // 1200+200-256 = 1144 < 1280
        val payload = listOf("c0")
        val nextScene = scene(bubble("b0", x = 24.53f, y = 0f, w = 17.26f, h = 4.53f))
        assertEquals(payload, resolve(payload, nextScene, band = band))
    }

    @Test
    fun `几何不命中任何气泡时维持 payload（宁可多登记不误伤）`() {
        val payload = listOf("c0")
        val nextScene = scene(bubble("b1", x = 34.06f, y = 21.71f, w = 37.34f, h = 20.46f))
        assertEquals(payload, resolve(payload, nextScene))
    }

    @Test
    fun `多个碎片都落在带投影内时全部解析`() {
        // 越缝深度 73px → 投影到下一张图 5.7%；两条顶边碎片（上下紧挨）中心都在带内。
        val nextScene = scene(
            bubble("b0", x = 24f, y = 0f, w = 17f, h = 2.5f),
            bubble("b2", x = 26f, y = 2.8f, w = 15f, h = 2.5f),
            bubble("b1", x = 34f, y = 21f, w = 37f, h = 20f)
        )
        assertEquals(listOf("b0", "b2"), resolve(listOf("c0", "c1"), nextScene))
    }

    @Test
    fun `下一张图源高不同（分母换下一张图高）时投影正确`() {
        // 越缝 73px，下一张图高 2560 → 投影底 = 73/2560*100 ≈ 2.85%：
        // b0（中心 y=1.2）命中；b2（中心 y=4.05）在投影外。
        val nextScene = scene(
            bubble("b0", x = 24f, y = 0f, w = 17f, h = 2.4f),
            bubble("b2", x = 26f, y = 2.6f, w = 15f, h = 2.9f)
        )
        assertEquals(listOf("b0"), resolve(listOf("c0"), nextScene, nextH = 2560))
    }
}
