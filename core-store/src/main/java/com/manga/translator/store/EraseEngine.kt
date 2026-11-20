package com.manga.translator.store

/**
 * 「擦字引擎」三档（2026-11-20）。
 *
 * 从原来的布尔开关 `browser_inpaint_clean`（清理图开/关）升级而来，原因是多出了第三档
 * 「模型擦字」：用户需要在 OpenCV 与 AOT 漫画模型之间主动切换，并自己对比效果与耗时。
 *
 * 语义映射（两条链路共用这一份定义，避免浏览器与悬浮球各自解释一套）：
 *
 * | 档位 | includeSolid | 建整页清理图 | 复杂背景气泡 |
 * | --- | --- | --- | --- |
 * | [FAST]   | false | 否（旁白除外） | 逐块取色贴片 |
 * | [OPENCV] | true  | 是 | 从清理图裁切 |
 * | [AOT]    | true  | 是（旁白仍靠它） | 模型推理贴片 |
 *
 * AOT 档仍然建整页清理图：旁白、无框文字没有逐行框，模型无处下手，只能靠清理图做底纹。
 * 代价是「OpenCV 0.5s + 模型 N 秒」，这是用户选这一档时明确接受的。
 *
 * 注：这里刻意不引用 `core-overlay` 的 `EraseStrategyPolicy` —— `core-store` 在依赖链
 * 上游看不到渲染层。策略由 app 层用 `when` 映射一次，本类只回答「要不要清理图 / 要不要模型」。
 */
enum class EraseEngine(
    val id: String,
    val label: String,
    /** 设置页下方的一行说明。保持一句话，不做整块卡片。 */
    val hint: String,
    /**
     * 是否出现在设置页下拉里。
     *
     * false = **代码路径与枚举都保留，但用户选不到**。用于「实测不可用但将来可能换模型复用的档位」。
     */
    val selectable: Boolean = true
) {
    FAST("fast", "快速贴片", "最快，复杂背景有色差"),
    OPENCV("opencv", "精细擦字", "OpenCV 整页重画，纯色完美"),

    /**
     * 模型擦字 —— **2026-11-20 撤下**（保留代码路径，下拉里不出现）。
     *
     * 撤下原因（真实韩漫截图实测，三种 mask 策略全试过）：
     * - 行框整块：字擦掉了，但笔画位置留下一排蓝绿竖条纹；
     * - 整块矩形：变成一条横向脏带 / 一大片灰黑色块，且要 5–12 秒；
     * - 只挖笔画：洞最小，反而变成字形鬼影（字看不清了但轮廓还在）。
     *
     * 根因不是调参：AOT 是**生成**式修补，会编出一块「看起来像背景」的纹理，
     * 而我们要的是「和旁边一模一样」。网点这类周期纹理正是它的经典失败区。
     * 端侧可换的更强模型（LaMa / MAT）都是 200MB 起，手机上不现实。
     *
     * 为什么保留枚举值而不是直接删：老设置里可能存着 `browser_erase_engine=aot`，
     * 删了枚举会让读取路径失去对应关系；保留它 + [selectable] = false，
     * 老设置会被 [fromId] 静默回落到默认档，用户不会卡在一个不存在的选项上。
     */
    AOT("aot", "模型擦字", "复杂背景最好，较慢", selectable = false);

    /** 是否建整页清理图（= 旧布尔 `browser_inpaint_clean` 的语义）。 */
    val needsCleanedImage: Boolean
        get() = this != FAST

    /** 是否让复杂背景气泡走 AOT 推理。 */
    val usesModel: Boolean
        get() = this == AOT

    companion object {
        /** 默认档：与旧默认 `browser_inpaint_clean = true` 对齐，老用户升级后观感不变。 */
        val DEFAULT = OPENCV

        /** 设置页下拉可选的档位（AOT 已撤下，见枚举注释）。 */
        fun selectableEntries(): List<EraseEngine> = entries.filter { it.selectable }

        fun fromId(value: String?): EraseEngine {
            val normalized = value?.trim()?.lowercase()
            val found = entries.firstOrNull { it.id == normalized } ?: DEFAULT
            // 已撤下的档位读到就回落默认：老设置不能把界面推进一个不存在的选项。
            return if (found.selectable) found else DEFAULT
        }
    }
}
