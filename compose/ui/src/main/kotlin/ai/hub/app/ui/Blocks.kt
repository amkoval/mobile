package ai.hub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** Formatted text. [onLink] gets the address of a link that was chosen: only the host can open it. */
@Composable
internal fun Blocks(blocks: List<Block>, onLink: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { for (block in blocks) One(block, onLink) }
}

@Composable
private fun One(block: Block, onLink: (String) -> Unit) {
    val type = MaterialTheme.typography
    when (block.type) {
        "text" -> Text(words(block.spans.orEmpty(), onLink), style = type.bodyLarge)
        "heading" -> Text(
            words(block.spans.orEmpty(), onLink), Modifier.semantics { heading() },
            style = if (block.level <= 1) type.titleLarge else if (block.level == 2) type.titleMedium else type.titleSmall, fontWeight = FontWeight.SemiBold,
        )
        "code" -> Code(block.text)
        "list" -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.items.orEmpty().forEachIndexed { index, entry ->
                Row {
                    when (val checked = entry.checked) {
                        null -> Text(if (block.ordered) "${block.start + index}. " else "\u2022 ", style = type.bodyLarge)
                        else -> Tick(checked)
                    }
                    Column(Modifier.weight(1f)) { Blocks(entry.blocks, onLink) }
                }
            }
        }
        "quote" -> Row(Modifier.height(IntrinsicSize.Min)) {
            VerticalDivider(Modifier.fillMaxHeight().padding(end = 10.dp), 3.dp)
            Blocks(block.blocks.orEmpty(), onLink)
        }
        "table" -> Column(Modifier.horizontalScroll(rememberScrollState())) {
            Cells(block.head.orEmpty(), FontWeight.SemiBold, onLink)
            for (row in block.rows.orEmpty()) {
                HorizontalDivider(Modifier.width(CELL * block.head.orEmpty().size))
                Cells(row, FontWeight.Normal, onLink)
            }
        }
        "rule" -> HorizontalDivider(Modifier.fillMaxWidth())
        else -> if (block.text.isNotEmpty()) Text(block.text, style = type.bodyLarge)
    }
}

@Composable
internal fun Tick(done: Boolean) {
    // As high as the text beside it.
    val size = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
    Icon(if (done) Icons.done else Icons.todo, if (done) "Done" else "Open", Modifier.padding(end = 6.dp).size(size), if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
}

private val CELL = 170.dp

@Composable
private fun Cells(cells: List<List<Span>>, weight: FontWeight, onLink: (String) -> Unit) = Row {
    for (cell in cells) Text(words(cell, onLink), Modifier.width(CELL).padding(6.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = weight)
}

@Composable
private fun Code(text: String) = Text(
    text.trimEnd('\n'),
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(8.dp)).horizontalScroll(rememberScrollState()).padding(10.dp),
    style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, softWrap = false,
)

@Composable
private fun words(spans: List<Span>, onLink: (String) -> Unit) = words(spans, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.surfaceContainerHigh, onLink)

private fun words(spans: List<Span>, link: Color, code: Color, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    for (span in spans) {
        val style = span.style.orEmpty()
        val drawn = SpanStyle(
            fontWeight = FontWeight.Bold.takeIf { "bold" in style }, fontStyle = FontStyle.Italic.takeIf { "italic" in style },
            fontFamily = FontFamily.Monospace.takeIf { "code" in style }, background = if ("code" in style) code else Color.Unspecified,
            textDecoration = TextDecoration.LineThrough.takeIf { "strike" in style },
        )
        val url = span.link
        if (url == null) withStyle(drawn) { append(span.text) }
        else withLink(LinkAnnotation.Clickable(url, TextLinkStyles(drawn.copy(color = link, textDecoration = TextDecoration.Underline))) { onLink(url) }) { append(span.text) }
    }
}
