package ai.hub.phone

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ai.hub.phone.core.Actions
import ai.hub.phone.core.HubClient
import ai.hub.phone.core.Pairing
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.thread

/** Pairing with the hub and the permissions the actions need; one plain screen. */
class MainActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var url: EditText
    private lateinit var key: EditText
    private lateinit var status: TextView

    /** Redraws the label of each permission button, with a green check mark on what is already granted. */
    private val permissionLabels = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        fun label(text: String) = TextView(this).apply { this.text = text; textSize = 16f }.also(column::addView)
        fun button(text: String, onClick: () -> Unit) = Button(this).apply { this.text = text; setOnClickListener { onClick() } }.also(column::addView)

        /** A button for one or more permissions; [items] names each with whether it is granted now. */
        fun permissionButton(prefix: String, items: () -> List<Pair<String, Boolean>>, onClick: () -> Unit) {
            val button = button("", onClick)
            permissionLabels += { items().let { button.text = marked(prefix, it); button.contentDescription = described(prefix, it) } }
        }

        label("AI Hub phone").textSize = 22f
        label("Hub URL")
        url = EditText(this).apply { hint = "https://….vercel.app"; inputType = InputType.TYPE_TEXT_VARIATION_URI; setSingleLine() }.also(column::addView)
        label("Phone key")
        key = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; setSingleLine() }.also(column::addView)
        button("Connect to the hub") { connect() }
        permissionButton("1. Allow ", {
            buildList {
                add("calls" to granted(Manifest.permission.CALL_PHONE))
                add("contacts" to granted(Manifest.permission.READ_CONTACTS))
                if (android.os.Build.VERSION.SDK_INT >= 33) add("notifications" to granted(Manifest.permission.POST_NOTIFICATIONS))
            }
        }) { askPermissions() }
        permissionButton("2. ", { listOf("Allow display over other apps" to AndroidSettings.canDrawOverlays(this)) }) {
            startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        permissionButton("3. ", { listOf("Battery: don't optimize" to batteryUnrestricted()) }) {
            startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        permissionButton("4. ", { listOf("Allow notification access (playback check)" to notificationAccess()) }) {
            startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        button("Test: show status") {
            thread { val out = Actions(AndroidDevice(this)).run("phone_status", JsonObject(emptyMap())); runOnUiThread { say(out.text) } }
        }

        label("Wake word test").textSize = 18f
        label("Say \"${WakeWordEngine.PHRASE}\": stop and pause pause the music, play resumes it, next and previous change the track. " +
            "A short beep confirms; a low tone means the player did not react. While an assistant uses the microphone, listening waits.").textSize = 14f
        permissionButton("5. ", { listOf("Allow microphone" to granted(Manifest.permission.RECORD_AUDIO)) }) {
            if (granted(Manifest.permission.RECORD_AUDIO)) say("The microphone is already allowed.")
            else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        }
        button("Start listening") { WakeWordService.start(this, "app button"); say("Listening started; close this screen and play music. It stops after 10 minutes with nothing playing.") }
        button("Stop listening") { WakeWordService.stop(this); say("Listening stopped.") }
        val source = button("") {}
        fun showSource() { source.text = "Microphone source: ${settings.wakeSource} (tap to switch)" }
        source.setOnClickListener {
            settings.wakeSource = if (settings.wakeSource == "VOICE_RECOGNITION") "VOICE_COMMUNICATION" else "VOICE_RECOGNITION"
            showSource(); say("Applies the next time listening starts.")
        }
        showSource()
        val threshold = button("") {}
        fun showThreshold() { threshold.text = "Threshold: ${settings.wakeThreshold} (lower hears more; tap to change)" }
        threshold.setOnClickListener {
            val steps = listOf(0.15f, 0.2f, 0.25f, 0.3f, 0.4f)
            settings.wakeThreshold = steps[(steps.indexOf(settings.wakeThreshold) + 1) % steps.size]
            showThreshold(); say("Applies the next time listening starts.")
        }
        showThreshold()
        val tone = button("") {}
        fun showTone() { tone.text = "Confirmation tone: ${if (settings.wakeTone) "on" else "off"} (tap to switch)" }
        tone.setOnClickListener { settings.wakeTone = !settings.wakeTone; showTone() }
        showTone()
        val handBack = button("") {}
        fun showHandBack() { handBack.text = "After stop or pause, open: ${settings.wakeHandBack.label} (tap to change)" }
        handBack.setOnClickListener { settings.wakeHandBack = settings.wakeHandBack.next(); showHandBack() }
        showHandBack()
        val afterPlay = button("") {}
        fun showAfterPlay() { afterPlay.text = "Offer listening after phone_play: ${if (settings.wakeAfterPlay) "on" else "off"} (tap to switch)" }
        afterPlay.setOnClickListener { settings.wakeAfterPlay = !settings.wakeAfterPlay; showAfterPlay() }
        showAfterPlay()
        button("Show test log") { say(WakeLog.read(this).lines().takeLast(60).reversed().joinToString("\n").ifBlank { "The test log is empty." }) }
        button("Share test log") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, WakeLog.read(this)), "Share the wake word test log"))
        }
        button("Clear test log") { WakeLog.clear(this); say("Test log cleared.") }
        status = TextView(this).apply { textSize = 14f; setPadding(0, pad, 0, 0) }.also(column::addView)

        setContentView(ScrollView(this).apply { addView(column, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) })
        settings.pairing?.let { url.setText(it.hubUrl); key.setText(it.key) }
        handleLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun handleLink(intent: Intent?) {
        val link = intent?.data?.toString() ?: return
        runCatching { Pairing.fromLink(link) }
            .onSuccess { url.setText(it.hubUrl); key.setText(it.key); connect() }
            .onFailure { say(it.message ?: "Not a pairing link.") }
    }

    private fun connect() {
        // A whole pairing link pasted into either field works too (Telegram shows it as plain text).
        val pasted = listOf(url.text.toString(), key.text.toString()).map { it.trim() }
            .firstNotNullOfOrNull { t -> Regex("aihub://pair\\S+").find(t)?.value }
        val pairing = try {
            if (pasted != null) Pairing.fromLink(pasted).also { url.setText(it.hubUrl); key.setText(it.key) }
            else Pairing(Pairing.normalize(url.text.toString()), key.text.toString().trim())
        } catch (e: IllegalArgumentException) {
            say(e.message ?: "Check the URL and key."); return
        }
        if (FirebaseApp.getApps(this).isEmpty()) {
            say("This build has no Firebase settings; install the build from the hub's release."); return
        }
        say("Connecting…")
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!task.isSuccessful) { say("Could not get a push token: ${task.exception?.message}"); return@addOnCompleteListener }
            val token = task.result
            thread {
                val message = try {
                    HubClient(pairing).register(token, HubMessagingService.deviceName(), BuildConfig.VERSION_NAME)
                    settings.pairing = pairing
                    "Connected. The hub can now reach this phone."
                } catch (e: Exception) {
                    "Not connected: ${e.message}"
                }
                runOnUiThread { say(message) }
            }
        }
    }

    private fun askPermissions() {
        val wanted = buildList {
            add(Manifest.permission.CALL_PHONE)
            add(Manifest.permission.READ_CONTACTS)
            if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot(::granted)
        if (wanted.isEmpty()) say("Those are already allowed.") else requestPermissions(wanted.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun batteryUnrestricted() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun notificationAccess() = AndroidDevice(this).mediaSessions() != null

    private fun marked(prefix: String, items: List<Pair<String, Boolean>>): CharSequence = SpannableStringBuilder(prefix).apply {
        items.forEachIndexed { i, (name, granted) ->
            if (i > 0) append(", ")
            append(name)
            if (granted) {
                append("\u00A0")
                val start = length
                append("\u2713")
                setSpan(ForegroundColorSpan(GRANTED_GREEN), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(StyleSpan(Typeface.BOLD), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /** The same for a screen reader, which may not read the check mark. */
    private fun described(prefix: String, items: List<Pair<String, Boolean>>) =
        prefix + items.joinToString { (name, granted) -> if (granted) "$name (already allowed)" else name }

    private fun refresh() {
        permissionLabels.forEach { it() }
        val ok = { granted: Boolean -> if (granted) "yes" else "NO" }
        val lines = listOf(
            "Paired: ${ok(settings.pairing != null)}",
            "Calls: ${ok(granted(Manifest.permission.CALL_PHONE))}, contacts: ${ok(granted(Manifest.permission.READ_CONTACTS))}" +
                if (android.os.Build.VERSION.SDK_INT >= 33) ", notifications: ${ok(granted(Manifest.permission.POST_NOTIFICATIONS))}" else "",
            "Display over other apps: ${ok(AndroidSettings.canDrawOverlays(this))}",
            "Battery unrestricted: ${ok(batteryUnrestricted())}",
            "Notification access (playback check): ${ok(notificationAccess())}",
            "Microphone (wake word test): ${ok(granted(Manifest.permission.RECORD_AUDIO))}",
            settings.lastStatus.takeIf { it.isNotEmpty() }?.let { "Last command: $it" } ?: "",
        )
        status.text = lines.filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun say(text: String) {
        refresh()
        status.text = "$text\n\n${status.text}"
    }

    private companion object {
        val GRANTED_GREEN = Color.rgb(0x1B, 0x7F, 0x2E)
    }
}
