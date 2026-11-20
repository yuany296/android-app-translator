package com.manga.translator.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translator.overlay.erase.model.AotInpaintConfig
import com.manga.translator.overlay.erase.model.AotInpaintEngine
import com.manga.translator.overlay.erase.model.AotInputScale
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * AOT 漫画擦字模型的探针基准（2026-11-20，阶段 1）。
 *
 * **不改产品链路**：模型从 filesDir 读（用 `run-as` 复制进去），不进 APK assets。
 * 所有输出同时写 `files/aot-probe/result.txt`（logcat 在本机偶发抓不到，文件更可靠）。
 *
 * 决策门：**512x384 单次中位数 ≤ 900ms（模拟器 x86）** 才继续。
 *
 * 跑法：
 * ```
 * adb shell "cp <外部路径>/aot-fp16.onnx /data/local/tmp/"
 * adb shell "run-as com.manga.translator.app cp /data/local/tmp/aot-fp16.onnx files/aot-probe/"
 * scripts\run_device_test_safe.bat --class com.manga.translator.app.AotInpaintProbeTest
 * adb shell "run-as com.manga.translator.app cat files/aot-probe/result.txt"
 * ```
 */
@RunWith(AndroidJUnit4::class)
class AotInpaintProbeTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val probeDir: File by lazy {
        File(context.filesDir, "aot-probe").also { it.mkdirs() }
    }

    private fun note(message: String) {
        println(message)
        Log.i(TAG, message)
        runCatching { File(probeDir, "result.txt").appendText(message + "\n") }
    }

    @Test
    fun probeInpaintTiming() {
        runCatching { File(probeDir, "result.txt").delete() }
        val engine = openEngine() ?: return

        val sizes = listOf(
            128 to 96,
            256 to 192,
            384 to 288,
            512 to 384,
            640 to 480,
            800 to 120
        )
        for ((width, height) in sizes) {
            val page = makeSyntheticPage(width, height)
            val mask = makeMask(width, height)
            engine.inpaint(page, mask, AotInputScale.NEG_ONE_TO_ONE)
            val samples = mutableListOf<Long>()
            var outputShape = "?"
            var padded = "?"
            repeat(RUNS_PER_CASE) {
                val startedAt = SystemClock.elapsedRealtime()
                val result = engine.inpaint(page, mask, AotInputScale.NEG_ONE_TO_ONE)
                samples += SystemClock.elapsedRealtime() - startedAt
                if (result != null) {
                    outputShape = result.outputShape
                    padded = "${result.paddedWidth}x${result.paddedHeight}"
                }
            }
            val sorted = samples.sorted()
            note(
                "SIZE ${width}x$height runs=$RUNS_PER_CASE min=${sorted.first()} " +
                    "median=${sorted[sorted.size / 2]} max=${sorted.last()} padded=$padded shape=$outputShape"
            )
            page.recycle()
        }

        probeInputScale(engine)
        probeRealSamples(engine)
        probeNonAlignedSize(engine)
        note("DONE")
    }

    /** 只跑真实截图（不动尺寸矩阵），迭代时用 `--method probeRealSamplesOnly`。 */
    @Test
    fun probeRealSamplesOnly() {
        val engine = openEngine() ?: return
        probeRealSamples(engine)
        note("REAL_DONE")
    }

    /** 加载模型并建会话；失败返回 null（原因已写进结果文件）。 */
    private fun openEngine(): AotInpaintEngine? {
        val internal = File(probeDir, "aot-fp16.onnx")
        val external = File(context.getExternalFilesDir(null), "aot-probe/aot-fp16.onnx")
        note(
            "PROBE dir=${probeDir.absolutePath} exists=${internal.exists()} " +
                "len=${internal.length()} external_exists=${external.exists()}"
        )
        val usable = when {
            internal.exists() && internal.length() >= 1_000_000L -> internal
            external.exists() && external.length() >= 1_000_000L -> external
            else -> {
                note("SKIP model_missing dir=${probeDir.absolutePath}")
                return null
            }
        }
        note("MODEL path=${usable.absolutePath} bytes=${usable.length()}")
        val engine = AotInpaintEngine(
            context,
            AotInpaintConfig(intraOpThreads = 4),
            modelDirOverride = usable.parentFile
        )
        val coldStart = SystemClock.elapsedRealtime()
        val ready = engine.ensureReady()
        note(
            "SESSION cold_ms=${SystemClock.elapsedRealtime() - coldStart} " +
                "ready=$ready reason=${engine.disabledReason()}"
        )
        if (!ready) return null
        val warmStart = SystemClock.elapsedRealtime()
        engine.ensureReady()
        note("SESSION warm_ms=${SystemClock.elapsedRealtime() - warmStart}")
        return engine
    }

    /**
     * 值域与 mask 语义的 2×2×2 组合：同一张网点+文字图各出一张，
     * 人工挑出「文字擦干净 + 网点连续」那一组，再把常量写死。
     */
    private fun probeInputScale(engine: AotInpaintEngine) {
        val width = 512
        val height = 384
        val page = makeSyntheticPage(width, height)
        val mask = makeMask(width, height)
        saveBitmap(page, "in-original.png")
        saveBitmap(maskToBitmap(mask, width, height), "in-mask.png")
        val combos = listOf(
            Triple(AotInputScale.ZERO_TO_255, AotInputScale.NEG_ONE_TO_ONE, false),
            Triple(AotInputScale.ZERO_TO_255, AotInputScale.ZERO_TO_255, false),
            Triple(AotInputScale.ZERO_TO_255, AotInputScale.ZERO_TO_ONE, false),
            Triple(AotInputScale.NEG_ONE_TO_ONE, AotInputScale.NEG_ONE_TO_ONE, false)
        )
        for ((inputScale, outputScale, invert) in combos) {
            val result = engine.inpaint(
                page,
                mask,
                inputScale = inputScale,
                outputScale = outputScale,
                invertMask = invert
            )
            val name = "out-in${inputScale.name.lowercase()}-out${outputScale.name.lowercase()}-inv$invert.png"
            if (result == null) {
                note("COMBO in=$inputScale out=$outputScale invert=$invert failed")
                continue
            }
            saveBitmap(result.bitmap, name)
            note(
                "COMBO in=$inputScale out=$outputScale invert=$invert ms=${result.inferMs} " +
                    "raw=[${fmt(result.rawMin)},${fmt(result.rawMax)}] mean=${fmt(result.rawMean)} file=$name"
            )
            result.bitmap.recycle()
        }
        page.recycle()
    }

    /**
     * 真实截图：**这才是模型该处理的场景**。
     *
     * 纯白 solid 气泡由直填路径处理（像素级正确），永远不该进模型；
     * 这里用用户提供的两张复杂背景（浅色渐变+描边字、半透明红气泡）做素材。
     */
    private fun probeRealSamples(engine: AotInpaintEngine) {
        for (name in listOf("sample-glow", "sample-bubble")) {
            val file = File(probeDir, "$name.jpg")
            if (!file.exists()) {
                note("SAMPLE missing $name path=${file.absolutePath}")
                continue
            }
            val full = android.graphics.BitmapFactory.decodeFile(file.absolutePath) ?: continue
            // 第 1 步：用 ML Kit 拿到**真实文字行框**（等价于链路里的 Bubble.lineBoxes），
            // 不用颜色判据猜 —— 实测在渐变/多彩背景上颜色判据会把整图判成墨迹。
            val lineBoxes = detectLineBoxes(full)
            if (lineBoxes.isEmpty()) {
                note("SAMPLE $name no_text_detected")
                full.recycle()
                continue
            }
            val union = android.graphics.Rect()
            lineBoxes.forEach { union.union(it) }
            val roi = expandBounds(union, 24, full.width, full.height)
            note(
                "SAMPLE $name image=${full.width}x${full.height} lines=${lineBoxes.size} " +
                    "union=$union roi=$roi area=${roi.width() * roi.height()}"
            )
            // 第 2 步：只把这一块送进模型。
            val crop = android.graphics.Bitmap.createBitmap(
                full, roi.left, roi.top, roi.width(), roi.height()
            )
            // 第 3 步：mask = 行框（按行高外扩，覆盖描边与发光）。
            val localBoxes = lineBoxes.map {
                android.graphics.Rect(
                    it.left - roi.left, it.top - roi.top, it.right - roi.left, it.bottom - roi.top
                )
            }
            val mask = makeLineBoxMask(crop.width, crop.height, localBoxes)
            saveBitmap(crop, "$name-crop.png")
            saveBitmap(maskToBitmap(mask, crop.width, crop.height), "$name-mask.png")
            for (outputScale in listOf(
                AotInputScale.NEG_ONE_TO_ONE,
                AotInputScale.ZERO_TO_ONE
            )) {
                val result = engine.inpaint(
                    crop,
                    mask,
                    inputScale = AotInputScale.NEG_ONE_TO_ONE,
                    outputScale = outputScale
                ) ?: continue
                val out = "$name-out${outputScale.name.lowercase()}.png"
                saveBitmap(result.bitmap, out)
                note(
                    "REAL $name roi=${crop.width}x${crop.height} out=$outputScale ms=${result.inferMs} " +
                        "raw=[${fmt(result.rawMin)},${fmt(result.rawMax)}] mean=${fmt(result.rawMean)} file=$out"
                )
                result.bitmap.recycle()
            }
            crop.recycle()
            full.recycle()
        }
    }

    /** 用 ML Kit 韩文识别拿文字行框（这两张素材是韩漫）。 */
    private fun detectLineBoxes(bitmap: Bitmap): List<android.graphics.Rect> {
        return runCatching {
            val recognizer = com.google.mlkit.vision.text.TextRecognition.getClient(
                com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions.Builder().build()
            )
            val image = com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap, 0)
            val result = com.google.android.gms.tasks.Tasks.await(recognizer.process(image))
            val boxes = result.textBlocks.flatMap { block ->
                block.lines.mapNotNull { line -> line.boundingBox }
            }
            runCatching { recognizer.close() }
            note("MLKIT lines=${boxes.size} texts=${result.text.replace("\n", "|").take(60)}")
            boxes
        }.getOrElse { err ->
            note("MLKIT failed ${err.javaClass.simpleName} ${err.message}")
            emptyList()
        }
    }

    /**
     * mask = 行框整块填满，按行高外扩（覆盖描边、外发光、抗锯齿边）。
     * 用整块而不是「框内 ∩ 墨迹」，是因为描边字的高光边比笔画本体宽得多，
     * 墨迹判据漏掉的部分会留成轮廓残影（实测）。
     */
    private fun makeLineBoxMask(
        width: Int,
        height: Int,
        boxes: List<android.graphics.Rect>,
        padRatio: Float = 0.16f
    ): ByteArray {
        val mask = ByteArray(width * height)
        for (box in boxes) {
            val padY = (box.height() * padRatio).roundToInt().coerceAtLeast(2)
            val padX = (padY * 1.2f).roundToInt()
            val left = (box.left - padX).coerceIn(0, width - 1)
            val right = (box.right + padX).coerceIn(left + 1, width)
            val top = (box.top - padY).coerceIn(0, height - 1)
            val bottom = (box.bottom + padY).coerceIn(top + 1, height)
            for (y in top until bottom) {
                for (x in left until right) {
                    mask[y * width + x] = 0xFF.toByte()
                }
            }
        }
        return mask
    }

    /** 墨迹掩码的包围盒；没有墨迹时返回 null。 */
    private fun inkBounds(mask: ByteArray, width: Int, height: Int): android.graphics.Rect? {
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (mask[y * width + x].toInt() == 0) continue
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        if (right < 0) return null
        return android.graphics.Rect(left, top, right + 1, bottom + 1)
    }

    /** 按像素外扩并夹到图像边界。 */
    private fun expandBounds(
        rect: android.graphics.Rect,
        pad: Int,
        width: Int,
        height: Int
    ): android.graphics.Rect = android.graphics.Rect(
        (rect.left - pad).coerceAtLeast(0),
        (rect.top - pad).coerceAtLeast(0),
        (rect.right + pad).coerceAtMost(width),
        (rect.bottom + pad).coerceAtMost(height)
    )

    private fun fmt(value: Float): String = String.format(java.util.Locale.US, "%.3f", value)

    /** 非 32 对齐：确认是否需要 pad。 */
    private fun probeNonAlignedSize(engine: AotInpaintEngine) {
        for (side in listOf(33, 97, 129)) {
            val page = makeSyntheticPage(side, side)
            val mask = makeMask(side, side)
            val result = engine.inpaint(page, mask, AotInputScale.NEG_ONE_TO_ONE)
            note(
                "ALIGN ${side}x$side ok=${result != null} " +
                    "padded=${result?.paddedWidth}x${result?.paddedHeight} ms=${result?.inferMs}"
            )
            result?.bitmap?.recycle()
            page.recycle()
        }
    }

    /** 合成「网点 + 文字」页：网点是 TELEA 最容易糊成灰块的场景，区分度最高。 */
    private fun makeSyntheticPage(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val dot = Paint().apply {
            color = Color.rgb(105, 105, 105)
            isAntiAlias = true
        }
        val step = (min(width, height) / 26).coerceAtLeast(4)
        val radius = (step * 0.28f).coerceAtLeast(1f)
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                canvas.drawCircle(x + step / 2f, y + step / 2f, radius, dot)
                x += step
            }
            y += step
        }
        val text = Paint().apply {
            color = Color.BLACK
            isAntiAlias = true
            textSize = height * 0.20f
        }
        canvas.drawText("漫画", width * 0.08f, height * 0.42f, text)
        canvas.drawText("文字", width * 0.08f, height * 0.72f, text)
        return bitmap
    }

    /** mask 覆盖中间偏左的文字块（模拟 OCR 内容框）。 */
    private fun makeMask(width: Int, height: Int): ByteArray {
        return makeBoxMask(width, height, 0.05f, 0.18f, 0.62f, 0.82f)
    }

    /**
     * 墨迹级 mask：与 `CleanedImageProcessor.buildInkMaskData` 同一判据
     * （16 级/通道粗直方图取众数桶估背景，RGB 欧氏距离 > 40 判为笔画），
     * 再膨胀消除抗锯齿边。只遮笔画，周围纹理留给模型当上下文。
     */
    private fun makeInkMask(bitmap: Bitmap, dilatePx: Int, announce: Boolean = true): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val buckets = 16 * 16 * 16
        val counts = IntArray(buckets)
        val sumR = LongArray(buckets)
        val sumG = LongArray(buckets)
        val sumB = LongArray(buckets)
        for (pixel in pixels) {
            val red = (pixel shr 16) and 0xFF
            val green = (pixel shr 8) and 0xFF
            val blue = pixel and 0xFF
            val bucket = ((red shr 4) shl 8) or ((green shr 4) shl 4) or (blue shr 4)
            counts[bucket]++
            sumR[bucket] += red.toLong()
            sumG[bucket] += green.toLong()
            sumB[bucket] += blue.toLong()
        }
        var best = 0
        for (index in counts.indices) if (counts[index] > counts[best]) best = index
        val samples = counts[best].coerceAtLeast(1)
        val bgR = (sumR[best] / samples).toInt()
        val bgG = (sumG[best] / samples).toInt()
        val bgB = (sumB[best] / samples).toInt()

        val raw = ByteArray(w * h)
        val limit = 30 * 30
        var ink = 0
        for (index in pixels.indices) {
            val pixel = pixels[index]
            val dr = ((pixel shr 16) and 0xFF) - bgR
            val dg = ((pixel shr 8) and 0xFF) - bgG
            val db = (pixel and 0xFF) - bgB
            if (dr * dr + dg * dg + db * db > limit) {
                raw[index] = 0xFF.toByte()
                ink++
            }
        }
        if (announce) {
            note("INK bbox=${bitmap.width}x${bitmap.height} bg=($bgR,$bgG,$bgB) ink=${ink * 100 / (w * h)}%")
        }

        if (dilatePx <= 0) return raw
        val dilated = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (raw[y * w + x].toInt() == 0) continue
                for (dy in -dilatePx..dilatePx) {
                    val ny = y + dy
                    if (ny !in 0 until h) continue
                    for (dx in -dilatePx..dilatePx) {
                        val nx = x + dx
                        if (nx !in 0 until w) continue
                        dilated[ny * w + nx] = 0xFF.toByte()
                    }
                }
            }
        }
        return dilated
    }

    /** 按比例生成矩形 mask（0=保留，255=要补）。 */
    private fun makeBoxMask(
        width: Int,
        height: Int,
        leftRatio: Float,
        topRatio: Float,
        rightRatio: Float,
        bottomRatio: Float
    ): ByteArray {
        val mask = ByteArray(width * height)
        val left = (width * leftRatio).roundToInt().coerceIn(0, width - 1)
        val right = (width * rightRatio).roundToInt().coerceIn(left + 1, width)
        val top = (height * topRatio).roundToInt().coerceIn(0, height - 1)
        val bottom = (height * bottomRatio).roundToInt().coerceIn(top + 1, height)
        for (y in top until bottom) {
            for (x in left until right) {
                mask[y * width + x] = 0xFF.toByte()
            }
        }
        return mask
    }

    private fun maskToBitmap(mask: ByteArray, width: Int, height: Int): Bitmap {
        val pixels = IntArray(width * height) { index ->
            if (mask[index].toInt() != 0) Color.WHITE else Color.BLACK
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun saveBitmap(bitmap: Bitmap, name: String) {
        runCatching {
            File(probeDir, name).outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }.onFailure { note("SAVE_FAILED name=$name err=${it.message}") }
    }

    companion object {
        private const val RUNS_PER_CASE = 5
        private const val TAG = "AOTBENCH"
    }
}
