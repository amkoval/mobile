package ai.hub.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** [textScale] comes on top of what the system asks for. */
@Composable
fun AiHubTheme(dark: Boolean, textScale: Float = 1f, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * textScale)) {
        MaterialTheme(if (dark) Dark else Light, content = content)
    }
}

internal val Light = lightColorScheme(
    primary = Color(0xFF1F5FA8), onPrimary = Color.White, primaryContainer = Color(0xFFD6E5F8), onPrimaryContainer = Color(0xFF0B2F57),
    secondary = Color(0xFF4A6078), onSecondary = Color.White, secondaryContainer = Color(0xFFDDE6F0), onSecondaryContainer = Color(0xFF22384F),
    tertiary = Color(0xFF6B4FA0), onTertiary = Color.White,
    background = Color(0xFFF7F8FA), onBackground = Color(0xFF191C20), surface = Color(0xFFF7F8FA), onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFE4E8ED), onSurfaceVariant = Color(0xFF454C55), surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFEDF0F4), surfaceContainerHigh = Color(0xFFE7EBF0), surfaceContainerHighest = Color(0xFFE1E6EC),
    outline = Color(0xFF6F7883), outlineVariant = Color(0xFFC6CCD4),
)

internal val Dark = darkColorScheme(
    primary = Color(0xFF9CC4F2), onPrimary = Color(0xFF08305A), primaryContainer = Color(0xFF214B78), onPrimaryContainer = Color(0xFFD9E8FA),
    secondary = Color(0xFFB4C6DA), onSecondary = Color(0xFF1F3347), secondaryContainer = Color(0xFF354A60), onSecondaryContainer = Color(0xFFD9E5F2),
    tertiary = Color(0xFFCDB9F2), onTertiary = Color(0xFF382263),
    background = Color(0xFF121417), onBackground = Color(0xFFE3E6EA), surface = Color(0xFF121417), onSurface = Color(0xFFE3E6EA),
    surfaceVariant = Color(0xFF343A42), onSurfaceVariant = Color(0xFFC0C7D0), surfaceContainerLowest = Color(0xFF0D0F11), surfaceContainerLow = Color(0xFF1B1E22),
    surfaceContainer = Color(0xFF1E2226), surfaceContainerHigh = Color(0xFF282C32), surfaceContainerHighest = Color(0xFF32373E),
    outline = Color(0xFF8D96A1), outlineVariant = Color(0xFF424952),
)

internal class Paint(val back: Color, val text: Color)

/** What a status is about. It always stands beside its text, so nobody has to know the colour. */
internal enum class Tone(private val light: Paint, private val dark: Paint) {
    YOU(Paint(Color(0xFFFFE2B8), Color(0xFF5A3300)), Paint(Color(0xFF5C3B08), Color(0xFFFFDDAA))),
    WORK(Paint(Color(0xFFD3E6FB), Color(0xFF0D3C6B)), Paint(Color(0xFF173F68), Color(0xFFCFE4FC))),
    GOOD(Paint(Color(0xFFD4EED9), Color(0xFF14481F)), Paint(Color(0xFF1D4727), Color(0xFFC9EFD0))),
    WRONG(Paint(Color(0xFFFBDAD7), Color(0xFF7A1712)), Paint(Color(0xFF66211C), Color(0xFFFFDAD6))),
    WAIT(Paint(Color(0xFFE7DDF7), Color(0xFF43296F)), Paint(Color(0xFF45325F), Color(0xFFE8DDFA))),
    QUIET(Paint(Color(0xFFE4E8ED), Color(0xFF3F4750)), Paint(Color(0xFF343A42), Color(0xFFCDD3DB)));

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
