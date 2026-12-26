package ai.hub.phone

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputType
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ai.hub.phone.core.Answers
import ai.hub.phone.core.DrivingTalk
import ai.hub.phone.core.Inbox
import ai.hub.phone.core.InboxItem
import ai.hub.phone.core.ItemKind
import ai.hub.phone.core.Spoken
import ai.hub.phone.core.Via
import java.util.Date
import kotlin.concurrent.thread

/** What waits for the user, with its answers, what runs, and hands-free mode. */
class InboxActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var content: LinearLayout
    private lateinit var said: TextView
    private lateinit var age: TextView
    /** Answers typed but not sent, by item, so that a new inbox does not wipe them. */
    private val drafts = mutableMapOf<String, String>()
    /** What the hub said when it refused an answer, by item, shown on the item's own card. */
    private val refusals = mutableMapOf<String, String>()
    private var shown: List<Any?>? = null
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        val column = column()
        column.addView(titleBar("Waiting for you"))
        column.gap(12)
        said = text("", 14f).apply { background = rounded(Palette.card, 16, Palette.line); setPadding(dp(16), dp(12), dp(16), dp(12)); visibility = View.GONE }
        column.addView(said)
        content = column()
        column.addView(content)
        age = text("", 12f, Palette.muted).apply { setPadding(dp(4), dp(16), dp(4), 0) }
        column.addView(age)
        show(column)
    }

    override fun onResume() {
        super.onResume()
        Hub.listener = ::draw
        draw()
        thread { Hub.refresh(applicationContext) }
    }

    override fun onPause() {
        Hub.listener = null
        super.onPause()
    }

    /** Runs `what` in the background, one at a time, and shows what it returns. */
    private fun work(what: () -> String?) {
        if (busy) return say("One moment…")
        busy = true
        thread {
            val text = runCatching(what).getOrElse { it.message ?: it.javaClass.simpleName }
            runOnUiThread {
                busy = false
                text?.let(::say)
                draw()
            }
        }
    }

    private fun say(text: String) {
        said.text = text
        said.visibility = View.VISIBLE
        // The line is at the top: bring it into view, also when the user tapped far down the list.
        (said.parent?.parent as? ScrollView)?.let { scroll -> scroll.post { scroll.smoothScrollTo(0, 0) } }
    }

    /**
     * Sends one answer to [item]. When the hub refuses it, its reason stays on the item's card,
     * next to the button that was tapped, until the next try; nothing fails without a word.
     */
    private fun answer(item: InboxItem, payload: () -> String) {
        if (busy) return say("One moment…")
        refusals.remove(item.key)
        work {
            val (ok, text) = Hub.send(applicationContext, payload())
            runOnUiThread { if (ok) answered(item) else refusals[item.key] = text }
            if (ok) text else null
        }
    }

    private fun draw() {
        val inbox = Hub.cached(this)
        age.text = inbox?.let { "As of ${DateFormat.getTimeFormat(this).format(Date(it.atMs))}" }.orEmpty()
        // Drawn again only when something changed, so that it does not close the keyboard under the user's fingers.
        val now = listOf(inbox?.copy(atMs = 0), refusals.toMap(), settings.inboxError, settings.keyApproved, settings.keyCode, DrivingService.running, settings.pairing)
        if (now == shown) return
        shown = now
        content.removeAllViews()
        if (settings.pairing == null) {
            content.addView(text("Connect the app to the hub under Configuration first.", 15f, Palette.muted))
            return
        }
        settings.inboxError?.let { content.addView(text("Hub not reached: $it", 14f, Palette.amber).apply { setPadding(dp(4), dp(8), dp(4), 0) }) }
        if (inbox == null) return
        if (!inbox.bridgeAlive) content.addView(text("The home computer is offline, so nothing moves on until it is back.", 14f, Palette.amber).apply { setPadding(dp(4), dp(8), dp(4), 0) })
        if (inbox.automationsStopped) content.addView(text("Automations are stopped.", 14f, Palette.amber).apply { setPadding(dp(4), dp(8), dp(4), 0) })
        if (!settings.keyApproved) key()
        if (inbox.waiting.isEmpty()) content.addView(text("Nothing waits for you.", 16f).apply { setPadding(dp(4), dp(16), dp(4), 0) })
        inbox.waiting.forEach(::item)
        driving(inbox)
        if (inbox.running.isNotEmpty()) {
            content.addView(section("RUNNING"))
            val card = card()
            inbox.running.forEach { card.addView(row(it.title, text(listOfNotNull(it.state, it.progress).joinToString(" · "), 13f, Palette.muted), null)) }
            content.addView(card)
        }
        cleanup()
    }

    /** The way to the Cleanup screen: sessions the hub started pile up. */
    private fun cleanup() {
        content.addView(section("SESSIONS"))
        val card = box()
        card.addView(text("Every hub task leaves agent sessions behind. Review them: active ones stay, dead ones can go, you pick among the stale ones.", 14f, Palette.muted))
        card.gap(12)
        card.addView(action("Clean up sessions", false) { startActivity(Intent(this, CleanupActivity::class.java)) })
        content.addView(card)
    }

    private fun box(): LinearLayout = card().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }

    private fun add(card: View) = content.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })

    /** Until the hub knows this phone's own key, the list can be read and not answered. */
    private fun key() {
        val card = box()
        card.addView(text("Let this phone answer", 16f, bold = true))
        val code = settings.keyCode
        card.gap(6)
        if (code == null) {
            card.addView(text("The phone makes its own key and shows a code. You confirm the code once, in Claude or ChatGPT.", 14f, Palette.muted))
            card.gap(12)
            card.addView(action("Make the key") { work { Hub.enroll(applicationContext); null } })
        } else {
            card.addView(text("Say or paste in Claude or ChatGPT: \"AI Hub, approve phone code\" and the code.", 14f, Palette.muted))
            card.addView(text(code.chunked(4).joinToString(" "), 28f, bold = true).apply { setPadding(0, dp(10), 0, dp(10)); setTextIsSelectable(true) })
            card.addView(
                action("Copy") {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AI Hub", "AI Hub, approve phone code $code"))
                    say("Copied. Paste it in Claude or ChatGPT.")
                },
            )
            card.gap(10)
            card.addView(action("I have approved it", false) { work { if (Hub.enroll(applicationContext)) "This phone can answer now." else "The hub has no approval for this code yet." } })
        }
        add(card)
    }

    private fun item(item: InboxItem) {
        val card = box()
        val kind = when (item.kind) {
            ItemKind.QUESTION -> "QUESTION"
            ItemKind.MESSAGE -> "MESSAGE"
            else -> if (item.highRisk) "PERMISSION · HIGH RISK" else "PERMISSION"
        }
        card.addView(text(kind, 12f, if (item.highRisk) Palette.amber else Palette.muted, bold = true))
        card.gap(4)
        card.addView(text(item.title, 16f, bold = true))
        card.gap(6)
        card.addView(text(item.text, 14f).apply { setTextIsSelectable(true) })
        item.expiresAtMs?.let { card.addView(text("Until ${DateFormat.getTimeFormat(this).format(Date(it))}", 12f, Palette.muted).apply { setPadding(0, dp(6), 0, 0) }) }
        if (settings.keyApproved) {
            card.gap(12)
            if (item.asks) decide(card, item) else reply(card, item)
            refusals[item.key]?.let { card.addView(text("Not sent: $it", 14f, Palette.amber).apply { setPadding(0, dp(10), 0, 0); setTextIsSelectable(true) }) }
        }
        add(card)
    }

    private fun decide(card: LinearLayout, item: InboxItem) {
        val buttons = LinearLayout(this)
        fun send(allow: Boolean) = answer(item) { Answers.decision(item, allow, Via.TAP, System.currentTimeMillis()) }
        buttons.addView(action("Deny", false) { send(false) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val allow = action("Allow") {
            if (!item.highRisk) send(true)
            else if (getSystemService(KeyguardManager::class.java).isDeviceLocked) say("Unlock the phone first.")
            else AlertDialog.Builder(this).setTitle("Allow this high-risk request?").setMessage(item.text)
                .setPositiveButton("Allow once") { _, _ -> send(true) }.setNegativeButton("Cancel", null).show()
        }
        // Another app drawn over this one must not lend it the tap.
        allow.filterTouchesWhenObscured = true
        buttons.addView(allow, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        card.addView(buttons)
    }

    private fun reply(card: LinearLayout, item: InboxItem) {
        val field = EditText(this).apply {
            hint = if (item.kind == ItemKind.MESSAGE) "Your reply" else "Your answer"
            contentDescription = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextColor(Palette.text)
            setHintTextColor(Palette.muted)
            background = rounded(Palette.background, 12, Palette.line)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setText(drafts[item.key].orEmpty())
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable) { drafts[item.key] = s.toString() }
            })
        }
        card.addView(field)
        card.gap(10)
        val message = item.kind == ItemKind.MESSAGE
        val send = action(if (message) "Reply" else "Send answer") {
            val typed = field.text.toString().trim()
            if (typed.isEmpty()) say(if (message) "Write a reply first." else "Write an answer first.")
            else answer(item) { Answers.reply(item, typed, Via.TAP, System.currentTimeMillis()) }
        }
        if (!message) return card.addView(send)
        val buttons = LinearLayout(this)
        buttons.addView(
            action("Done", false) { answer(item) { Answers.done(item, System.currentTimeMillis()) } },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        buttons.addView(send, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        card.addView(buttons)
    }

    /** Forgets the draft, and the message's notification, which the hub no longer keeps. */
    private fun answered(item: InboxItem) {
        drafts.remove(item.key)
        refusals.remove(item.key)
        if (item.kind == ItemKind.MESSAGE) runCatching { getSystemService(android.app.NotificationManager::class.java).cancel(item.id.hashCode()) }
    }

    private fun driving(inbox: Inbox) {
        val on = inbox.handsFree(System.currentTimeMillis())
        content.addView(section("HANDS-FREE MODE"))
        val card = box()
        card.addView(
            text(
                if (on) "On until ${DateFormat.getTimeFormat(this).format(Date(inbox.handsFreeUntilMs!!))}. Risky requests wait until you are parked."
                else "For driving: the phone reads aloud what needs you. You can say yes to small changes; risky requests wait until you are parked.",
                14f, Palette.muted,
            ),
        )
        card.gap(12)
        if (on) {
            if (!DrivingService.running) {
                card.addView(action("Read aloud on this phone") { withMicrophone(START) })
                card.gap(10)
            }
            card.addView(action("I'm parked", DrivingService.running) { work { DrivingService.park(applicationContext) } })
        } else if (settings.keyApproved) {
            card.addView(action("Start hands-free mode") { withMicrophone(SWITCH) })
            card.gap(10)
            card.addView(action("Try the voice", false) { withMicrophone(TRY) })
        } else {
            card.addView(text("This phone must be allowed to answer first.", 14f, Palette.amber))
        }
        content.addView(card)
    }

    private fun withMicrophone(then: Int) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) proceed(then)
        else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), then)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) proceed(requestCode) else say("Hands-free mode needs the microphone. Allow it under Permissions.")
    }

    private fun proceed(then: Int) = when (then) {
        TRY -> work(::tryVoice)
        START -> DrivingService.start(this)
        else -> work {
            val (ok, text) = Hub.send(applicationContext, Answers.handsFree(true, System.currentTimeMillis()))
            if (ok) runOnUiThread { DrivingService.start(this) }
            text
        }
    }

    /** One question that does nothing, to hear how well the phone understands in the car. Every try is in the log. */
    private fun tryVoice(): String {
        val voice = AndroidVoice(applicationContext)
        try {
            if (!voice.say("This is a test. Say yes, no, or later.")) return "The phone could not speak. Is a call running?"
            val heard = voice.hear(DrivingTalk.LISTEN_MS) ?: return voice.deaf ?: "Heard nothing, which counts as later."
            val meaning = Spoken.parse(heard)
            voice.say(if (meaning == Spoken.UNCLEAR) "I did not get that." else "I understood ${meaning.name.lowercase()}.")
            return "Heard \"$heard\", understood as ${meaning.name.lowercase()}."
        } finally {
            voice.close()
        }
    }

    companion object {
        private const val SWITCH = 1
        private const val START = 2
        private const val TRY = 3

        fun open(context: Context): PendingIntent =
            PendingIntent.getActivity(context, 0, Intent(context, InboxActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
    }
}
