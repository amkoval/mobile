package ai.hub.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import ai.hub.phone.core.ActionError
import ai.hub.phone.core.Actions
import ai.hub.phone.core.PlayApp
import ai.hub.phone.core.Playlist
import ai.hub.phone.core.Playlists
import kotlin.concurrent.thread
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject

/**
 * The user's playlists: tap one to play it, add one by its link. Playlists shared from YouTube and
 * YouTube Music open here too; nothing is saved before the user confirms the name.
 */
class PlaylistsActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var list: LinearLayout
    private lateinit var result: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        val column = column()
        column.addView(titleBar("Playlists"))
        column.gap(16)
        result = text("", 14f).apply { background = rounded(Palette.card, 16, Palette.line); setPadding(dp(16), dp(12), dp(16), dp(12)); visibility = View.GONE }
        column.addView(result)
        column.gap(12)
        list = card()
        column.addView(list)
        column.gap(16)
        column.addView(action("Add by link") { askLink() })
        column.addView(
            text("Or open a playlist in YouTube or YouTube Music, tap Share and choose AI Hub.\n\nThen say \"play my workout playlist\" to ChatGPT or Claude.", 14f, Palette.muted)
                .apply { setPadding(dp(4), dp(16), dp(4), 0) },
        )
        show(column)
        refresh()
        if (savedInstanceState == null) handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) offer(intent.getStringExtra(Intent.EXTRA_TEXT) ?: "")
    }

    private fun refresh() {
        list.removeAllViews()
        val saved = settings.playlists
        if (saved.isEmpty()) list.addView(text("No playlists yet", 16f, Palette.muted).apply { setPadding(0, dp(16), 0, dp(16)) })
        for (playlist in saved) {
            val remove = icon(R.drawable.ic_delete, Palette.muted).apply {
                setPadding(dp(12), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                contentDescription = "Remove ${playlist.name}"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                asButton { confirmRemove(playlist) }
            }
            val app = if (playlist.app == PlayApp.YOUTUBE_MUSIC) "YouTube Music" else "YouTube"
            val row = row(playlist.name, text(app, 13f, Palette.muted), remove) { play(playlist) }
            row.addView(icon(R.drawable.ic_play, Palette.accent, 28).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(12) }, 0)
            row.contentDescription = "Play ${playlist.name} in $app"
            list.addView(row)
        }
    }

    private fun play(playlist: Playlist) {
        say("Starting \"${playlist.name}\"…")
        thread {
            val outcome = Actions(AndroidDevice(applicationContext)).run("phone_play", JsonObject(mapOf("playlist" to JsonPrimitive(playlist.name))))
            if (outcome.ok) WakeWordService.offerAfterPlay(applicationContext)
            runOnUiThread { say(outcome.text) }
        }
    }

    private fun input(example: String, value: String = "", type: Int): EditText = EditText(this).apply {
        hint = example
        inputType = type
        setSingleLine()
        setText(value)
        contentDescription = example
    }

    private fun dialogBody(vararg views: View): LinearLayout = column().apply {
        setPadding(dp(24), dp(8), dp(24), 0)
        gravity = Gravity.START
        views.forEach { addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) }
    }

    private fun askLink() {
        val link = input("Playlist link", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        AlertDialog.Builder(this).setTitle("Add a playlist").setView(dialogBody(link))
            .setPositiveButton("Next") { _, _ -> offer(link.text.toString()) }
            .setNegativeButton("Cancel", null).show()
    }

    /** Asks for the name of a shared or pasted playlist, with YouTube's title as the suggestion. */
    private fun offer(shared: String) {
        val found = try { Playlists.fromText(shared) } catch (e: ActionError) { say(e.message ?: "Not a playlist."); return }
        var first = found.first
        val known = settings.playlists.firstOrNull { it.id == found.id }?.name ?: ""
        val name = input("Name to say", known, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val note = text("Checking the playlist…", 13f, Palette.muted).apply { setPadding(dp(4), dp(8), dp(4), 0) }
        AlertDialog.Builder(this).setTitle("Save this playlist").setView(dialogBody(name, note))
            .setPositiveButton("Save") { _, _ ->
                try {
                    settings.playlists = Playlists.add(settings.playlists, found.copy(name = name.text.toString(), first = first))
                    say("Saved \"${name.text.toString().trim()}\".")
                } catch (e: ActionError) {
                    say(e.message ?: "Not saved.")
                }
                refresh()
            }
            .setNegativeButton("Cancel", null).show()
        thread {
            val info = AndroidDevice(applicationContext).playlistInfo(found.id)
            runOnUiThread {
                first = first ?: info?.first
                if (name.text.isBlank()) info?.title?.let { name.setText(it.take(Playlists.NAME_MAX)); name.selectAll() }
                note.text = when {
                    info?.first != null -> "Pick a short name that is easy to say."
                    else -> "YouTube does not show this playlist to others. If it is private, set it to Unlisted so it can start by itself."
                }
            }
        }
    }

    private fun confirmRemove(playlist: Playlist) {
        AlertDialog.Builder(this).setTitle("Remove \"${playlist.name}\"?")
            .setMessage("It is removed from AI Hub only; the playlist itself stays in YouTube.")
            .setPositiveButton("Remove") { _, _ -> settings.playlists = settings.playlists.filter { it.id != playlist.id }; refresh() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun say(text: String) {
        result.text = text
        result.visibility = View.VISIBLE
    }
}
