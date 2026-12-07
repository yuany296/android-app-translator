package com.manga.translator.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.manga.translator.app.ui.theme.MtColors
import com.manga.translator.store.SentenceTranslation

/**
 * 查找并替换译文（2026-12-06，用户要求「不想留着错误的术语在历史记录里」）。
 *
 * 数据面在 [SentenceTranslationRepository.replaceInTranslations]（句子表 = 界面上
 * 看到的和实际生效的是同一份数据）；这里只负责收集查找/替换词、用同一套口径预览
 * 会改到哪些句子，确认后交给宿主落库。
 */

/** 替换预览的高亮段（纯数据，便于单测；组合层才转成 AnnotatedString）。 */
internal data class ReplacePreviewSegment(
    val text: String,
    val isReplacement: Boolean
)

/**
 * 新译文里把换上的词标出来（纯函数，便于单测）。
 *
 * 替换词是用户刚敲进去的字面文本，所以直接按字面找（不区分大小写没有意义：
 * 插进去的就是这个写法）；最多标 [maxReplacementHighlights] 处，超出的照常拼接
 * 文本只是不再高亮 —— 与既有 `highlight()` 的封顶思路一致，长句不拖输入框。
 */
internal fun buildReplacementSegments(
    newText: String,
    replacement: String,
    maxHighlights: Int = MAX_REPLACEMENT_HIGHLIGHTS
): List<ReplacePreviewSegment> {
    if (replacement.isEmpty()) {
        return listOf(ReplacePreviewSegment(newText, isReplacement = false))
    }
    val segments = mutableListOf<ReplacePreviewSegment>()
    var cursor = 0
    var hits = 0
    while (hits < maxHighlights) {
        val index = newText.indexOf(replacement, cursor)
        if (index < 0) break
        if (index > cursor) segments += ReplacePreviewSegment(newText.substring(cursor, index), false)
        segments += ReplacePreviewSegment(newText.substring(index, index + replacement.length), true)
        cursor = index + replacement.length
        hits += 1
    }
    if (cursor < newText.length) {
        segments += ReplacePreviewSegment(newText.substring(cursor), false)
    }
    return segments
}

/** 预览列表最多展开多少句；其余只报数（替换时会全部处理）。 */
internal const val REPLACE_PREVIEW_LIMIT = 20
private const val MAX_REPLACEMENT_HIGHLIGHTS = 20

/**
 * 原译文里把命中的查找词标出来（纯函数，便于单测）。
 *
 * 与落库/界面搜索同一口径：不区分大小写、字面匹配；最多标 20 处（超出的照常拼接
 * 文本只是不再高亮）。预览必须同时给出「为什么命中」，不然「替换为」留空删词时，
 * 新译文里看不到命中词，看起来就像误命中（2026-12-06 用户反馈）。
 */
internal fun buildQuerySegments(
    text: String,
    query: String,
    maxHighlights: Int = MAX_REPLACEMENT_HIGHLIGHTS
): List<ReplacePreviewSegment> {
    if (query.isEmpty()) {
        return listOf(ReplacePreviewSegment(text, isReplacement = false))
    }
    val segments = mutableListOf<ReplacePreviewSegment>()
    var cursor = 0
    var hits = 0
    while (hits < maxHighlights) {
        val index = text.indexOf(query, cursor, ignoreCase = true)
        if (index < 0) break
        if (index > cursor) segments += ReplacePreviewSegment(text.substring(cursor, index), false)
        segments += ReplacePreviewSegment(text.substring(index, index + query.length), true)
        cursor = index + query.length
        hits += 1
    }
    if (cursor < text.length) {
        segments += ReplacePreviewSegment(text.substring(cursor), false)
    }
    return segments
}

/** 原译文行：命中的查找词高亮（与搜索命中同配色）。 */
internal fun buildQueryAnnotated(text: String, query: String) =
    buildAnnotatedString {
        buildQuerySegments(text, query).forEach { segment ->
            if (segment.isReplacement) {
                withStyle(SpanStyle(color = MtColors.BrandInk, background = MtColors.BrandTint)) {
                    append(segment.text)
                }
            } else {
                append(segment.text)
            }
        }
    }

/**
 * 预览文本的归一化，与 `SentenceTranslationRepository` 落库口径一致
 * （去首尾空白 + 压缩连续空白）：预览展示什么，替换后就真的是什么。
 */
internal fun normalizeForPreview(text: String): String =
    text.trim().replace(Regex("\\s+"), " ")

/** 替换后这句会变成什么样：换上的词高亮（与搜索命中同配色）。 */
internal fun buildReplacementAnnotated(newText: String, replacement: String) =
    buildAnnotatedString {
        buildReplacementSegments(newText, replacement).forEach { segment ->
            if (segment.isReplacement) {
                withStyle(SpanStyle(color = MtColors.BrandInk, background = MtColors.BrandTint)) {
                    append(segment.text)
                }
            } else {
                append(segment.text)
            }
        }
    }

@Composable
internal fun FindReplaceDialog(
    entries: List<SentenceTranslation>,
    onConfirm: (query: String, replacement: String) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    val trimmedQuery = query.trim()
    // 与落库同一口径：只匹配译文、不区分大小写、字面包含。
    val matches = remember(entries, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            emptyList()
        } else {
            entries.filter { it.translatedText.contains(trimmedQuery, ignoreCase = true) }
        }
    }
    val hiddenCount = (matches.size - REPLACE_PREVIEW_LIMIT).coerceAtLeast(0)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(14.dp))
                .background(MtColors.Surface)
                .padding(18.dp)
        ) {
            Text(
                "查找并替换译文",
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MtColors.TextPrimary
            )
            Text(
                "把全部译文里的错词一次换掉（例如翻译错的术语）。只匹配译文，不区分大小写；" +
                    "替换后的句子按手工修正处理，术语表不会再覆盖它们。",
                fontSize = 11.sp,
                color = MtColors.TextTertiary,
                modifier = Modifier.padding(top = 4.dp)
            )

            FindReplaceField(
                label = "查找（只匹配译文）",
                value = query,
                onValueChange = { query = it }
            )
            FindReplaceField(
                label = "替换为（留空 = 删掉这个词）",
                value = replacement,
                onValueChange = { replacement = it }
            )

            if (trimmedQuery.isEmpty()) {
                Text(
                    "先输入要查找的词",
                    fontSize = 12.sp,
                    color = MtColors.TextTertiary,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Box(modifier = Modifier.weight(1f))
            } else if (matches.isEmpty()) {
                Text(
                    "没有译文包含「$trimmedQuery」",
                    fontSize = 12.sp,
                    color = MtColors.TextTertiary,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Box(modifier = Modifier.weight(1f))
            } else {
                Text(
                    text = "会改到 ${matches.size} 句：",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MtColors.TextPrimary,
                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    matches.take(REPLACE_PREVIEW_LIMIT).forEach { entry ->
                        ReplacePreviewRow(entry, trimmedQuery, replacement)
                    }
                    if (hiddenCount > 0) {
                        Text(
                            "还有 $hiddenCount 句没列出来，替换时会一起处理",
                            fontSize = 11.sp,
                            color = MtColors.TextTertiary
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                TextButton(
                    enabled = matches.isNotEmpty(),
                    onClick = { onConfirm(trimmedQuery, replacement) }
                ) {
                    Text(
                        text = "替换 ${matches.size} 句",
                        color = if (matches.isEmpty()) MtColors.TextTertiary else MtColors.BrandInk
                    )
                }
            }
        }
    }
}

@Composable
private fun FindReplaceField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit
) {
    Text(
        text = label,
        fontSize = 11.sp,
        color = MtColors.TextSecondary,
        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MtColors.SurfaceMuted)
            .padding(12.dp)
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(fontSize = 14.sp, color = MtColors.TextPrimary),
            cursorBrush = SolidColor(MtColors.Brand),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Text("输入", fontSize = 13.sp, color = MtColors.TextTertiary)
                }
                inner()
            }
        )
    }
}

@Composable
private fun ReplacePreviewRow(entry: SentenceTranslation, query: String, replacement: String) {
    val newText = normalizeForPreview(
        entry.translatedText.replace(query, replacement, ignoreCase = true)
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MtColors.SurfaceMuted)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = entry.originalText,
            fontSize = 11.sp,
            color = MtColors.TextTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        // 原译文 + 命中词高亮：必须让人看得出「这句为什么命中」——
        // 「替换为」留空删词时，新译文里命中词已经不在了（2026-12-06 用户反馈）。
        Text(
            text = buildQueryAnnotated(entry.translatedText, query),
            fontSize = 13.sp,
            color = MtColors.TextPrimary
        )
        Row {
            Text(
                text = "→ ",
                fontSize = 13.sp,
                color = MtColors.TextTertiary
            )
            Text(
                text = buildReplacementAnnotated(newText, replacement),
                fontSize = 13.sp,
                color = MtColors.TextPrimary
            )
        }
    }
}
