package ai.hub.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as Area
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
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
        text, modifier.background(paint.back, Corner.chip).padding(horizontal = Space.s, vertical = Space.xs),
        color = paint.text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
    )
}

/** Beside the word it stands for: filled while there is something about it, a ring when it is quiet. As high as a line of [style]. */
@Composable
internal fun Dot(tone: Tone, style: TextStyle) = Box(Modifier.height(with(LocalDensity.current) { style.lineHeight.toDp() }), Alignment.Center) {
    val colour = tone.paint(MaterialTheme.colorScheme).mark
    Box(Modifier.size(10.dp).then(if (tone == Tone.QUIET) Modifier.border(2.dp, colour, CircleShape) else Modifier.background(colour, CircleShape)))
}

/** The rounded edge around a field that has buttons inside. */
@Composable
internal fun Framed(focused: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colours = MaterialTheme.colorScheme
    Surface(modifier, Corner.field, colours.surface, border = BorderStroke(if (focused) 2.dp else 1.5.dp, if (focused) colours.primary else colours.outline), content = content)
}

/** What a screen reader calls a field, also when it is no longer empty. */
internal fun Modifier.named(name: String) = semantics { text = AnnotatedString(name) }

/** The inside of a field, with its [name] in it as long as it is [empty]. */
@Composable
internal fun Inside(name: String, empty: Boolean, style: TextStyle, modifier: Modifier, field: @Composable () -> Unit) = Box(Modifier.heightIn(min = Size.target).then(modifier), Alignment.CenterStart) {
    if (empty) Text(name, Modifier.clearAndSetSemantics {}, MaterialTheme.colorScheme.onSurfaceVariant, style = style)
    field()
}

/** What scrolls under its upper edge fades out there, as long as there is [more]. [back]: the colour behind it. */
internal fun Modifier.fadesAbove(back: Color, more: () -> Boolean) = drawWithContent {
    drawContent()
    val high = Space.l.toPx()
    if (more()) drawRect(Brush.verticalGradient(listOf(back, back.copy(alpha = 0f)), 0f, high), size = Area(size.width, high))
}

/** Around something that scrolls to the side: a bar at the bottom and fading edges tell that there is more. */
@Composable
internal fun Modifier.sideways(scroll: ScrollState, back: Color): Modifier {
    val colour = MaterialTheme.colorScheme.outline
    return drawWithContent {
        drawContent()
        val (from, wide) = thumb(scroll.value, scroll.maxValue, size.width) ?: return@drawWithContent
        val fade = Space.xl.toPx()
        val clear = back.copy(alpha = 0f)
        if (scroll.canScrollBackward) drawRect(Brush.horizontalGradient(listOf(back, clear), 0f, fade), size = Area(fade, size.height))
        if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(listOf(clear, back), size.width - fade, size.width), Offset(size.width - fade, 0f), Area(fade, size.height))
        val high = 3.dp.toPx()
        drawRoundRect(colour, Offset(from, size.height - high), Area(wide, high), CornerRadius(high / 2))
    }
}

/** Where the bar starts and how wide it is. Null: all of it is in view. */
internal fun thumb(value: Int, max: Int, width: Float): Pair<Float, Float>? {
    if (max <= 0 || width <= 0f) return null
    val part = width / (width + max)
    return value * part to width * part
}

@Composable
internal fun Act(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Icon(icon, label) }
}

/** The second choice beside a filled button. Material draws its edge so faint that it is hard to see as a button. */
@Composable
fun Outlined(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val colours = MaterialTheme.colorScheme
    OutlinedButton(
        onClick, modifier, enabled, colors = ButtonDefaults.outlinedButtonColors(contentColor = colours.onSurface),
        border = BorderStroke(1.dp, if (enabled) colours.outline else colours.outlineVariant), content = content,
    )
}

/**
 * The top of a screen. [onBack] null: there is nothing behind it. [list]: the button that shows the list, when that is closed.
 * [about]: a short line on it, right under the title. [narrow]: large text gets the whole width, under the buttons.
 */
@Composable
internal fun Head(title: String, onBack: (() -> Unit)?, list: (@Composable () -> Unit)? = null, about: AnnotatedString? = null, narrow: Boolean = false, style: TextStyle = MaterialTheme.typography.titleLarge, below: @Composable ColumnScope.() -> Unit = {}, actions: @Composable RowScope.() -> Unit = {}) {
    val bare = onBack == null && list == null
    val under = narrow && LocalDensity.current.fontScale >= 1.5f
    val name: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(title, Modifier.semantics { heading() }, style = style, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (about != null) Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Column(Modifier.fillMaxWidth().padding(start = if (bare) Space.l else Space.xs, end = Space.xs, top = Space.xs, bottom = Space.xs)) {
        Row(Modifier.heightIn(min = Size.target), verticalAlignment = Alignment.CenterVertically) {
            list?.invoke()
            if (onBack != null) Act(Icons.back, "Back", onClick = onBack)
            if (under) Spacer(Modifier.weight(1f)) else name(Modifier.weight(1f).padding(end = Space.s))
            actions()
        }
        Column(Modifier.padding(start = if (bare) 0.dp else Space.m, end = Space.m)) {
            if (under) name(Modifier)
            below()
        }
    }
}

@Composable
internal fun Section(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(top = Space.m, bottom = Space.xs).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Quiet(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun Panel(onClick: (() -> Unit)? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colours = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    val inside: @Composable ColumnScope.() -> Unit = { Column(Modifier.padding(Space.m), Arrangement.spacedBy(Space.s), content = content) }
    if (onClick == null) Card(modifier.fillMaxWidth(), Corner.card, colours, border = border, content = inside) else Card(onClick, modifier.fillMaxWidth(), shape = Corner.card, colors = colours, border = border, content = inside)
}

/** A line across the screen on something that is not as it should be. */
@Composable
internal fun Note(text: String, tone: Tone, action: String? = null, onAction: () -> Unit = {}) {
    val paint = tone.paint(MaterialTheme.colorScheme)
    Surface(Modifier.fillMaxWidth(), Corner.row, paint.back, paint.text) {
        Row(Modifier.padding(start = Space.m, end = Space.xs).heightIn(min = Size.target), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).padding(vertical = Space.s).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
            if (action != null) TextButton(onAction) { Text(action, color = paint.text) }
        }
    }
}

/** In the middle of a screen with nothing in it. */
@Composable
internal fun Empty(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(Space.xl), Arrangement.spacedBy(Space.s, Alignment.CenterVertically), Alignment.CenterHorizontally) {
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
