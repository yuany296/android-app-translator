package com.manga.translator.translate

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaddleOcrBlockMergerTest {

    @Test
    fun mergesHorizontalWordFragmentsIntoLine() {
        // 同一行被拆成多个短块（模拟 PaddleOCR 对韩文空格的断裂）
        val blocks = listOf(
            tb(0, "뭔가에", 100f, 100f, 220f, 160f),
            tb(1, "확", 240f, 100f, 300f, 160f),
            tb(2, "꽂혀본", 320f, 100f, 460f, 160f),
            tb(3, "적", 480f, 100f, 540f, 160f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertTrue(merged[0].text.contains("뭔가에"))
        assertTrue(merged[0].text.contains("확"))
        assertTrue(merged[0].text.contains("꽂혀본"))
        assertTrue(merged[0].text.contains("적"))
    }

    @Test
    fun mergesTwoLinesIntoParagraph() {
        // 两行属于同一句对白，应该合并为一个带换行的块
        val blocks = listOf(
            tb(0, "뭔가에 확 꽂혀본 적", 100f, 100f, 600f, 160f),
            tb(1, "있는가?", 300f, 180f, 520f, 240f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertTrue(merged[0].text.contains("뭔가에"))
        assertTrue(merged[0].text.contains("있는가"))
    }

    @Test
    fun dedupesNearDuplicateOcrVariantsBeforeParagraphMerge() {
        // 真机 pageHash ca9603cd…：同一句被识别成「正确两行」和「错字单行」两版，
        // 旧逻辑把两版并进同一段 → 译文重复两遍。这里只保留更可信的两行版本。
        val correct = tb(0, "지금 물어야겠어?\n조용히 따라오기나 해.", 100f, 100f, 600f, 220f)
        val garbled = tb(1, "지금 물어아겼어? 조용히 따리오기나 해.", 100f, 100f, 600f, 160f)
        val merged = PaddleOcrBlockMerger.mergeBlocks(listOf(correct, garbled), 1080, 2400)
        assertEquals(1, merged.size)
        assertTrue(merged[0].text.contains("\n"))
        assertEquals("지금 물어야겠어?\n조용히 따라오기나 해.", merged[0].text)
    }

    @Test
    fun keepsDifferentTextBlocksWhenGeometryDoesNotOverlap() {
        val upper = tb(0, "오늘은 날씨가 좋네요", 100f, 100f, 600f, 160f)
        val lower = tb(1, "내일은 비가 온대요", 100f, 200f, 600f, 260f)
        val merged = PaddleOcrBlockMerger.mergeBlocks(listOf(upper, lower), 1080, 2400)
        assertEquals(2, merged.size)
    }

    @Test
    fun doesNotMergeAcrossInternalStitchSeam() {
        // 拼接图内部切缝（seamBottomPx=170）两侧的两行：几何上很近，但不能并成一段。
        val upper = tb(0, "上半句台词", 100f, 100f, 600f, 160f)
        val lower = tb(1, "下半句台词", 100f, 180f, 600f, 240f)
        val merged = PaddleOcrBlockMerger.mergeBlocks(
            blocks = listOf(upper, lower),
            imageWidth = 1080,
            imageHeight = 1000,
            seamBottomPx = 170
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun mergesTwoLinesOnSameSideOfInternalSeam() {
        val upper = tb(0, "上半句台词", 100f, 100f, 600f, 160f)
        val lower = tb(1, "下半句台词", 100f, 180f, 600f, 240f)
        val merged = PaddleOcrBlockMerger.mergeBlocks(
            blocks = listOf(upper, lower),
            imageWidth = 1080,
            imageHeight = 1000,
            seamBottomPx = 500
        )
        assertEquals(1, merged.size)
    }

    @Test
    fun isolatesLineTouchingInternalSeam() {
        // 下块顶边贴缝（168 vs 170，容差 3.6）：是被切开的半行，不能并进上一段。
        val upper = tb(0, "上半句台词", 100f, 100f, 600f, 160f)
        val lower = tb(1, "贴缝半行", 100f, 168f, 600f, 228f)
        val merged = PaddleOcrBlockMerger.mergeBlocks(
            blocks = listOf(upper, lower),
            imageWidth = 1080,
            imageHeight = 1000,
            seamBottomPx = 170
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun doesNotMergeLineCutByPageEdge() {
        // 第二行贴着图像底边（bottom == imageHeight），是被切片切开的半行：
        // 即使行距/对齐都满足，也不能并进上一段（留给接缝配对）。
        val blocks = listOf(
            tb(0, "上半句台词", 100f, 100f, 600f, 160f),
            tb(1, "被切开的半行", 300f, 180f, 520f, 240f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 240)
        assertEquals(2, merged.size)
    }

    @Test
    fun doesNotMergeLineCutByTopEdge() {
        // 第一行贴着图像顶边（top == 0）：同样是被上一张图切开的下半行，不能并进下一段。
        val blocks = listOf(
            tb(0, "被切开的半行", 300f, 0f, 520f, 60f),
            tb(1, "下半句台词", 300f, 80f, 520f, 140f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(2, merged.size)
    }

    @Test
    fun normalParagraphStillMergesWhenFarFromPageEdge() {
        val blocks = listOf(
            tb(0, "上半句台词", 100f, 100f, 600f, 160f),
            tb(1, "下半句台词", 300f, 180f, 520f, 240f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertTrue(merged[0].text.contains("上半句"))
        assertTrue(merged[0].text.contains("下半句"))
    }

    @Test
    fun keepsFarApartBlocksSeparate() {
        // 三个不相关的文本块不应被合并
        val blocks = listOf(
            tb(0, "뭔가에", 100f, 100f, 220f, 160f),
            tb(1, "단순히", 400f, 800f, 560f, 860f),
            tb(2, "재밌네", 300f, 1800f, 500f, 1900f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(3, merged.size)
    }

    @Test
    fun singleBlockKeepsPolygon() {
        // 单块：四边形直接透传，渲染层可以用它把斜排遮罩一起倾斜。
        val quad = listOf(QuadPoint(0f, 0f), QuadPoint(100f, 10f), QuadPoint(100f, 60f), QuadPoint(0f, 50f))
        val blocks = listOf(
            tb(0, " tilted ", 0f, 0f, 100f, 60f).copy(polygon = quad)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertEquals(quad, merged[0].polygon)
    }

    @Test
    fun mergedGroupDropsPolygonToAvoidWrongTilt() {
        // 多框合并出来的段落只在**倾角一致**时才保留四边形（2026-10-14）；只要有一框角度不同，
        // 硬带其中一个框的倾角就会让遮罩歪掉 —— 这种情况必须丢掉四边形。
        // （其中一框接近水平时仍走这条老路：单框闸先拒掉，根本进不了渐变分支。）
        val tilted = listOf(QuadPoint(0f, 10f), QuadPoint(100f, 20f), QuadPoint(100f, 70f), QuadPoint(0f, 60f))
        val flat = listOf(QuadPoint(0f, 90f), QuadPoint(100f, 90f), QuadPoint(100f, 150f), QuadPoint(0f, 150f))
        val blocks = listOf(
            tb(0, " first ", 0f, 10f, 100f, 70f).copy(polygon = tilted),
            tb(1, " second ", 0f, 90f, 100f, 150f).copy(polygon = flat)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertEquals(null, merged[0].polygon)
    }

    @Test
    fun mergedGroupWithGradualTiltDropsPolygonPerspectiveReverted() {
        // 2026-11-22 回退记录：当天上午试过「倾角渐变(8~14°)拼透视梯形」，当晚用户反馈
        // 「好多地方都被误认为是有倾斜，图上又没有倾斜」——Paddle 对水平文字的检测框
        // 自带 ±2~5° 噪声，两行的噪声差落进 8~14° 是常事，水平块因此拿到斜四边形。
        // 回退后：spread > 8° 一律丢四边形（本例 11°/2.5° 差 8.5 → null）。
        // 透视梯形只留给宿主的墨迹行带路径（投影角/基线角/3° 死区三道闸）。
        val upper = tbQuad(0, " first ", 0f, 10f, 200f, 70f, angleDeg = 11f)
        val lower = tbQuad(1, " second ", 0f, 92f, 200f, 152f, angleDeg = 2.5f)
        val merged = PaddleOcrBlockMerger.mergeBlocks(listOf(upper, lower), 1080, 2400)
        assertEquals(1, merged.size)
        assertNull(merged[0].polygon)
    }

    @Test
    fun mergedGroupWithConflictingTiltStillDropsPolygon() {
        // 反向守卫不变：倾角差过大（横排一行 + 误并进来的 25° 斜排一行）
        // 仍然丢四边形退回轴对齐。
        val tilted = tbQuad(0, " first ", 0f, 10f, 200f, 70f, angleDeg = 25f)
        val slight = tbQuad(1, " second ", 0f, 92f, 200f, 152f, angleDeg = 5f)
        val merged = PaddleOcrBlockMerger.mergeBlocks(listOf(tilted, slight), 1080, 2400)
        assertEquals(1, merged.size)
        assertNull(merged[0].polygon)
    }

    private fun tb(id: Int, text: String, left: Float, top: Float, right: Float, bottom: Float): TextBlock {
        return TextBlock(
            id = id,
            text = text,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            confidence = 0.9f
        )
    }

    /** 带倾角四边形的块：框仍是轴对齐（分组用），四边形按 [angleDeg] 绕框心旋转。 */
    private fun tbQuad(
        id: Int,
        text: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        angleDeg: Float
    ): TextBlock {
        val centerX = (left + right) / 2f
        val centerY = (top + bottom) / 2f
        val radians = Math.toRadians(angleDeg.toDouble())
        val cos = kotlin.math.cos(radians).toFloat()
        val sin = kotlin.math.sin(radians).toFloat()
        fun rotated(x: Float, y: Float): QuadPoint {
            val dx = x - centerX
            val dy = y - centerY
            return QuadPoint(centerX + dx * cos - dy * sin, centerY + dx * sin + dy * cos)
        }
        return TextBlock(
            id = id,
            text = text,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            confidence = 0.9f,
            polygon = listOf(
                rotated(left, top), rotated(right, top), rotated(right, bottom), rotated(left, bottom)
            )
        )
    }

    // ------------------------------------------------------------------
    // 方向判定的两个方向都要守住（2026-09-30 用户反馈）
    //
    // 症状：横排三行韩文被当成竖排，原文在翻译前就被按**列序**打乱 ——
    // 译文成了「捕, 追术教导技将它NPC唯一的那」。
    //
    // 根因：`mergeGroupToBlock` 过去只用 `isVerticalBlock(sorted.first())`（宽高比 ≥1.15）
    // 决定拼接顺序；横排三行合成的大框就能满足这个松阈值。
    //
    // 所以这组测试必须**同时**覆盖：
    //   · 横排多行 → 按行从上到下、不得按列打乱；
    //   · 真竖排（并排的窄列）→ 仍按列、仍右→左。**不能为了修前者而牺牲后者**。
    // ------------------------------------------------------------------

    @Test
    fun threeHorizontalLinesKeepRowMajorReadingOrder() {
        // 复现用户那个气泡：三行横排，行内左→右，行间上→下。
        // 三行横向跨度相近 → 是「Y 方向堆叠」而非「X 方向并排的列」。
        val blocks = listOf(
            tb(0, "그 용을 사냥하는 기술을", 120f, 100f, 620f, 170f),
            tb(1, "가르칠 수 있는 유일한 NPC가", 120f, 190f, 620f, 260f),
            tb(2, "눈 앞의 여자야이라고 했다", 120f, 280f, 620f, 350f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)

        assertEquals("三行横排应合并成一个段落", 1, merged.size)
        assertEquals(
            "必须保持「行内左→右、行间上→下」，不得按列打乱",
            "그 용을 사냥하는 기술을 가르칠 수 있는 유일한 NPC가 눈 앞의 여자야이라고 했다",
            merged[0].text
        )
    }

    @Test
    fun singleWideBlockIsNotTreatedAsVertical() {
        // Paddle 常把整段识别成**一个大块**：宽 500 × 高 210（宽高比 0.42）。
        // 旧阈值 1.15 下这种块不会判竖排，但 1.15 太松 —— 只要块稍高一点就会翻车，
        // 所以这里锁住「宽扁的单块一定走横排」这个语义。
        val blocks = listOf(
            tb(0, "그 용을 사냥하는 기술을 가르칠 수 있는 유일한 NPC가", 120f, 100f, 620f, 310f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        // 单块本来就原样返回；这里断言的是**没有发生列序重排**（原文首尾仍在原位）。
        assertTrue(merged[0].text.startsWith("그 용을"))
        assertTrue(merged[0].text.endsWith("NPC가"))
    }

    @Test
    fun verticalColumnBlocksStillMergeRightToLeft() {
        // 真竖排：两个窄列并排（横向几乎不重叠、纵向高度重叠）→ 仍须合并、仍按右→左。
        // 这条是「不许为了修横排而牺牲真竖排」的守卫。
        val blocks = listOf(
            tb(0, "右列", 300f, 100f, 340f, 300f),
            tb(1, "左列", 250f, 100f, 290f, 300f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals("并排的窄列应合并", 1, merged.size)
        assertEquals("竖排按右→左读", "右列左列", merged[0].text)
    }

    // ------------------------------------------------------------------
    // 行数随块带出（2026-10-03）
    //
    // 合并后的文本用空格连接、**没有换行符**，下游「行高 = 框高 ÷ 行数」只能靠
    // `TextBlock.lineCount`；缺了它行高就退化成整块高度 → 合并阈值放大数倍，
    // 两个独立气泡会被并成一句（真机 `.verify/38_user.logcat` 现场）。
    // ------------------------------------------------------------------

    @Test
    fun mergedParagraphCarriesItsLineCount() {
        val blocks = listOf(
            tb(0, "뭔가에 확 꽂혀본 적", 100f, 100f, 600f, 160f),
            tb(1, "있는가?", 300f, 180f, 520f, 240f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertEquals("两行段落块必须带出 2 行", 2, merged[0].lineCount)
        assertEquals("行高 = 框高 ÷ 行数", 70f, TextLineGeometry.lineHeightPx(merged[0]), 0.01f)
    }

    @Test
    fun mergedVerticalColumnsReportSingleLine() {
        val blocks = listOf(
            tb(0, "右列", 300f, 100f, 340f, 300f),
            tb(1, "左列", 250f, 100f, 290f, 300f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        // 竖排按 1 行处理，与 planner 的 `sourceLineCount = 1` 同口径；
        // 行高走「列宽」分支 —— 合并后拿到的是**两列的并集框**（宽 90），
        // 所以这里量到的是并集宽度而不是单列宽度（40）。
        // 多列竖排块的这点高估由字号闸（min/max 行高 ≥ 0.65）兜住：邻居块的
        // 行高若真是 40，比值 0.44 < 0.65 → 不会合并。
        assertEquals(1, merged[0].lineCount)
        assertEquals(90f, TextLineGeometry.lineHeightPx(merged[0]), 0.01f)
    }

    // ------------------------------------------------------------------
    // 逐行框随块带出（2026-11-21，用户「paddle 这个排版」）
    //
    // 在此之前只有 ML Kit 有 `lineBoxes`，Paddle 合并块只有 `lineCount`，下游拿
    // 「块高 ÷ 行数」当字高 —— 那个高度含行距（`(2×行距 + 字高) ÷ 3`），于是译文
    // 比原文大 1/4、整块顶到气泡上沿，行距也退回渲染层默认值。
    //
    // 口径：**同一行的多个碎片取并集**，自上而下；单行块 / 竖排不产出（老路径不变）。
    // ------------------------------------------------------------------

    @Test
    fun mergedParagraphCarriesPerLineBoxes() {
        val blocks = listOf(
            tb(0, "뭔가에 확 꽂혀본 적", 100f, 100f, 600f, 150f),
            tb(1, "있는가?", 300f, 165f, 520f, 215f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        val boxes = merged[0].lineBoxes
        assertNotNull("多行合并块必须带出逐行框", boxes)
        assertEquals("两行 → 两个行框", 2, boxes!!.size)
        assertArrayEquals("单碎片行 = 原框", floatArrayOf(100f, 100f, 600f, 150f), boxes[0], 0.01f)
        assertArrayEquals("自上而下第二行", floatArrayOf(300f, 165f, 520f, 215f), boxes[1], 0.01f)
        // 字号主口径换成行高中位数：不含行距（块高 115 ÷ 2 = 57.5 才是老口径）。
        assertEquals(50f, TextLayoutMetrics.medianLineBoxDimPx(boxes, false), 0.01f)
        // 行距 = 行框中心距 65 ÷ 行高 50 = 1.3（老路径没有这个值，只能用默认 1.25）。
        assertEquals(1.3f, TextLayoutMetrics.lineSpacingRatio(boxes, false), 0.001f)
    }

    @Test
    fun lineBoxUnionsFragmentsOnTheSameRow() {
        // 同一行被拆成两个碎片（Paddle 常见）：行框取两者并集，不能算成两行。
        val blocks = listOf(
            tb(0, "그 느낌이", 100f, 100f, 300f, 150f),
            tb(1, "훨씬", 320f, 100f, 420f, 150f),
            tb(2, "덜하네.", 100f, 165f, 300f, 215f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertEquals(2, merged[0].lineCount)
        val boxes = merged[0].lineBoxes
        assertNotNull(boxes)
        assertEquals(2, boxes!!.size)
        assertArrayEquals(
            "同行两个碎片取并集",
            floatArrayOf(100f, 100f, 420f, 150f),
            boxes[0],
            0.01f
        )
    }

    @Test
    fun singleLineFragmentGroupCarriesOneLineBox() {
        // 单行块也要带一条行框（= 块框）：气泡常由多个单行块拼成，缺了它们整条气泡
        // 就没有行框，下游退回「块框高 ÷ 行数」（含行距）。
        val blocks = listOf(
            tb(0, "뭔가에", 100f, 100f, 220f, 160f),
            tb(1, "확", 240f, 100f, 300f, 160f),
            tb(2, "꽂혀본", 320f, 100f, 460f, 160f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertEquals(1, merged[0].lineCount)
        val boxes = merged[0].lineBoxes
        assertNotNull("单行合并块必须带一条行框", boxes)
        assertEquals(1, boxes!!.size)
        assertArrayEquals(
            "同一行碎片的并集 = 整行框",
            floatArrayOf(100f, 100f, 460f, 160f),
            boxes[0],
            0.01f
        )
    }

    @Test
    fun singleBlockWithQuadCarriesItsOwnLineBox() {
        // 单个 quad（Paddle 最普遍的形态：一行一个框）→ 行框 = 自己的框。
        val quad = listOf(QuadPoint(0f, 0f), QuadPoint(100f, 10f), QuadPoint(100f, 60f), QuadPoint(0f, 50f))
        val merged = PaddleOcrBlockMerger.mergeBlocks(
            listOf(tb(0, "한 줄", 0f, 0f, 100f, 60f).copy(polygon = quad)),
            1080,
            2400
        )
        assertEquals(1, merged.size)
        assertEquals(1, merged[0].lineBoxes?.size)
    }

    @Test
    fun singleBlockWithoutQuadKeepsLegacyPath() {
        // 没有四边形（远程 OCR）→ 不补行框：块框偏松，补了反而把字号算大。
        val merged = PaddleOcrBlockMerger.mergeBlocks(
            listOf(tb(0, "한 줄", 0f, 0f, 100f, 60f)),
            1080,
            2400
        )
        assertEquals(1, merged.size)
        assertNull("远程 OCR 无四边形时保持老路径", merged[0].lineBoxes)
    }

    @Test
    fun mergedVerticalColumnsHaveNoLineBoxes() {
        val blocks = listOf(
            tb(0, "右列", 300f, 100f, 340f, 300f),
            tb(1, "左列", 250f, 100f, 290f, 300f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertNull("竖排由 lineCount=1 的老路径处理，不产出横排语义的行框", merged[0].lineBoxes)
    }

    // ------------------------------------------------------------------
    // 合并组保留共同倾角（2026-10-14）
    //
    // 用户现场（47 话报纸页）：斜排 ~12° 的标题被合并成一块后，`polygon`/`rotationDeg`
    // 双双丢掉 → 渲染层拿不到倾角，把斜排按水平大块画（盖板 = 整条接缝带，横着盖住原图）。
    // 判据：组内每框都带四边形、倾角一致（偏差 ≤8°）、且落在 2°..60° 内才采信；
    // 不一致 / 缺四边形 / 竖排（≥60°）一律退回轴对齐。
    // ------------------------------------------------------------------

    @Test
    fun keepsTiltForConsistentlyTiltedGroup() {
        val blocks = listOf(
            tbQuad(0, "네 번째 살인미수에서", 188f, 1956f, 900f, 2060f, 12f),
            tbQuad(1, "벗어난 레온 데븐포트", 940f, 1956f, 1207f, 2060f, 12f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1280, 2720)
        assertEquals("同一行的两块应合并", 1, merged.size)
        val polygon = merged[0].polygon
        assertNotNull("倾角一致的合并组必须留下四边形", polygon)
        assertEquals(4, polygon!!.size)
        val angle = PaddleQuadGeometry.rotationDeg(polygon.map { PaddleQuadGeometry.Point(it.x, it.y) })
        assertEquals("倾角必须能从四边形里读出来", 12f, angle, 1.5f)
    }

    @Test
    fun dropsTiltWhenGroupAnglesDisagree() {
        val blocks = listOf(
            tbQuad(0, "一行横排", 100f, 100f, 400f, 160f, 12f),
            tbQuad(1, "另一个角度", 420f, 100f, 700f, 160f, 30f)
        )
        val merged = PaddleOcrBlockMerger.mergeBlocks(blocks, 1080, 2400)
        assertEquals(1, merged.size)
        assertNull("倾角互相矛盾时不能拿其中一个歪掉整块", merged[0].polygon)
    }

    @Test
    fun dropsTiltForVerticalGroupAndMissingQuad() {
        val vertical = listOf(
            tbQuad(0, "右列", 100f, 100f, 400f, 160f, 88f),
            tbQuad(1, "左列", 100f, 180f, 400f, 240f, 88f)
        )
        val mergedVertical = PaddleOcrBlockMerger.mergeBlocks(vertical, 1080, 2400)
        assertEquals(1, mergedVertical.size)
        assertNull("±90° 是书写方向，不是斜排", mergedVertical[0].polygon)

        val mixed = listOf(
            tbQuad(0, "带四边形", 100f, 100f, 400f, 160f, 12f),
            tb(1, "没有四边形", 420f, 100f, 700f, 160f)
        )
        val mergedMixed = PaddleOcrBlockMerger.mergeBlocks(mixed, 1080, 2400)
        assertEquals(1, mergedMixed.size)
        assertNull("任一框缺四边形就不能整体倾斜", mergedMixed[0].polygon)
    }
}
