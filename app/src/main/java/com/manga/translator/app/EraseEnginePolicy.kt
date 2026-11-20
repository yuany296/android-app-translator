package com.manga.translator.app

import com.manga.translator.overlay.EraseStrategyPolicy
import com.manga.translator.store.EraseEngine

/**
 * 三档「擦字引擎」→ 逐气泡擦字策略（2026-11-20）。
 *
 * 放在 app 层是为了保持依赖方向：`core-store`（设置）在依赖链上游看不到 `core-overlay`
 * （渲染/擦字），所以档位枚举只回答「要不要清理图 / 要不要模型」，
 * 具体策略名由这里翻译一次，浏览器链路与悬浮球链路共用同一份，不会各自解释一套。
 *
 * 注意：**全纯色页**的速度优化（`allSolid` → `FAST_ONLY`）不在这里处理，
 * 由调用点自己判断 —— 那是「这一页没有需要纹理恢复的区域」，与用户选的档位无关。
 */
internal fun EraseEngine.toEraseStrategyPolicy(): EraseStrategyPolicy = when (this) {
    EraseEngine.FAST -> EraseStrategyPolicy.FAST_ONLY
    // AOT 档在「模型没接手 / 模型失败」时仍然要用整页清理图兜底，所以策略与 OpenCV 档一致。
    EraseEngine.OPENCV, EraseEngine.AOT -> EraseStrategyPolicy.OPENCV_WHEN_AVAILABLE
}
