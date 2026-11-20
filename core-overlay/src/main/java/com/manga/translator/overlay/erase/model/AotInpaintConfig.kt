package com.manga.translator.overlay.erase.model

import android.graphics.Bitmap

/**
 * AOT 漫画擦字模型的常量与开关（2026-11-20）。
 *
 * 全部阈值集中在这里：ROI 规划、预算、尺寸闸门都由这些常量驱动，
 * 调参时只改本文件，并同步 bump [cfgVersion]（缓存键带这个串，否则旧贴片不会失效）。
 */
data class AotInpaintConfig(
    /** 打包进库模块 assets 的模型路径。 */
    val assetPath: String = "aot/aot-fp16.onnx",
    /** 复制到 filesDir 后的文件名。 */
    val modelFileName: String = "aot-fp16.onnx",
    /** filesDir 下的模型目录。 */
    val modelDirName: String = "aot_models",
    /** 小于这个字节数就认为模型没复制完（与 Paddle 的判据一致）。 */
    val minModelBytes: Long = 1_000_000L,

    /** 输入边长必须补齐到这个值的倍数；AOT 内部有 stride 上下采样。 */
    val padMultiple: Int = 32,
    /**
     * 最小边长：太小则补到该边长。实测 33x33（pad 到 64）会让 AOT 直接失败，
     * 97x97（pad 到 128）正常 —— 取 128 作为安全下限。
     */
    val minSidePx: Int = 128,
    /**
     * 单边上限，超过就跳过模型（不做切块）。
     *
     * 2026-11-20 从 640 放宽到 800：真实韩漫截图上的气泡行框并集实测就是
     * 627x597 / 670x330，640 会把它们全拦掉 —— 闸门形同「真机上永不启用模型」。
     * 探针里 650x620 与 694x354 都能正常推理。
     */
    val maxSidePx: Int = 800,
    /** 面积上限，防止峰值内存过高。300k 同样拦掉了真实气泡（627×597=374k），放到 520k。 */
    val maxAreaPx: Int = 520_000,
    /** 长宽比上限，窄条交给既有快速贴片。 */
    val maxAspect: Float = 4.0f,
    /** ROI 在内容框外扩的像素，不小于清理图贴片的 10px。 */
    val roiPadPx: Int = 12,

    /**
     * mask 填充方式（三种都实测过，见 [AotMaskFill]）。
     *
     * 当前默认 [AotMaskFill.INK_DILATED]：只挖笔画 + 膨胀 5px。
     * 逐行整块与整矩形都因为洞太大，补出灰块或条纹伪影（2026-11-20 两张真实韩漫截图）。
     */
    val maskFill: AotMaskFill = AotMaskFill.INK_DILATED,

    /** ORT 线程数；页面级另有预算闸门。 */
    val intraOpThreads: Int = 4,
    /** 本页模型推理预算。 */
    val pageBudgetMs: Long = 2_500L,
    /** 本页最多用模型处理几个气泡。 */
    val maxBubblesPerPage: Int = 8,
    /** 单气泡软上限：超过则本页剩余气泡不再尝试模型。 */
    val softLimitMs: Long = 600L,

    /**
     * 模型输入值域。AOT-GAN 官方推理用 [-1,1]，但本模型是第三方 fp16 转换，
     * 必须在探针里 A/B 确认后写死（[AotInputScale]）。
     */
    val inputScale: AotInputScale = AotInputScale.NEG_ONE_TO_ONE,

    /** 缓存键里的配置版本；改任何影响输出的常量都要 bump。 */
    val cfgVersion: String = "model_v3_ink_mask"
)

enum class AotInputScale {
    /** `v = pixel / 255 * 2 - 1` */
    NEG_ONE_TO_ONE,

    /** `v = pixel / 255` */
    ZERO_TO_ONE,

    /**
     * `v = pixel`（0..255）。
     * 探针实测证据：同一张白底图喂 [-1,1] 与 [0,1] 时，模型输出的 min/max/mean
     * **完全相同**（0.612）—— 只有「模型内部会先除以 255」才可能复现这个现象，
     * 因此正确口径是直接喂 0..255。
     */
    ZERO_TO_255
}

/** 一次推理的结果；[bitmap] 是「mask 外已还原为原图」的成品。 */
data class AotInpaintResult(
    val bitmap: Bitmap,
    val inputWidth: Int,
    val inputHeight: Int,
    val paddedWidth: Int,
    val paddedHeight: Int,
    val inferMs: Long,
    val outputShape: String,
    val maskedPixels: Int,
    /** 模型原始输出（未做值域换算）的最小值/最大值/均值，用于确定值域口径。 */
    val rawMin: Float = 0f,
    val rawMax: Float = 0f,
    val rawMean: Float = 0f
)
