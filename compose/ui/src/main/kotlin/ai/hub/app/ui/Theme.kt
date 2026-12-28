package ai.hub.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The one place for colours, sizes and spacing: every screen takes them from here, and another interface can copy them.

/** Room between and around things. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
}

object Size {
    /** What can be tapped is at least so high and wide. */
    val target = 48.dp

    /** The widest a text gets, so that the eye finds the next line. */
    val reading = 720.dp
}

object Corner {
    val chip = RoundedCornerShape(6.dp)
    val row = RoundedCornerShape(12.dp)
    val card = RoundedCornerShape(16.dp)
    val field = RoundedCornerShape(24.dp)

    /** What the user said: it points to their side. */
    val mine = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 4.dp, bottomStart = 18.dp)
}

private val Letters = Typography().run {
    fun TextStyle.sized(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = copy(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = 0.sp)
    val strong = FontWeight.SemiBold
    copy(
        headlineSmall = headlineSmall.sized(26, 34, strong), titleLarge = titleLarge.sized(20, 26, strong), titleMedium = titleMedium.sized(15, 21, strong), titleSmall = titleSmall.sized(13, 18, strong),
        bodyLarge = bodyLarge.sized(16, 25), bodyMedium = bodyMedium.sized(15, 22), bodySmall = bodySmall.sized(13, 18),
        labelLarge = labelLarge.sized(15, 20, strong), labelMedium = labelMedium.sized(12, 16, strong), labelSmall = labelSmall.sized(11, 16, strong),
    )
}

private val Corners = Shapes(extraSmall = Corner.row, small = Corner.row, medium = Corner.card, large = Corner.card, extraLarge = Corner.field)

/** [textScale] comes on top of what the system asks for. */
@Composable
fun AiHubTheme(dark: Boolean, textScale: Float = 1f, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * textScale)) {
        MaterialTheme(if (dark) Dark else Light, shapes = Corners, typography = Letters, content = content)
    }
}

// From the back to the front: background, surface, surfaceContainer (sunk into it), and higher ones for what lies above.
internal val Light = lightColorScheme(
    primary = Color(0xFF3F57C8), onPrimary = Color.White, primaryContainer = Color(0xFFE4E9FF), onPrimaryContainer = Color(0xFF1D2D7A),
    secondary = Color(0xFF555D72), onSecondary = Color.White, secondaryContainer = Color(0xFFE4E9FF), onSecondaryContainer = Color(0xFF1D2D7A),
    tertiary = Color(0xFF7450B8), onTertiary = Color.White, tertiaryContainer = Color(0xFFE9E0F8), onTertiaryContainer = Color(0xFF43296F),
    error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFFBDAD7), onErrorContainer = Color(0xFF7A1712),
    background = Color(0xFFF1F3F9), onBackground = Color(0xFF1A1D29), surface = Color.White, onSurface = Color(0xFF1A1D29),
    surfaceVariant = Color(0xFFE6E9F2), onSurfaceVariant = Color(0xFF555D72), surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF6F7FB), surfaceContainerHigh = Color(0xFFEBEEF6), surfaceContainerHighest = Color(0xFFDDE1EC),
    outline = Color(0xFF747C92), outlineVariant = Color(0xFFDDE1EC),
)

internal val Dark = darkColorScheme(
    primary = Color(0xFFAEBDFF), onPrimary = Color(0xFF14225F), primaryContainer = Color(0xFF2C3770), onPrimaryContainer = Color(0xFFE0E6FF),
    secondary = Color(0xFFB2B9CC), onSecondary = Color(0xFF222633), secondaryContainer = Color(0xFF2C3770), onSecondaryContainer = Color(0xFFE0E6FF),
    tertiary = Color(0xFFCDB6FA), onTertiary = Color(0xFF382263), tertiaryContainer = Color(0xFF45325F), onTertiaryContainer = Color(0xFFE8DDFA),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF66211C), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF12141B), onBackground = Color(0xFFE7E9F2), surface = Color(0xFF1A1D26), onSurface = Color(0xFFE7E9F2),
    surfaceVariant = Color(0xFF323748), onSurfaceVariant = Color(0xFFB2B9CC), surfaceContainerLowest = Color(0xFF0D0F14), surfaceContainerLow = Color(0xFF1A1D26),
    surfaceContainer = Color(0xFF222633), surfaceContainerHigh = Color(0xFF2A2F3E), surfaceContainerHighest = Color(0xFF323748),
    outline = Color(0xFF8D95AB), outlineVariant = Color(0xFF323748),
)

/** [mark]: a dot or a line, alone on any surface. */
internal class Paint(val back: Color, val text: Color, val mark: Color)

/** What a status is about. It always stands beside its text, so nobody has to know the colour. */
internal enum class Tone(private val light: Paint, private val dark: Paint) {
    YOU(Paint(Color(0xFFFFF1D9), Color(0xFF6A3D00), Color(0xFFB06F08)), Paint(Color(0xFF3B2B10), Color(0xFFFFDDA8), Color(0xFFD9A04A))),
    WORK(Paint(Color(0xFFDCE8FB), Color(0xFF0D3C6B), Color(0xFF2F6FD0)), Paint(Color(0xFF173F68), Color(0xFFCFE4FC), Color(0xFF8DB8FF))),
    GOOD(Paint(Color(0xFFD9F0DF), Color(0xFF14481F), Color(0xFF25803F)), Paint(Color(0xFF1D4727), Color(0xFFC9EFD0), Color(0xFF83D497))),
    WRONG(Paint(Color(0xFFFBDAD7), Color(0xFF7A1712), Color(0xFFB3261E)), Paint(Color(0xFF66211C), Color(0xFFFFDAD6), Color(0xFFFFB4AB))),
    WAIT(Paint(Color(0xFFE9E0F8), Color(0xFF43296F), Color(0xFF7450B8)), Paint(Color(0xFF45325F), Color(0xFFE8DDFA), Color(0xFFCDB6FA))),
    QUIET(Paint(Color(0xFFE6E9F2), Color(0xFF434A5D), Color(0xFF747C92)), Paint(Color(0xFF323748), Color(0xFFCDD3E0), Color(0xFF8D95AB)));

    fun paint(colours: ColorScheme) = if (colours.background.luminance() < 0.5f) dark else light

    companion object {
        /** By the codes of both modules. One that is not known has no colour of its own. */
        fun of(code: String?) = when (code) {
            "you", "needs_input", "waiting", "question", "permission", "claude_code", "decision", "sign_in", "check", "held" -> YOU
            "agent", "running", "active", "connecting", "sending", "loading" -> WORK
            "attention", "implemented", "online", "assigned", "live" -> GOOD
            "failed", "error", "unavailable", "refused", "offline", "gone" -> WRONG
            "outside", "behind", "planned" -> WAIT
            else -> QUIET
        }
    }
}
