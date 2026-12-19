package com.tessera.mobile.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tessera.mobile.data.TiptapDocument
import kotlinx.serialization.json.JsonObject

/**
 * Clean, lightweight read-only Compose viewer for Tessera desktop Tiptap JSON documents.
 * Renders headings, formatted runs, links (highlighting desktop-only local file links),
 * bullet/ordered/task lists, blockquotes, code blocks, dividers, and horizontally scrollable tables.
 */
@Composable
fun TiptapViewer(
    doc: JsonObject,
    modifier: Modifier = Modifier,
    maxBlocks: Int = Int.MAX_VALUE
) {
    val blocks = remember(doc, maxBlocks) {
        TiptapDocument.toPreviewBlocks(doc).take(maxBlocks)
    }

    if (blocks.isEmpty()) return

    val linkColor = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (block in blocks) {
            when (block) {
                is TiptapDocument.PreviewBlock.Heading -> {
                    val size = when (block.level) {
                        1 -> 20.sp
                        2 -> 18.sp
                        3 -> 16.sp
                        else -> 15.sp
                    }
                    Text(
                        text = buildInlineText(block.runs, linkColor, codeBg, mutedColor),
                        fontSize = size,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        lineHeight = (size.value + 7).sp
                    )
                }

                is TiptapDocument.PreviewBlock.Paragraph -> {
                    if (block.runs.isEmpty()) {
                        Box(modifier = Modifier.height(6.dp))
                    } else {
                        Text(
                            text = buildInlineText(block.runs, linkColor, codeBg, mutedColor),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = 22.sp
                        )
                    }
                }

                is TiptapDocument.PreviewBlock.BulletItem -> {
                    Row(
                        modifier = Modifier.padding(start = (block.depth * 14).dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "•",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = buildInlineText(block.runs, linkColor, codeBg, mutedColor),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = 22.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is TiptapDocument.PreviewBlock.OrderedItem -> {
                    Row(
                        modifier = Modifier.padding(start = (block.depth * 14).dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${block.index}.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = buildInlineText(block.runs, linkColor, codeBg, mutedColor),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = 22.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is TiptapDocument.PreviewBlock.TaskItem -> {
                    Row(
                        modifier = Modifier.padding(start = (block.depth * 14).dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = if (block.checked) "☑" else "☐",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (block.checked) MaterialTheme.colorScheme.primary else mutedColor
                        )
                        Text(
                            text = buildInlineText(
                                block.runs,
                                linkColor,
                                codeBg,
                                mutedColor,
                                forceStrike = block.checked
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (block.checked) mutedColor else MaterialTheme.colorScheme.onSurface,
                            lineHeight = 22.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is TiptapDocument.PreviewBlock.Blockquote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                        )
                        Text(
                            text = buildInlineText(block.runs, linkColor, codeBg, mutedColor),
                            style = MaterialTheme.typography.bodyMedium,
                            color = mutedColor,
                            lineHeight = 21.sp,
                            modifier = Modifier
                                .padding(start = 10.dp, top = 2.dp, bottom = 2.dp)
                                .weight(1f)
                        )
                    }
                }

                is TiptapDocument.PreviewBlock.CodeBlock -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(codeBg)
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        Text(
                            text = block.code,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                TiptapDocument.PreviewBlock.HorizontalRule -> {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }

                is TiptapDocument.PreviewBlock.Table -> {
                    val borderColor = MaterialTheme.colorScheme.outlineVariant
                    val headerBg = MaterialTheme.colorScheme.surfaceVariant
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
                    ) {
                        block.rows.forEachIndexed { rowIdx, cells ->
                            val isHeader = rowIdx == 0 && block.hasHeaderRow
                            Row(
                                modifier = Modifier
                                    .background(if (isHeader) headerBg else Color.Transparent)
                            ) {
                                cells.forEach { cell ->
                                    Text(
                                        text = cell,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .widthIn(min = 76.dp, max = 180.dp)
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    )
                                }
                            }
                            if (rowIdx < block.rows.lastIndex) {
                                HorizontalDivider(color = borderColor)
                            }
                        }
                    }
                }
            }
        }
    }
}

private val SAFE_WEB_LINK_REGEX = Regex("^(https?:|mailto:|tel:)", RegexOption.IGNORE_CASE)

private fun buildInlineText(
    runs: List<TiptapDocument.InlineRun>,
    linkColor: Color,
    codeBg: Color,
    mutedColor: Color,
    forceStrike: Boolean = false
): AnnotatedString = buildAnnotatedString {
    for (run in runs) {
        val href = run.linkHref?.trim()
        val isLocalFile = href?.startsWith("file:", ignoreCase = true) == true
        val isClickableExternal = href != null && !isLocalFile && SAFE_WEB_LINK_REGEX.containsMatchIn(href)
        val decorations = mutableListOf<TextDecoration>()
        if (run.underline || isClickableExternal) decorations.add(TextDecoration.Underline)
        if (run.strike || forceStrike) decorations.add(TextDecoration.LineThrough)
        val combinedDecoration = when (decorations.size) {
            0 -> TextDecoration.None
            1 -> decorations[0]
            else -> TextDecoration.combine(decorations)
        }
        val style = SpanStyle(
            fontWeight = if (run.bold) FontWeight.Bold else null,
            fontStyle = if (run.italic) FontStyle.Italic else null,
            textDecoration = combinedDecoration,
            fontFamily = if (run.code) FontFamily.Monospace else null,
            background = if (run.code) codeBg else Color.Unspecified,
            color = when {
                isLocalFile -> mutedColor
                isClickableExternal -> linkColor
                else -> Color.Unspecified
            }
        )
        if (isClickableExternal) {
            pushLink(androidx.compose.ui.text.LinkAnnotation.Url(url = href!!))
            pushStyle(style)
            append(run.text)
            pop()
            pop()
        } else {
            pushStyle(style)
            append(run.text)
            if (isLocalFile) append(" [桌面文件]")
            pop()
        }
    }
}
