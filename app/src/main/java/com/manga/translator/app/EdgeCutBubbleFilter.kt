package com.manga.translator.app

import com.manga.translator.translate.Bubble

/**
 * 屏幕边缘截断气泡（2026-11-04）。
 *
 * ## 为什么
 *
 * 实时截图只有**当前视野**：跨出屏幕上下边缘的气泡在 OCR 里只剩半句，翻出来必然是
 * 半句译文（「实时截图的截页问题」）。SmartStitch 那类工具能重切是因为它有完整原图；
 * 截屏没有，所以只能等用户滚动后「下一帧完整了」再翻。
 *
 * ## 做法
 *
 * 内容框贴到截图上下边缘（[EDGE_MARGIN_PERCENT] 以内）的气泡**整块延后**：
 * 本帧不擦、不翻、不画，原文保持原样；用户滚动后再点一次悬浮球，这一帧完整了自然就翻。
 * 代价是滚动前底部那句暂时是原文 —— 比在屏幕上画半句译文好。
 *
 * ## 判定用内容框
 *
 * 用 [Bubble.contentY] / [Bubble.contentH]（字形区），不用 `x/y/w/h`（排版框/盖板框，
 * 每侧有外扩）—— 后者会把「刚好贴着边缘的完整气泡」误判成截断。
 *
 * 纯 Kotlin，可 JVM 单测。
 */
object EdgeCutBubbleFilter {

    /** 内容框距上/下边缘小于图高的这个比例（%）就算截断。 */
    const val EDGE_MARGIN_PERCENT = 0.5f

    data class Result(
        val kept: List<Bubble>,
        val deferred: List<Bubble>
    )

    fun filter(bubbles: List<Bubble>): Result {
        if (bubbles.isEmpty()) return Result(emptyList(), emptyList())
        val kept = ArrayList<Bubble>(bubbles.size)
        val deferred = ArrayList<Bubble>()
        bubbles.forEach { bubble ->
            if (isEdgeCut(bubble)) deferred += bubble else kept += bubble
        }
        return Result(kept = kept, deferred = deferred)
    }

    /**
     * 内容框是否贴到截图的上/下边缘。
     *
     * 只判上下：横向越界通常不是「被屏幕切断」（漫画页左右留白），而且横向截断的
     * 文字 OCR 也读不全，交给「读不出就别动」那条规则处理。
     */
    fun isEdgeCut(bubble: Bubble): Boolean {
        val top = bubble.contentY
        val bottom = bubble.contentY + bubble.contentH
        return top <= EDGE_MARGIN_PERCENT || bottom >= 100f - EDGE_MARGIN_PERCENT
    }
}
