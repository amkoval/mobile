package ai.hub.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import ai.hub.phone.core.HandBack
import ai.hub.phone.core.HubClient
import ai.hub.phone.core.Pairing
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlin.concurrent.thread

/** The connection to the hub and how listening behaves. Pairing links (aihub://pair) open here. */
class ConfigActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var url: EditText
    private lateinit var key: EditText
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        val column = column()
        column.addView(titleBar("Configuration"))

        column.addView(section("CONNECTION"))
        val hub = box()
        url = field(hub, "Hub URL", "https://….vercel.app", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        key = field(hub, "Phone key", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        hub.addView(action("Connect") { connect() })
        status = text("", 14f, Palette.muted).apply { setPadding(0, dp(12), 0, 0) }
        hub.addView(status)
        column.addView(hub)

        column.addView(section("LISTENING"))
        val listening = card()
        choice(
            listening, "Microphone source", listOf("VOICE_RECOGNITION", "VOICE_COMMUNICATION"),
            { if (it == "VOICE_RECOGNITION") "Voice recognition" else "Voice call (echo canceller)" }, { settings.wakeSource }, { settings.wakeSource = it },
        )
        choice(listening, "Sensitivity", listOf(0.15f, 0.2f, 0.25f, 0.3f, 0.4f), ::sensitivity, { settings.wakeThreshold }, { settings.wakeThreshold = it })
        choice(listening, "After stop or pause, open", HandBack.entries.toList(), { if (it == HandBack.NONE) "Nothing" else it.label }, { settings.wakeHandBack }, { settings.wakeHandBack = it })
        toggle(listening, "Confirmation tone", "A beep when a command worked", { settings.wakeTone }, { settings.wakeTone = it })
        toggle(listening, "Offer listening after music starts", "A notification to tap", { settings.wakeAfterPlay }, { settings.wakeAfterPlay = it })
        column.addView(listening)
        column.addView(text("Source and sensitivity apply the next time listening starts.", 13f, Palette.muted).apply { setPadding(dp(4), dp(12), dp(4), 0) })

        column.addView(section("UPDATES"))
        val updates = card()
        toggle(updates, "Update by itself", "Installs new versions over Wi-Fi", { settings.selfUpdate }) {
            settings.selfUpdate = it
            Updates.schedule(this)
            // Android asks the user for this right once, on its own page.
            if (it && !packageManager.canRequestPackageInstalls()) startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName")))
        }
        val version = text("This is version ${BuildConfig.VERSION_NAME}", 13f, Palette.muted)
        updates.addView(
            row("Check for an update", version, null) {
                version.text = "Checking…"
                thread {
                    val result = Updates.check(applicationContext) { runOnUiThread { version.text = Updates.WITH_ADMIN } }
                    runOnUiThread { version.text = result }
                }
            },
        )
        column.addView(updates)
        show(column)

        settings.pairing?.let { url.setText(it.hubUrl); key.setText(it.key) }
        status.text = if (settings.pairing != null) "This phone is paired with the hub." else "Enter the hub's URL and phone key, or open a pairing link."
        if (savedInstanceState == null) handleLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    private fun sensitivity(threshold: Float) = when (threshold) {
        0.15f -> "Highest (0.15)"
        0.2f -> "High (0.2)"
        0.25f -> "Normal (0.25)"
        0.3f -> "Low (0.3)"
        0.4f -> "Lowest (0.4)"
        else -> "$threshold"
    }

    private fun field(into: LinearLayout, name: String, example: String, type: Int): EditText {
        into.addView(text(name, 13f, Palette.muted))
        val field = input(example, type).apply {
            setSingleLine()
            contentDescription = name
        }
        into.addView(field, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6); bottomMargin = dp(14) })
        return field
    }

    private fun <T> choice(into: LinearLayout, title: String, values: List<T>, label: (T) -> String, get: () -> T, set: (T) -> Unit) {
        val shown = text(label(get()), 14f, Palette.accent)
        into.addView(
            row(title, shown, null) {
                AlertDialog.Builder(this)
                    .setTitle(title)
                    .setSingleChoiceItems(values.map(label).toTypedArray(), values.indexOf(get())) { dialog, which ->
                        set(values[which])
                        shown.text = label(get())
                        dialog.dismiss()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            },
        )
    }

    private fun toggle(into: LinearLayout, title: String, detail: String, get: () -> Boolean, set: (Boolean) -> Unit) {
        val switch = Switch(this).apply {
            isChecked = get()
            contentDescription = title
            setOnCheckedChangeListener { _, on -> set(on) }
        }
        into.addView(row(title, text(detail, 13f, Palette.muted), switch).apply { setOnClickListener { switch.toggle() } })
    }

    /**
     * A pairing link fills in the fields and connects. Any web page or app can open such a link, so one that would
     * replace the pairing with another hub connects only after the user confirms that hub.
     */
    private fun handleLink(intent: Intent?) {
        val link = intent?.data?.toString() ?: return
        val pairing = runCatching { Pairing.fromLink(link) }.getOrElse {
            status.text = it.message ?: "Not a pairing link."
            return
        }
        url.setText(pairing.hubUrl)
        key.setText(pairing.key)
        val current = settings.pairing
        if (current == null || current.hubUrl == pairing.hubUrl) return connect()
        status.text = "Not connected: confirm the other hub first."
        AlertDialog.Builder(this)
            .setTitle("Connect to another hub?")
            .setMessage("This link connects the phone to ${host(pairing)} instead of ${host(current)}. Connect only if you opened the link yourself.")
            .setPositiveButton("Connect") { _, _ -> connect() }
            .setNegativeButton("Cancel") { _, _ ->
                url.setText(current.hubUrl)
                key.setText(current.key)
                status.text = "This phone is paired with the hub."
            }
            .setCancelable(false)
            .show()
            // Another app drawn over this one must not lend it the tap.
            .getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private fun host(pairing: Pairing) = runCatching { java.net.URI(pairing.hubUrl).host }.getOrNull() ?: pairing.hubUrl

    private fun connect() {
        // A whole pairing link pasted into either field works too (Telegram shows it as plain text).
        val pasted = listOf(url.text.toString(), key.text.toString()).map { it.trim() }
            .firstNotNullOfOrNull { t -> Regex("aihub://pair\\S+").find(t)?.value }
        val pairing = try {
            if (pasted != null) Pairing.fromLink(pasted).also { url.setText(it.hubUrl); key.setText(it.key) }
            else Pairing(Pairing.normalize(url.text.toString()), key.text.toString().trim())
        } catch (e: IllegalArgumentException) {
            status.text = e.message ?: "Check the URL and key."
            return
        }
        if (FirebaseApp.getApps(this).isEmpty()) {
            status.text = "This build has no Firebase settings; install the build from the hub's release."
            return
        }
        status.text = "Connecting…"
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                status.text = "Could not get a push token: ${task.exception?.message}"
                return@addOnCompleteListener
            }
            val token = task.result
            thread {
                val message = try {
                    HubClient(pairing).register(token, HubMessagingService.deviceName(), BuildConfig.VERSION_NAME)
                    settings.pairing = pairing
                    "Connected. The hub can now reach this phone."
                } catch (e: Exception) {
                    "Not connected: ${e.message}"
                }
                runOnUiThread { status.text = message }
            }
        }
    }
}
