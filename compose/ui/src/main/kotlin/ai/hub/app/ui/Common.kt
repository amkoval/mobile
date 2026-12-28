package ai.hub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun Chip(status: Label, modifier: Modifier = Modifier) = Chip(status.label, Tone.of(status.code), modifier)

@Composable
internal fun Chip(text: String, tone: Tone, modifier: Modifier = Modifier) {
    val paint = tone.paint(MaterialTheme.colorScheme)
    Text(
        text, modifier.background(paint.back, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        color = paint.text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
    )
}

@Composable
internal fun Act(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Icon(icon, label) }
}

/** The top of a screen. [onBack] null: there is nothing behind it. [onList] null: the list beside it is there, or it has none. */
@Composable
internal fun Head(title: String, onBack: (() -> Unit)?, onList: (() -> Unit)? = null, below: @Composable ColumnScope.() -> Unit = {}, actions: @Composable RowScope.() -> Unit = {}) {
    val bare = onBack == null && onList == null
    Column(Modifier.fillMaxWidth().padding(start = if (bare) 16.dp else 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onList != null) Act(Icons.list, "Show the list", onClick = onList)
            if (onBack != null) Act(Icons.back, "Back", onClick = onBack)
            Text(
                title, Modifier.weight(1f).padding(end = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            actions()
        }
        Column(Modifier.padding(start = if (bare) 0.dp else 12.dp, end = 12.dp), content = below)
    }
}

@Composable
internal fun Section(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(top = 12.dp, bottom = 2.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Quiet(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun Panel(onClick: (() -> Unit)? = null, selected: Boolean = false, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colours = CardDefaults.cardColors(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
    val inside: @Composable ColumnScope.() -> Unit = { Column(Modifier.padding(12.dp), Arrangement.spacedBy(6.dp), content = content) }
    if (onClick == null) Card(modifier.fillMaxWidth(), colors = colours, content = inside) else Card(onClick, modifier.fillMaxWidth(), colors = colours, content = inside)
}

/** A line across the screen on something that is not as it should be. */
@Composable
internal fun Note(text: String, tone: Tone, action: String? = null, onAction: () -> Unit = {}) {
    val paint = tone.paint(MaterialTheme.colorScheme)
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(8.dp), paint.back, paint.text) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
            if (action != null) TextButton(onAction) { Text(action, color = paint.text) }
        }
    }
}

/** In the middle of a screen with nothing in it. */
@Composable
internal fun Empty(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(text, Modifier.widthIn(max = 420.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null) TextButton(onAction) { Text(action) }
    }
}

/** One line of what may be several statements. */
internal fun sentences(vararg parts: String?) = parts.filterNotNull().joinToString(" ") { it.trimEnd('.') + "." }

/** Today only the time, otherwise also the day. An unreadable one as it is. */
internal fun time(text: String, zone: ZoneId = ZoneId.systemDefault(), now: Instant = Instant.now()): String {
    val at = runCatching { Instant.parse(text).atZone(zone) }.getOrNull() ?: return text
    val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(at)
    return if (at.toLocalDate() == now.atZone(zone).toLocalDate()) clock else DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(at) + ", " + clock
}
