package ai.hub.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt

/** Opens or closes the list. Beside a conversation there is one for each, in different places. */
@Composable
internal fun ListButton(look: Look, label: String, onClick: () -> Unit) {
    val here = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (look.handOver) here.requestFocus()
        look.handOver = false
    }
    DisposableEffect(Unit) { onDispose { look.onButton = false } }
    IconButton(onClick, Modifier.focusRequester(here).onFocusChanged { look.onButton = it.isFocused }) { Icon(Icons.list, label) }
}

/** The list over the conversation, which waits behind it. Escape, Back and a tap beside it close it. */
@Composable
internal fun ListOver(look: Look, title: String, room: Dp, onClose: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val limits = listLimits(room, density.fontScale, beside = false)
    val close by rememberUpdatedState(onClose)
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        // A window of Android starts with the text size of the system again.
        CompositionLocalProvider(LocalDensity provides density) {
            val shown = remember { MutableTransitionState(false) }.apply { targetState = true }
            Row(Modifier.fillMaxSize().semantics { paneTitle = title }.onPreviewKeyEvent(look::pressed)) {
                AnimatedVisibility(shown, enter = slideInHorizontally { -it }) {
                    Surface(Modifier.width(listWidth(look, limits)).fillMaxHeight(), color = MaterialTheme.colorScheme.background) {
                        Row(Modifier.safeDrawingPadding()) {
                            Column(Modifier.weight(1f)) { content() }
                            Edge(look, limits)
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight().pointerInput(Unit) { detectTapGestures { close() } })
            }
        }
    }
}

@Composable
internal fun listWidth(look: Look, limits: ClosedRange<Dp>) = (look.listWidth.dp * listScale(LocalDensity.current.fontScale)).coerceIn(limits)

/** The edge of the list, to make it wider or narrower: by dragging, with the arrow keys, Home and End, or as a screen reader sets a value. */
@Composable
internal fun Edge(look: Look, limits: ClosedRange<Dp>) {
    val density = LocalDensity.current
    val outward = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val width by rememberUpdatedState(listWidth(look, limits))
    fun widen(to: Dp) = look.widen((to.coerceIn(limits).value / listScale(density.fontScale)).roundToInt())

    // Where the pointer is, also beyond the limits, so that the edge stays under it on the way back.
    var pulled by remember { mutableFloatStateOf(0f) }
    val dragged = rememberDraggableState {
        pulled += it * outward
        widen(with(density) { pulled.toDp() })
    }
    val touched = remember { MutableInteractionSource() }
    val focused by touched.collectIsFocusedAsState()
    val hovered by touched.collectIsHoveredAsState()
    val held by touched.collectIsDraggedAsState()
    val colour = if (focused || hovered || held) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Box(
        Modifier.width(16.dp).fillMaxHeight().pointerHoverIcon(PointerIcon.Hand).hoverable(touched)
            .draggable(dragged, Orientation.Horizontal, interactionSource = touched, onDragStarted = { pulled = with(density) { width.toPx() } }, onDragStopped = { look.keep() })
            .semantics {
                contentDescription = "Width of the list"
                progressBarRangeInfo = ProgressBarRangeInfo(width.value, limits.start.value..limits.endInclusive.value)
                setProgress {
                    widen(it.dp)
                    look.keep()
                    true
                }
            }
            .onKeyEvent {
                val to = when (it.key) {
                    Key.DirectionLeft -> width - 20.dp * outward
                    Key.DirectionRight -> width + 20.dp * outward
                    Key.MoveHome -> limits.start
                    Key.MoveEnd -> limits.endInclusive
                    else -> return@onKeyEvent false
                }
                // A held key repeats, so it is kept when it is let go.
                if (it.type == KeyEventType.KeyDown) widen(to) else look.keep()
                true
            }
            .focusable(interactionSource = touched),
        Alignment.Center,
    ) {
        VerticalDivider(Modifier.fillMaxHeight(), if (focused) 2.dp else 1.dp, if (focused) colour else MaterialTheme.colorScheme.outlineVariant)
        Box(Modifier.size(4.dp, 40.dp).background(colour, RoundedCornerShape(2.dp)))
    }
}
