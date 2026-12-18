package ai.hub.phone

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView

/** The listening log, with its actions: refresh, share and clear. */
class LogsActivity : Activity() {
    private lateinit var log: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = column()
        column.addView(titleBar("Logs"))
        column.gap(16)
        val actions = LinearLayout(this)
        fun add(name: String, primary: Boolean, onClick: () -> Unit) = actions.addView(
            action(name, primary, onClick),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (actions.childCount > 0) marginStart = dp(10) },
        )
        add("Refresh", false) { refresh() }
        add("Share", true) {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, WakeLog.read(this)), "Share the listening log"))
        }
        add("Clear", false) { WakeLog.clear(this); refresh() }
        column.addView(actions)
        Settings(this).lastStatus.takeIf { it.isNotEmpty() }?.let {
            column.addView(section("LAST COMMAND FROM THE HUB"))
            column.addView(card().apply { addView(text(it, 14f)) })
        }
        column.addView(section("LISTENING LOG, NEWEST FIRST"))
        log = text("", 12f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setLineSpacing(dp(3).toFloat(), 1f) }
        column.addView(card().apply { addView(log) })
        show(column)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        log.text = WakeLog.read(this).lines().filter { it.isNotBlank() }.takeLast(200).reversed().joinToString("\n").ifBlank { "Nothing logged yet." }
    }
}
