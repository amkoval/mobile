package ai.hub.phone

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import ai.hub.phone.core.Actions
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.thread

/** Home: the large listening switch, the playlists, the phone check, and the ways to permissions, configuration and logs. */
class MainActivity : Activity() {
    private lateinit var listen: ListenButton
    private lateinit var headline: TextView
    private lateinit var hint: TextView
    private lateinit var connection: TextView
    private lateinit var result: TextView
    private lateinit var permissions: TextView
    private lateinit var waiting: TextView
    private lateinit var versions: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = column()

        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(icon(R.drawable.ic_mark, Palette.accent, 32))
        val name = column().apply { setPadding(dp(10), 0, 0, 0) }
        name.addView(text("AI Hub", 24f, bold = true))
        versions = text("", 12f, Palette.muted)
        name.addView(versions)
        header.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        connection = text("", 13f, bold = true).apply { setPadding(dp(12), dp(6), dp(12), dp(6)); background = rounded(Palette.card, 16) }
        header.addView(connection)
        column.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        column.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        listen = ListenButton(this) { toggle() }
        column.addView(listen, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
        headline = text("", 20f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(4)) }
        hint = text("", 14f, Palette.muted).apply { gravity = Gravity.CENTER }
        column.addView(headline)
        column.addView(hint)
        column.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))

        column.gap(16)
        result = text("", 14f, Palette.text).apply { background = rounded(Palette.card, 16, Palette.line); setPadding(dp(16), dp(12), dp(16), dp(12)); visibility = View.GONE }
        column.addView(result)
        column.gap(12)
        waiting = action("", false) { open(InboxActivity::class.java) }
        column.addView(waiting)
        column.gap(10)
        val actions = LinearLayout(this)
        fun add(name: String, primary: Boolean, onClick: () -> Unit) = actions.addView(
            action(name, primary, onClick).apply { minHeight = dp(60) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (actions.childCount > 0) marginStart = dp(10) },
        )
        add("My playlists", true) { open(PlaylistsActivity::class.java) }
        add("Phone status", false) { checkPhone() }
        column.addView(actions)
        column.gap(12)

        val tiles = LinearLayout(this)
        permissions = tile(tiles, R.drawable.ic_shield, "Permissions") { open(PermissionsActivity::class.java) }
        tile(tiles, R.drawable.ic_tune, "Configuration") { open(ConfigActivity::class.java) }
        tile(tiles, R.drawable.ic_log, "Logs") { open(LogsActivity::class.java) }
        column.addView(tiles)
        show(column)
    }

    override fun onResume() {
        super.onResume()
        WakeState.listener = ::refresh
        Hub.listener = ::refresh
        refresh()
        thread {
            runCatching { Hub.connect(applicationContext)?.version() }.getOrNull()?.let { Settings(applicationContext).hubVersion = it }
            Hub.refresh(applicationContext)
            runOnUiThread(::refresh)
        }
    }

    override fun onPause() {
        WakeState.listener = null
        Hub.listener = null
        super.onPause()
    }

    /** One of the three buttons at the bottom; returns the small text under its name. */
    private fun tile(row: LinearLayout, icon: Int, name: String, onClick: () -> Unit): TextView {
        val note = text("", 12f, Palette.muted).apply { gravity = Gravity.CENTER }
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = dp(96)
            setPadding(dp(4), dp(12), dp(4), dp(12))
            background = pressable(rounded(Palette.card, 20, Palette.line))
            addView(icon(icon, Palette.accent))
            gap(6)
            val title = text(name, 13f, bold = true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                // The longest name shrinks rather than losing letters on a narrow phone or with large fonts.
                setAutoSizeTextTypeUniformWithConfiguration(8, 13, 1, TypedValue.COMPLEX_UNIT_SP)
            }
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, dp(22)))
            addView(note)
            asButton(onClick)
        }
        row.addView(tile, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (row.childCount > 0) marginStart = dp(10) })
        return note
    }

    private fun open(screen: Class<out Activity>) = startActivity(Intent(this, screen))

    private fun toggle() {
        when {
            WakeState.now.listening -> WakeWordService.stop(this)
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> WakeWordService.start(this, "app button")
            else -> requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MIC) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) WakeWordService.start(this, "app button")
        else say("Listening needs the microphone. Allow it under Permissions.")
    }

    private fun checkPhone() {
        say("Checking…")
        thread {
            val text = runCatching { Actions(AndroidDevice(this)).run("phone_status", JsonObject(emptyMap())).text }.getOrElse { "Check failed: ${it.message}" }
            runOnUiThread { say(text) }
        }
    }

    private fun say(text: String) {
        result.text = text
        result.visibility = View.VISIBLE
    }

    private fun refresh() {
        val state = WakeState.now
        listen.listening = state.listening
        headline.text = if (state.listening) state.text else "Listening is off"
        hint.text = when {
            state.listening -> "Say \"Hey Hub\" and stop, pause, play, next or previous"
            state.text.isNotEmpty() -> state.text
            else -> "Tap to control music with \"Hey Hub\""
        }
        versions.text = listOfNotNull("App ${BuildConfig.VERSION_NAME}", Settings(this).hubVersion?.let { "Hub $it" }).joinToString(" · ")
        val paired = Settings(this).pairing != null
        connection.text = if (paired) "● Paired" else "● Not paired"
        connection.setTextColor(if (paired) Palette.green else Palette.amber)
        val open = Hub.cached(this)?.waiting?.size ?: 0
        waiting.text = when {
            DrivingService.running -> "Hands-free mode is on"
            open > 0 -> "Waiting for you: $open"
            else -> "Inbox and hands-free mode"
        }
        waiting.setTextColor(if (open > 0) Palette.amber else Palette.text)
        val missing = ACCESS.count { !it.granted(this) }
        permissions.text = if (missing == 0) "✓ All allowed" else "$missing missing"
        permissions.setTextColor(if (missing == 0) Palette.green else Palette.amber)
    }

    private companion object {
        const val REQUEST_MIC = 1
    }
}
