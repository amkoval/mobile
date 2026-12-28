package ai.hub.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Drawn here, as lines on a field of 24 by 24. */
internal object Icons {
    val dashboard = icon("M4 4h7v7H4z M14 4h6v4h-6z M14 11h6v9h-6z M4 14h7v6H4z")
    val chat = icon("M4 5h16v11H10l-5 4v-4H4z")
    val other = icon("M12 5a7 7 0 1 1 0 14 7 7 0 0 1 0-14z")
    val back = icon("M20 12H5 M11 6l-6 6 6 6", mirror = true)
    val reload = icon("M19 12a7 7 0 1 1-2-4.9 M19 4v4h-4")
    val send = icon("M12 20V5 M6 11l6-6 6 6")
    val stop = icon("M7 7h10v10H7z")
    val microphone = icon("M12 4a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0V7a3 3 0 0 1 3-3z M6 11v1a6 6 0 0 0 12 0v-1 M12 18v3")
    val computer = icon("M4 5h16v11H4z M8 20h8 M12 16v4")
    val close = icon("M6 6l12 12 M18 6L6 18")
    val open = icon("M9 6l6 6-6 6", mirror = true)
    val down = icon("M6 9l6 6 6-6")
    val up = icon("M6 15l6-6 6 6")
    val check = icon("M5 13l4 4L19 7")
    val done = icon("M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16z M8.5 12l2.5 2.5 4.5-5")
    val todo = icon("M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16z")
    val list = icon("M4 5h16v14H4z M10 5v14")
    val text = icon("M3 6h11 M8.5 6v13 M14 11h7 M17.5 11v8")
    val less = icon("M5 12h14")
    val more = icon("M5 12h14 M12 5v14")
    val search = icon("M11 4a7 7 0 1 1 0 14 7 7 0 0 1 0-14z M16 16l4 4")
    val options = icon("M4 7h9 M19 7h1 M4 17h1 M11 17h9 M13 7a3 3 0 1 0 6 0 3 3 0 0 0-6 0z M5 17a3 3 0 1 0 6 0 3 3 0 0 0-6 0z")

    /** By the name the core gives a module. */
    fun of(name: String) = when (name) {
        "dashboard" -> dashboard
        "chat" -> chat
        else -> other
    }

    private fun icon(path: String, mirror: Boolean = false) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f, autoMirror = mirror)
        .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        .build()
}
