package com.indigo.mobileobservatory.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Divider
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.indigo.mobileobservatory.assistant.IrisColumnAlignment
import com.indigo.mobileobservatory.assistant.IrisMarkdownSpan
import com.indigo.mobileobservatory.assistant.IrisMarkdownTable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.assistant.IrisBlockKind
import com.indigo.mobileobservatory.assistant.IrisMarkdownBlock
import com.indigo.mobileobservatory.assistant.parseIrisMarkdown

/** Local, selectable text. Model-supplied links and image references never open or load automatically. */
@Composable
internal fun IrisMarkdownText(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { parseIrisMarkdown(markdown) }
    SelectionContainer(modifier.testTag("iris-markdown")) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            blocks.forEach { IrisMarkdownParagraph(it) }
        }
    }
}

@Composable
private fun IrisMarkdownParagraph(block: IrisMarkdownBlock) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val inline = remember(block.spans, colors) { irisInline(block.spans, colors) }
    when (block.kind) {
        IrisBlockKind.TABLE -> IrisMarkdownGrid(requireNotNull(block.table))
        IrisBlockKind.PARAGRAPH -> Text(inline, style = typography.bodyMedium)
        IrisBlockKind.HEADING -> Text(inline, modifier = Modifier.semantics { heading() },
            fontWeight = FontWeight.Bold, style = when (block.level) {
                1 -> typography.titleLarge
                2 -> typography.titleMedium
                else -> typography.titleSmall
            })
        IrisBlockKind.LIST_ITEM -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(block.marker, style = typography.bodyMedium)
            Text(inline, style = typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
        }
        IrisBlockKind.CODE -> Text(inline, fontFamily = FontFamily.Monospace, style = typography.bodySmall,
            modifier = Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(6.dp))
                .padding(8.dp))
        IrisBlockKind.QUOTE -> Text(inline, style = typography.bodyMedium, color = colors.onSurfaceVariant,
            modifier = Modifier.drawBehind {
                val width = 2.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) width / 2 else size.width - width / 2
                drawLine(colors.outline, Offset(x, 0f), Offset(x, size.height), width)
            }.padding(start = 8.dp))
    }
}

private fun irisInline(spans: List<IrisMarkdownSpan>, colors: ColorScheme) = buildAnnotatedString {
    for (span in spans) {
        withStyle(SpanStyle(
            fontWeight = if (span.bold) FontWeight.Bold else null,
            fontStyle = if (span.italic) FontStyle.Italic else null,
            fontFamily = if (span.code) FontFamily.Monospace else null,
            background = if (span.code) colors.surfaceVariant else Color.Unspecified
        )) { append(span.text) }
        val url = span.url
        if (url != null && span.text != url) {
            withStyle(SpanStyle(color = colors.onSurfaceVariant)) { append(" ($url)") }
        }
    }
}

@Composable
private fun IrisMarkdownGrid(table: IrisMarkdownTable) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val headerStyle = style.copy(fontWeight = FontWeight.SemiBold)
    val rows = remember(table, colors) {
        table.rows.map { row -> row.map { irisInline(it.spans, colors) } }
    }
    val density = LocalDensity.current
    val measure = rememberTextMeasurer()
    val columns = table.alignments.indices
    // Allocate by actual text width. Long names may wrap without squeezing numeric columns.
    val widths = remember(rows, measure, density, style) {
        with(density) {
            val padding = 14.dp.toPx()
            val limit = style.fontSize.toPx() * 7
            columns.map { col ->
                val name = measure.measure(rows.first()[col], headerStyle, maxLines = 1).size.width
                val value = rows.drop(1).maxOfOrNull { measure.measure(it[col], style, maxLines = 1).size.width } ?: 0
                maxOf(name, value).toFloat().coerceAtMost(limit).coerceAtLeast(20.dp.toPx()) + padding
            }
        }
    }
    val alignment = remember(rows, table.alignments) {
        table.alignments.mapIndexed { col, option ->
            when (option) {
                IrisColumnAlignment.START -> TextAlign.Start
                IrisColumnAlignment.CENTER -> TextAlign.Center
                IrisColumnAlignment.END -> TextAlign.End
                IrisColumnAlignment.AUTO -> {
                    val numeric = rows.drop(1).all {
                        val first = it[col].text.firstOrNull()
                        first == null || first.isDigit() || first in "+-−"
                    }
                    if (numeric && col != 0) TextAlign.End else TextAlign.Start
                }
            }
        }
    }
    val shape = RoundedCornerShape(10.dp)
    val line = colors.outline.copy(alpha = .28f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(shape)
        .border(1.dp, line, shape).testTag("iris-table")) {
        if (widths.sum() <= constraints.maxWidth) {
            Column(Modifier.fillMaxWidth().testTag("iris-table-grid")) {
                rows.forEachIndexed { index, row ->
                    val header = index == 0
                    if (!header) Divider(color = line)
                    Row(Modifier.fillMaxWidth()
                        .background(if (header) colors.primary.copy(alpha = .12f) else Color.Transparent)
                        .padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        row.forEachIndexed { col, cell ->
                            Text(cell, modifier = Modifier.weight(widths[col]).padding(horizontal = 6.dp)
                                .then(if (header) Modifier.semantics { heading() } else Modifier),
                                style = if (header) headerStyle else style, textAlign = alignment[col],
                                color = if (header) colors.primary else colors.onSurface)
                        }
                    }
                }
            }
        } else {
            // In narrow windows or large type, keep the label beside each value instead of
            // forcing the observer to scroll a wide table back and forth to identify a target.
            Column(Modifier.fillMaxWidth().testTag("iris-table-records")) {
                val header = rows.first()
                val records = if (rows.size > 1) rows.drop(1) else rows
                records.forEachIndexed { index, row ->
                    if (index > 0) Divider(color = line)
                    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        row.forEachIndexed { col, cell ->
                            val lineText = buildAnnotatedString {
                                if (rows.size > 1 && header[col].isNotEmpty()) {
                                    withStyle(SpanStyle(color = colors.onSurfaceVariant)) { append(header[col]) }
                                    append("  ")
                                }
                                if (cell.isEmpty()) append("—") else append(cell)
                            }
                            Text(lineText, style = if (col == 0) headerStyle else style, color = colors.onSurface)
                        }
                    }
                }
            }
        }
    }
}
