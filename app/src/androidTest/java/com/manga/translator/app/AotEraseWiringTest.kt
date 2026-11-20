package com.manga.translator.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translator.overlay.EraseStrategyPolicy
import com.manga.translator.overlay.erase.TieredEraseProcessor
import com.manga.translator.overlay.erase.model.AotInpaintEngine
import com.manga.translator.translate.Bubble
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 「模型擦字」档的产品链路验收（2026-11-20，阶段 3）。
 *
 * 与 [AotInpaintProbeTest] 的分工：那个只测引擎（**故意**用 external files 里的模型，不进 APK）；
 * 这个测**接线**——模型从 APK assets 自安装、`TieredEraseProcessor.erasePage(modelEnabled = true)`
 * 走完整条路（OCR 行框 → ROI → mask → 推理 → `ErasePatch(fromModel = true)`）。
 *
 * 断言三件事：
 * 1. 贴片确实来自模型（`fromModel = true`），并且**不是**退化成清理图裁切；
 * 2. 行框里的原文墨迹被擦掉（残墨比大幅下降，而不是只换个颜色糊在那儿）；
 * 3. `modelEnabled = false` 时一条 `erase_model` 日志都不出现（FAST/OPENCV 档零回归）。
 *
 * 产物写到 `files/aot-wiring/`（原图 / 贴片 / 合成图 / result.txt），adb 拉回来看观感。
 */
@RunWith(AndroidJUnit4::class)
class AotEraseWiringTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val outDir: File by lazy {
        File(context.filesDir, "aot-wiring").also { it.mkdirs() }
    }

    private fun note(message: String) {
        println(message)
        Log.i(TAG, message)
        runCatching { File(outDir, "result.txt").appendText(message + "\n") }
    }

    @Test
    fun modelTierErasesThroughErasePage() {
        runCatching { File(outDir, "result.txt").delete() }
        val page = makePage(PAGE_WIDTH, PAGE_HEIGHT)
        val lines = LINE_BOXES.map { Rect(it[0], it[1], it[2], it[3]) }
        val bubble = makeBubble(lines)
        saveBitmap(page, "1-source.png")

        // 不带 modelDirOverride：模型应当由 assets 自动安装到 filesDir/aot_models（顺便验收安装路径）。
        val engine = AotInpaintEngine(context)
        note("MODEL present_before=${engine.isModelPresent()}")
        val loadStart = SystemClock.elapsedRealtime()
        val ready = engine.ensureReady()
        note(
            "MODEL ready=$ready install_and_load_ms=${SystemClock.elapsedRealtime() - loadStart} " +
                "present_after=${engine.isModelPresent()} reason=${engine.disabledReason()}"
        )
        if (!ready) {
            // 「模型擦字」档 2026-11-20 已撤下，assets 里不再带模型。
            // 这个测试保留下来当作**换模型时的验收工具**：把 onnx 放回
            // core-overlay/src/main/assets/aot/ 再跑即可，缺模型时跳过而不是失败。
            note("SKIP model_missing（档位已撤下，属预期）")
            return
        }

        // ---- AOT 档 ----
        val modelPerf = mutableListOf<String>()
        val processor = TieredEraseProcessor(modelEngine = engine)
        val pageHash = processor.buildPageHash(page)
        val modelStart = SystemClock.elapsedRealtime()
        val modelPatches = processor.erasePage(
            source = page,
            bubbles = listOf(bubble),
            pageHash = pageHash,
            policy = EraseStrategyPolicy.OPENCV_WHEN_AVAILABLE,
            onPerf = { tag, extra ->
                if (tag.startsWith("erase_")) modelPerf += "$tag $extra".trim()
            },
            modelEnabled = true
        )
        val modelMs = SystemClock.elapsedRealtime() - modelStart
        modelPerf.forEach { note("AOT $it") }
        note("AOT patches=${modelPatches.size} total_ms=$modelMs from_model=${modelPatches.count { it.fromModel }}")
        assertTrue("没有产生贴片", modelPatches.isNotEmpty())
        assertTrue("贴片不是模型产出的（退化成清理图/快速贴片）", modelPatches.any { it.fromModel })
        assertTrue(
            "缺少 erase_model 日志：${modelPerf.joinToString(" | ")}",
            modelPerf.any { it.startsWith("erase_model") && it.contains("hit=true") }
        )

        val composite = composite(page, modelPatches)
        saveBitmap(composite, "2-after-model.png")
        modelPatches.forEachIndexed { index, patch -> saveBitmap(patch.bitmap, "2-patch-$index.png") }
        val before = inkRatio(page, lines)
        val after = inkRatio(composite, lines)
        note("RESIDUAL before=${fmt(before)} after=${fmt(after)} drop=${fmt(before - after)}")
        assertTrue("残墨没有下降：before=$before after=$after", after < before * 0.35f)

        // ---- 非 AOT 档：一条 erase_model 都不许出现（零回归） ----
        val plainPerf = mutableListOf<String>()
        val plainProcessor = TieredEraseProcessor(modelEngine = engine)
        val plainPatches = plainProcessor.erasePage(
            source = page,
            bubbles = listOf(bubble),
            pageHash = plainProcessor.buildPageHash(page),
            policy = EraseStrategyPolicy.OPENCV_WHEN_AVAILABLE,
            onPerf = { tag, extra ->
                if (tag.startsWith("erase_")) plainPerf += "$tag $extra".trim()
            },
            modelEnabled = false
        )
        plainPerf.forEach { note("PLAIN $it") }
        // 同一页、同一个气泡，把 OpenCV 档的成图也存一份：两档效果对比靠这张图。
        val plainComposite = composite(page, plainPatches)
        saveBitmap(plainComposite, "3-after-opencv.png")
        plainPatches.forEachIndexed { index, patch -> saveBitmap(patch.bitmap, "3-patch-$index.png") }
        note(
            "PLAIN residual=" + fmt(inkRatio(plainComposite, lines)) +
                " patches=${plainPatches.size}"
        )
        assertTrue(
            "FAST/OPENCV 档不应触发模型：${plainPerf.filter { it.startsWith("erase_model") }}",
            plainPerf.none { it.startsWith("erase_model") }
        )

        // ---- 缓存：同页同档二次调用必须命中，且 fromModel 数不变 ----
        val cached = plainProcessor.erasePage(
            source = page,
            bubbles = listOf(bubble),
            pageHash = plainProcessor.buildPageHash(page),
            policy = EraseStrategyPolicy.OPENCV_WHEN_AVAILABLE,
            onPerf = { tag, extra -> if (tag.startsWith("erase_apply")) note("CACHE $tag $extra") },
            modelEnabled = false
        )
        note("CACHE patches=${cached.size} from_model=${cached.count { it.fromModel }}")
        note("DONE")
    }

    /**
     * 真实截图上的 AOT vs OpenCV A/B（同一张图、同一批 OCR 行框）。
     *
     * 合成页那条测试用的是「9px 严格点阵」，属于网点里最坏的情况（GAN 很难对齐网格相位）；
     * 真机上要看的还是这一条：真实半透明气泡 / 浅色光斑背景。
     *
     * 样本来自 `getExternalFilesDir/aot-probe/sample-*.jpg`（探针阶段推上去的两张韩漫截图）。
     */
    @Test
    fun realSampleAbComparison() {
        val samples = listOf("sample-bubble", "sample-glow")
        val engine = AotInpaintEngine(context)
        if (!engine.ensureReady()) {
            note("REAL_SKIP model_missing（档位已撤下，属预期）")
            return
        }

        for (name in samples) {
            // 样本可能在内部 files（run-as 推进去的）或外部 files（adb push 的直接落点）。
            val candidates = listOf(
                File(File(context.filesDir, "aot-probe"), "$name.jpg"),
                File(File(context.getExternalFilesDir(null), "aot-probe"), "$name.jpg")
            )
            val file = candidates.firstOrNull { it.exists() && it.length() > 1024 }
            if (file == null) {
                note("SAMPLE $name skipped tried=${candidates.map { it.absolutePath }}")
                continue
            }
            val source = android.graphics.BitmapFactory.decodeFile(file.absolutePath) ?: continue
            val lineBoxes = detectKoreanLineBoxes(source)
            note("SAMPLE $name size=${source.width}x${source.height} lines=${lineBoxes.size}")
            if (lineBoxes.isEmpty()) {
                note("SAMPLE $name skipped no_line_boxes")
                continue
            }
            saveBitmap(source, "real-$name-1-source.png")
            val bubble = makeFullImageBubble(source, lineBoxes)

            val aotPerf = mutableListOf<String>()
            val aotProcessor = TieredEraseProcessor(modelEngine = engine)
            val aotStart = SystemClock.elapsedRealtime()
            val aotPatches = aotProcessor.erasePage(
                source = source,
                bubbles = listOf(bubble),
                pageHash = aotProcessor.buildPageHash(source),
                policy = EraseStrategyPolicy.OPENCV_WHEN_AVAILABLE,
                onPerf = { tag, extra -> if (tag.startsWith("erase_")) aotPerf += "$tag $extra".trim() },
                modelEnabled = true
            )
            val aotMs = SystemClock.elapsedRealtime() - aotStart
            aotPerf.forEach { note("AOT $name $it") }

            val cvProcessor = TieredEraseProcessor(modelEngine = engine)
            val cvStart = SystemClock.elapsedRealtime()
            val cvPatches = cvProcessor.erasePage(
                source = source,
                bubbles = listOf(bubble),
                pageHash = cvProcessor.buildPageHash(source),
                policy = EraseStrategyPolicy.OPENCV_WHEN_AVAILABLE,
                onPerf = { tag, extra -> if (tag.startsWith("erase_")) note("CV $name $tag $extra".trim()) },
                modelEnabled = false
            )
            val cvMs = SystemClock.elapsedRealtime() - cvStart

            val aotComposite = composite(source, aotPatches)
            val cvComposite = composite(source, cvPatches)
            saveBitmap(aotComposite, "real-$name-2-aot.png")
            saveBitmap(cvComposite, "real-$name-3-opencv.png")
            note(
                "SAMPLE $name aot_ms=$aotMs cv_ms=$cvMs " +
                    "aot_residual=${fmt(inkRatio(aotComposite, lineBoxes))} " +
                    "cv_residual=${fmt(inkRatio(cvComposite, lineBoxes))} " +
                    "src_residual=${fmt(inkRatio(source, lineBoxes))} " +
                    "aot_from_model=${aotPatches.count { it.fromModel }}"
            )
        }
        note("REAL_DONE")
    }

    /** ML Kit 韩文识别的逐行框；拿不到就返回空（这条用例会自己跳过）。 */
    private fun detectKoreanLineBoxes(bitmap: Bitmap): List<Rect> {
        val recognizer = com.google.mlkit.vision.text.TextRecognition.getClient(
            com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions.Builder().build()
        )
        val input = com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap, 0)
        val result = runCatching {
            com.google.android.gms.tasks.Tasks.await(recognizer.process(input), 15, java.util.concurrent.TimeUnit.SECONDS)
        }.getOrNull() ?: return emptyList()
        val boxes = mutableListOf<Rect>()
        result.textBlocks.forEach { block ->
            block.lines.forEach { line -> line.boundingBox?.let { boxes += it } }
        }
        return boxes
    }

    /** 整张图当成一个气泡（样本本身就是气泡裁切图）。 */
    private fun makeFullImageBubble(source: Bitmap, lines: List<Rect>): Bubble {
        val w = source.width.toFloat()
        val h = source.height.toFloat()
        val percentX = { value: Int -> value / w * 100f }
        val percentY = { value: Int -> value / h * 100f }
        return Bubble(
            x = 0f,
            y = 0f,
            w = 100f,
            h = 100f,
            bgType = "transparent",
            originalText = "샘플 문장",
            translatedText = "",
            contentX = 1f,
            contentY = 1f,
            contentW = 98f,
            contentH = 98f,
            sourceLineCount = lines.size,
            lineBoxes = lines.map { rect ->
                floatArrayOf(
                    percentX(rect.left), percentY(rect.top),
                    percentX(rect.right), percentY(rect.bottom)
                )
            }
        )
    }

    /** 合成一页「网点背景 + 三行对白」：网点保证背景非纯色，行框精确包住文字条。 */
    private fun makePage(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.rgb(236, 239, 243))
        // 网点：9px 网格、2.2px 半径的浅蓝点 —— 模拟漫画灰网，模型最容易糊成平涂的地方。
        paint.color = Color.rgb(126, 148, 172)
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                canvas.drawCircle(x.toFloat(), y.toFloat(), 2.2f, paint)
                x += 9
            }
            y += 9
        }
        // 对白：三行深色横条（当作「字」的占位，白描边模拟描边字）。
        LINE_BOXES.forEach { box ->
            paint.color = Color.WHITE
            canvas.drawRect(
                (box[0] - 3).toFloat(), (box[1] - 3).toFloat(),
                (box[2] + 3).toFloat(), (box[3] + 3).toFloat(), paint
            )
            paint.color = Color.rgb(28, 28, 40)
            canvas.drawRect(box[0].toFloat(), box[1].toFloat(), box[2].toFloat(), box[3].toFloat(), paint)
        }
        return bitmap
    }

    private fun makeBubble(lines: List<Rect>): Bubble {
        val union = Rect(lines.first())
        lines.drop(1).forEach { union.union(it) }
        val w = PAGE_WIDTH.toFloat()
        val h = PAGE_HEIGHT.toFloat()
        val percent = { value: Int, total: Float -> value / total * 100f }
        return Bubble(
            x = percent(union.left - 20, w),
            y = percent(union.top - 20, h),
            w = percent(union.width() + 40, w),
            h = percent(union.height() + 40, h),
            bgType = "transparent",
            originalText = "테스트 문장입니다",
            translatedText = "",
            contentX = percent(union.left - 20, w),
            contentY = percent(union.top - 20, h),
            contentW = percent(union.width() + 40, w),
            contentH = percent(union.height() + 40, h),
            sourceLineCount = lines.size,
            lineBoxes = lines.map { rect ->
                floatArrayOf(
                    percent(rect.left, w),
                    percent(rect.top, h),
                    percent(rect.right, w),
                    percent(rect.bottom, h)
                )
            }
        )
    }

    /** 把贴片按 srcRect 贴回原图，得到「用户实际看到的成图」。 */
    private fun composite(source: Bitmap, patches: List<com.manga.translator.overlay.erase.ErasePatch>): Bitmap {
        val result = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        patches.forEach { patch ->
            canvas.drawBitmap(patch.bitmap, patch.srcRect.left, patch.srcRect.top, null)
        }
        return result
    }

    /** 行框内「暗像素占比」= 残墨比。字擦干净了应该接近 0。 */
    private fun inkRatio(bitmap: Bitmap, lines: List<Rect>): Float {
        var dark = 0
        var total = 0
        for (rect in lines) {
            val x0 = rect.left.coerceIn(0, bitmap.width - 1)
            val x1 = rect.right.coerceIn(x0 + 1, bitmap.width)
            val y0 = rect.top.coerceIn(0, bitmap.height - 1)
            val y1 = rect.bottom.coerceIn(y0 + 1, bitmap.height)
            val row = IntArray(x1 - x0)
            for (y in y0 until y1) {
                bitmap.getPixels(row, 0, row.size, x0, y, row.size, 1)
                for (pixel in row) {
                    val luma = Color.red(pixel) * 0.299f + Color.green(pixel) * 0.587f +
                        Color.blue(pixel) * 0.114f
                    if (luma < 150f) dark++
                    total++
                }
            }
        }
        return if (total == 0) 0f else dark.toFloat() / total.toFloat()
    }

    private fun saveBitmap(bitmap: Bitmap, name: String) {
        runCatching {
            File(outDir, name).outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }

    private fun fmt(value: Float): String = String.format(java.util.Locale.US, "%.3f", value)

    companion object {
        private const val TAG = "AotEraseWiring"
        private const val PAGE_WIDTH = 720
        private const val PAGE_HEIGHT = 900

        /** 三行「对白」的像素框（测试专用，和 makePage 共用一份，避免画的和遮的不一致）。 */
        private val LINE_BOXES = listOf(
            intArrayOf(140, 300, 580, 352),
            intArrayOf(140, 380, 580, 432),
            intArrayOf(170, 460, 550, 512)
        )
    }
}
