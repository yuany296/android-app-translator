package com.manga.translator.overlay.erase.model

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * AOT 漫画擦字模型（manga-image-translator 的 5.68M 参数版本）的推理封装。
 *
 * 模型签名（实测读出，2026-11-20）：
 * - `image`  float32 `[1,3,H,W]`，H/W 动态
 * - `mask`   float32 `[1,1,H,W]`
 * - `inpainted` float32 `[1,3,H,W]`
 *
 * 设计约束：
 * 1. **ORT 类型不外泄** —— 公开 API 只有 Bitmap/ByteArray，app 的 androidTest 引用本类时
 *    不需要再声明 onnxruntime 依赖（与 `MlKitConfidenceProbeTest` 的坑相反）。
 * 2. 推理串行 —— 两条调用链（悬浮球 / 浏览器）都在 Dispatchers.IO 上跑，
 *    并发开 ORT 线程池会把核打满反而更慢（见 PaddleOcrLocalTextDetector 的并行度注释）。
 * 3. 失败即永久禁用 —— ORT 无法中断已开始的 run，重试只会让每页都卡一次。
 */
class AotInpaintEngine(
    private val context: Context,
    private val config: AotInpaintConfig = AotInpaintConfig(),
    /** 探针专用：直接指定模型目录（external files），绕过 assets 复制。 */
    private val modelDirOverride: File? = null
) {
    private val lock = ReentrantLock()
    private val ortEnv: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var ready: Boolean? = null
    private var disabledReason: String? = null
    private var initMs: Long = 0L

    /** 会话是否已就绪（不会触发加载）。 */
    fun isReady(): Boolean = ready == true

    /** 最近一次加载耗时，供日志使用。 */
    fun lastInitMs(): Long = initMs

    fun disabledReason(): String? = disabledReason

    /** 模型文件是否存在（不建会话，供缓存键与 UI 判断）。 */
    fun isModelPresent(): Boolean = resolveModelFile(installIfMissing = false) != null

    /**
     * 确保会话可用。允许并发调用，内部串行。
     * @return true = 可以推理
     */
    fun ensureReady(): Boolean = lock.withLock { ensureReadyLocked() }

    private fun ensureReadyLocked(): Boolean {
        ready?.let { if (!it) return false }
        session?.let { return true }
        val startedAt = SystemClock.elapsedRealtime()
        val modelFile = resolveModelFile(installIfMissing = true)
        if (modelFile == null) {
            disabledReason = "model_missing"
            ready = false
            initMs = SystemClock.elapsedRealtime() - startedAt
            Log.w(TAG, "aot_engine disabled reason=$disabledReason")
            return false
        }
        return runCatching {
            val options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(config.intraOpThreads.coerceIn(1, 4))
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val created = try {
                ortEnv.createSession(modelFile.absolutePath, options)
            } catch (err: Throwable) {
                options.close()
                throw err
            }
            session = created
            ready = true
            initMs = SystemClock.elapsedRealtime() - startedAt
            Log.i(
                TAG,
                "aot_engine ready model=${modelFile.name} bytes=${modelFile.length()} " +
                    "init_ms=$initMs threads=${config.intraOpThreads}"
            )
            true
        }.getOrElse { err ->
            disabledReason = "session_failed:${err.javaClass.simpleName}"
            ready = false
            initMs = SystemClock.elapsedRealtime() - startedAt
            Log.w(TAG, "aot_engine disabled reason=$disabledReason msg=${err.message}")
            false
        }
    }

    /**
     * 对 [source] 中 [maskData]（0/255，长度必须 = w*h）覆盖的像素做修复。
     *
     * [source] 应当已经是 ROI 裁剪后的位图（本方法不做缩放，只在右侧/下方补边到配置倍数）。
     * 返回的 Bitmap 与 [source] 同尺寸，**mask 以外逐像素等于原图**。
     *
     * @param inputScale 喂给模型的值域
     * @param outputScale 解读模型输出的值域（fp16 转换后可能与输入不一致，故独立）
     * @param invertMask true = 把 mask 反相后再喂模型（适配「1=保留」语义的权重）
     * @param swapRgb true = 通道按 BGR 顺序喂（部分转换脚本按 OpenCV 约定导出）
     * @param clearMaskedRegion true = 把 mask 内像素置 0 再喂（**标准 inpainting 输入**：
     *   `image * (1 - mask)`）。探针实测：不清零时模型把洞内的字当成「已有内容」照抄，
     *   表现就是「字没擦掉、洞内糊成灰块」。
     */
    fun inpaint(
        source: Bitmap,
        maskData: ByteArray,
        inputScale: AotInputScale = config.inputScale,
        outputScale: AotInputScale = inputScale,
        invertMask: Boolean = false,
        swapRgb: Boolean = false,
        clearMaskedRegion: Boolean = true
    ): AotInpaintResult? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        if (maskData.size != source.width * source.height) return null
        val effectiveMask = if (invertMask) {
            ByteArray(maskData.size) { index ->
                if (maskData[index].toInt() == 0) 0xFF.toByte() else 0
            }
        } else {
            maskData
        }
        return lock.withLock {
            if (!ensureReadyLocked()) return null
            val active = session ?: return null
            runCatching {
                runInference(active, source, effectiveMask, inputScale, outputScale, swapRgb, clearMaskedRegion)
            }.getOrElse { err ->
                Log.w(TAG, "aot_inpaint failed: ${err.javaClass.simpleName} ${err.message}")
                null
            }
        }
    }

    @Suppress("LongParameterList")
    private fun runInference(
        active: OrtSession,
        source: Bitmap,
        maskData: ByteArray,
        inputScale: AotInputScale,
        outputScale: AotInputScale,
        swapRgb: Boolean,
        clearMaskedRegion: Boolean
    ): AotInpaintResult? {
        val width = source.width
        val height = source.height
        val multiple = config.padMultiple.coerceAtLeast(1)
        val paddedWidth = alignUp(width, multiple)
        val paddedHeight = alignUp(height, multiple)

        val pixels = IntArray(width * height)
        readPixels(source, pixels)

        var maskedPixels = 0
        for (value in maskData) if (value.toInt() != 0) maskedPixels++
        if (maskedPixels == 0) return null

        val image = FloatArray(3 * paddedWidth * paddedHeight)
        val mask = FloatArray(paddedWidth * paddedHeight)
        val plane = paddedWidth * paddedHeight
        for (y in 0 until paddedHeight) {
            val sy = min(y, height - 1)
            for (x in 0 until paddedWidth) {
                val sx = min(x, width - 1)
                val index = sy * width + sx
                val pixel = pixels[index]
                val offset = y * paddedWidth + x
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                val inRoi = x < width && y < height
                val hole = inRoi && maskData[index].toInt() != 0
                val clear = clearMaskedRegion && hole
                image[offset] = if (clear) 0f else toModelValue(if (swapRgb) blue else red, inputScale)
                image[plane + offset] = if (clear) 0f else toModelValue(green, inputScale)
                image[2 * plane + offset] = if (clear) 0f else toModelValue(if (swapRgb) red else blue, inputScale)
                mask[offset] = if (hole) 1f else 0f
            }
        }

        val startedAt = SystemClock.elapsedRealtime()
        val imageTensor = OnnxTensor.createTensor(
            ortEnv,
            FloatBuffer.wrap(image),
            longArrayOf(1, 3, paddedHeight.toLong(), paddedWidth.toLong())
        )
        val maskTensor = OnnxTensor.createTensor(
            ortEnv,
            FloatBuffer.wrap(mask),
            longArrayOf(1, 1, paddedHeight.toLong(), paddedWidth.toLong())
        )
        val output = try {
            active.run(mapOf(INPUT_IMAGE to imageTensor, INPUT_MASK to maskTensor))
        } finally {
            imageTensor.close()
            maskTensor.close()
        }

        return output.use { result ->
            val inferMs = SystemClock.elapsedRealtime() - startedAt
            val tensor = result.get(0) as? OnnxTensor ?: return null
            val shapeText = tensor.info.shape.joinToString("x")
            val floatBuffer = readFloatBuffer(tensor) ?: return null
            val expected = 3 * paddedWidth * paddedHeight
            if (floatBuffer.capacity() < expected) {
                Log.w(TAG, "aot_inpaint shape_mismatch shape=$shapeText expected=$expected")
                return null
            }

            val outputPixels = IntArray(width * height)
            var rawMin = Float.MAX_VALUE
            var rawMax = -Float.MAX_VALUE
            var rawSum = 0.0
            var rawCount = 0
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val index = y * width + x
                    val offset = y * paddedWidth + x
                    for (channel in 0 until 3) {
                        val raw = floatBuffer.get(channel * plane + offset)
                        if (raw.isFinite()) {
                            if (raw < rawMin) rawMin = raw
                            if (raw > rawMax) rawMax = raw
                            rawSum += raw
                            rawCount++
                        }
                    }
                    if (maskData[index].toInt() == 0) {
                        // mask 外逐像素还原原图：结构上保证不会改坏没被遮罩的区域。
                        outputPixels[index] = pixels[index]
                        continue
                    }
                    val red = fromModelValue(floatBuffer.get(offset), outputScale)
                    val green = fromModelValue(floatBuffer.get(plane + offset), outputScale)
                    val blue = fromModelValue(floatBuffer.get(2 * plane + offset), outputScale)
                    outputPixels[index] = if (swapRgb) {
                        (0xFF shl 24) or (blue shl 16) or (green shl 8) or red
                    } else {
                        (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
                    }
                }
            }
            val cleaned = Bitmap.createBitmap(outputPixels, width, height, Bitmap.Config.ARGB_8888)
            AotInpaintResult(
                bitmap = cleaned,
                inputWidth = width,
                inputHeight = height,
                paddedWidth = paddedWidth,
                paddedHeight = paddedHeight,
                inferMs = inferMs,
                outputShape = shapeText,
                maskedPixels = maskedPixels,
                rawMin = if (rawCount > 0) rawMin else 0f,
                rawMax = if (rawCount > 0) rawMax else 0f,
                rawMean = if (rawCount > 0) (rawSum / rawCount).toFloat() else 0f
            )
        }
    }

    private fun readPixels(source: Bitmap, target: IntArray) {
        val usable = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: source
        } else {
            source
        }
        usable.getPixels(target, 0, usable.width, 0, 0, usable.width, usable.height)
        if (usable !== source) usable.recycle()
    }

    /**
     * ORT Java API 的 floatBuffer 在不同版本里分别是 `FloatBuffer` 与 `Optional<FloatBuffer>`；
     * 这里先用 runCatching 取，取不到再退回解析嵌套数组（兼容旧版与异常形状）。
     */
    private fun readFloatBuffer(tensor: OnnxTensor): FloatBuffer? {
        runCatching { tensor.floatBuffer }.getOrNull()?.let { return it }
        return runCatching {
            @Suppress("UNCHECKED_CAST")
            val value = tensor.value as Array<Array<Array<FloatArray>>>
            val channels = value[0]
            val height = channels[0].size
            val width = channels[0][0].size
            val packed = FloatArray(3 * height * width)
            val plane = height * width
            for (c in 0 until 3) for (y in 0 until height) {
                System.arraycopy(channels[c][y], 0, packed, c * plane + y * width, width)
            }
            FloatBuffer.wrap(packed)
        }.getOrNull()
    }

    private fun toModelValue(channel: Int, scale: AotInputScale): Float = when (scale) {
        AotInputScale.NEG_ONE_TO_ONE -> channel / 255f * 2f - 1f
        AotInputScale.ZERO_TO_ONE -> channel / 255f
        AotInputScale.ZERO_TO_255 -> channel.toFloat()
    }

    private fun fromModelValue(value: Float, scale: AotInputScale): Int {
        if (!value.isFinite()) return 0
        val normalized = when (scale) {
            AotInputScale.NEG_ONE_TO_ONE -> (value + 1f) / 2f
            AotInputScale.ZERO_TO_ONE -> value
            AotInputScale.ZERO_TO_255 -> value / 255f
        }
        return (normalized * 255f).roundToInt().coerceIn(0, 255)
    }

    /**
     * 解析模型文件：外部目录 → filesDir 已复制 → assets 复制。
     * @param installIfMissing false 时只检查不做复制（供 isModelPresent 使用）
     */
    private fun resolveModelFile(installIfMissing: Boolean): File? {
        modelDirOverride?.let { dir ->
            val candidate = File(dir, config.modelFileName)
            if (candidate.exists() && candidate.length() >= config.minModelBytes) return candidate
            return null
        }
        val modelDir = File(context.filesDir, config.modelDirName)
        val target = File(modelDir, config.modelFileName)
        if (target.exists() && target.length() >= config.minModelBytes) return target
        if (!installIfMissing) return null
        return runCatching {
            modelDir.mkdirs()
            val temp = File(modelDir, "${config.modelFileName}.tmp")
            context.assets.open(config.assetPath).use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            if (temp.length() < config.minModelBytes) {
                temp.delete()
                return null
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                return null
            }
            Log.i(TAG, "aot_model_installed path=${target.absolutePath} bytes=${target.length()}")
            target
        }.getOrElse { err ->
            Log.w(TAG, "aot_model_install_failed msg=${err.message}")
            null
        }
    }

    private fun alignUp(value: Int, multiple: Int): Int {
        if (multiple <= 1) return value
        val remainder = value % multiple
        return if (remainder == 0) value else value + (multiple - remainder)
    }

    companion object {
        private const val TAG = "AotInpaintEngine"
        const val INPUT_IMAGE = "image"
        const val INPUT_MASK = "mask"
    }
}
