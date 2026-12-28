package ai.hub.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/**
 * How the user set up the screens on this device. The host keeps it: [save] gets it as one text, which comes back as
 * [kept] when the app starts again.
 */
@Stable
class Look(kept: String? = null, private val save: (String) -> Unit = {}) {
    /** [chatText] null: the size of the rest of the app. */
    @Serializable
    private data class Kept(val listWidth: Int = 380, val listOpen: Boolean = true, val chatText: Int? = null)

    private var now by mutableStateOf(kept?.let { runCatching { Wire.decodeFromString<Kept>(it) }.getOrNull() } ?: Kept())

    /** How much of the text size around the screens is a setting of the app itself. The chat with a size of its own leaves it out. */
    var appText by mutableFloatStateOf(1f)

    /** In dp at the usual text size. A small window shows less, and forgets nothing. */
    internal val listWidth get() = now.listWidth.coerceIn(100, 2000)

    /** Beside a conversation in a wide window. */
    internal val listOpen get() = now.listOpen

    /** In percent of what the system asks for. */
    internal val chatText get() = now.chatText?.coerceIn(CHAT) ?: (appText * 100).roundToInt()
    internal val ownChatText get() = now.chatText != null
    internal val chatScale get() = if (ownChatText) chatText / 100f / appText else 1f

    internal val listPlace = LazyListState()

    /** Null while there is no list to open or close. */
    internal var onList: (() -> Unit)? = null

    /** Not kept before [keep], because a drag has many of them. */
    internal fun widen(to: Int) {
        now = now.copy(listWidth = to)
    }

    internal fun keep() = save(Wire.encodeToString(Kept.serializer(), now))

    /** Whether the button that opens or closes the list has the focus. */
    internal var onButton = false

    /** The button that takes the place of that one gets its focus: without any, the keyboard reaches nothing. */
    internal var handOver = false

    internal fun openList(open: Boolean) {
        handOver = onButton && open != listOpen
        change(now.copy(listOpen = open))
    }

    internal fun chatText(percent: Int?) = change(now.copy(chatText = percent?.coerceIn(CHAT)))

    private fun change(to: Kept) {
        if (to == now) return
        now = to
        keep()
    }

    /** Ctrl+B opens and closes the list; Ctrl+Shift with full stop or comma makes the chat text larger or smaller. */
    fun pressed(event: KeyEvent): Boolean {
        // With Alt it is AltGr, which types a letter.
        if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed || event.isAltPressed) return false
        when {
            event.key == Key.B && !event.isShiftPressed -> (onList ?: return false)()
            event.key == Key.Period && event.isShiftPressed -> chatText(chatText + STEP)
            event.key == Key.Comma && event.isShiftPressed -> chatText(chatText - STEP)
            else -> return false
        }
        return true
    }

    internal companion object {
        val CHAT = 70..250
        const val STEP = 10
    }
}

/** With large text the list gets wider, but not as much as its letters. */
internal fun listScale(fontScale: Float) = fontScale.coerceIn(1f, 1.5f)

/** How wide the list can be in [room], so that beside it the conversation can still be used, or over it be seen and tapped. */
internal fun listLimits(room: Dp, fontScale: Float, beside: Boolean): ClosedRange<Dp> {
    val left = if (beside) 440.dp * fontScale else 56.dp
    val least = minOf(260.dp * listScale(fontScale), room - 56.dp).coerceAtLeast(0.dp)
    return least..minOf(640.dp * listScale(fontScale), room - left).coerceAtLeast(least)
}

/** What is said, and the field for it. */
@Composable
internal fun ChatText(look: Look, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * look.chatScale), content = content)
}
