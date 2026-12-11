package com.indigo.mobileobservatory.ui.components

import androidx.compose.foundation.background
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
    val inline = remember(block, colors) {
        buildAnnotatedString {
            for (span in block.spans) {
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
    }
    when (block.kind) {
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
