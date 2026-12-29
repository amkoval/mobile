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
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.format.DateFormat
import android.text.util.Linkify
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import ai.hub.phone.core.Answers
import ai.hub.phone.core.CommandRun
import ai.hub.phone.core.DrivingTalk
import ai.hub.phone.core.Inbox
import ai.hub.phone.core.InboxItem
import ai.hub.phone.core.ItemKind
import ai.hub.phone.core.RecentCommands
import ai.hub.phone.core.SignInCode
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
    /** Sign-in codes typed but not sent, by item. Only in memory, never in the saved state. */
    private val codes = mutableMapOf<String, String>()
    /** What the hub said when it refused an answer, by item, shown on the item's own card. */
    private val refusals = mutableMapOf<String, String>()
    private var shown: List<Any?>? = null
    private var pastOpen = false
    /** Ended commands leave the screen by their age, so it is drawn again now and then, though nothing else changed. */
    private val tick = object : Runnable {
        override fun run() {
            draw()
            content.postDelayed(this, 30_000)
        }
    }
    private val jobs = OneAtATime(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        savedInstanceState?.let { saved ->
            val keys = saved.getStringArrayList(DRAFT_KEYS).orEmpty()
            val texts = saved.getStringArrayList(DRAFT_TEXTS).orEmpty()
            drafts.putAll(keys.zip(texts))
        }
        val column = column()
        column.addView(titleBar("Waiting for you"))
        column.gap(12)
        said = banner()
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
        content.postDelayed(tick, 30_000)
        thread { Hub.refresh(applicationContext) }
    }

    override fun onPause() {
        content.removeCallbacks(tick)
        Hub.listener = null
        super.onPause()
    }

    /** Typed answers survive a turn of the phone, which builds the screen anew. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(DRAFT_KEYS, ArrayList(drafts.keys))
        outState.putStringArrayList(DRAFT_TEXTS, ArrayList(drafts.values))
    }

    /** Runs `what` in the background, one at a time, and shows what it returns. */
    private fun work(what: () -> String?) {
        val started = jobs.start(what) { result ->
            result.getOrElse { it.message ?: it.javaClass.simpleName }?.let(::say)
            draw()
        }
        if (!started) say("One moment…")
    }

    /** The line is at the top: it comes into view, also when the user tapped far down the list. */
    private fun say(text: String) = said.say(text, toTop = true)

    /**
     * Sends one answer to [item]. When the hub refuses it, its reason stays on the item's card,
     * next to the button that was tapped, until the next try; nothing fails without a word.
     */
    private fun answer(item: InboxItem, signed: String? = null, payload: () -> String) {
        if (jobs.busy) return say("One moment…")
        refusals.remove(item.key)
        work {
            val (ok, text) = Hub.send(applicationContext, payload(), signed)
            runOnUiThread { if (ok) answered(item) else refusals[item.key] = text }
            if (ok) text else null
        }
    }

    private fun draw() {
        val inbox = Hub.cached(this)
        codes.keys.retainAll(inbox?.waiting.orEmpty().map { it.key }.toSet())
        age.text = inbox?.let { "As of ${DateFormat.getTimeFormat(this).format(Date(it.atMs))}" }.orEmpty()
        // Drawn again only when something changed, so that it does not close the keyboard under the user's fingers.
        val commands = RecentCommands.split(inbox?.commands.orEmpty(), System.currentTimeMillis())
        val now = listOf(inbox?.copy(atMs = 0), commands, pastOpen, refusals.toMap(), settings.inboxError, settings.keyApproved, settings.keyCode, settings.commandsApproved, settings.commandNumber, DrivingService.running, settings.pairing)
        if (now == shown) return
        shown = now
        content.removeAllViews()
        if (settings.pairing == null) {
            content.addView(text("Connect the app to the hub under Configuration first.", 15f, Palette.muted))
            return
        }
        settings.inboxError?.let { notice("Hub not reached: $it") }
        if (inbox == null) return
        if (!inbox.bridgeAlive) notice("The home computer is offline, so nothing moves on until it is back.")
        if (inbox.automationsStopped) notice("Automations are stopped.")
        if (!settings.keyApproved) key()
        if (inbox.waiting.isEmpty()) content.addView(text("Nothing waits for you.", 16f).apply { setPadding(dp(4), dp(16), dp(4), 0) })
        inbox.waiting.forEach(::item)
        if (commands.recent.isNotEmpty()) {
            content.addView(section("COMMANDS ON THE HOME COMPUTER"))
            commands.recent.forEach(::ran)
        }
        driving(inbox)
        if (inbox.running.isNotEmpty()) {
            content.addView(section("RUNNING"))
            val card = card()
            inbox.running.forEach { card.addView(row(it.title, text(listOfNotNull(it.state, it.progress).joinToString(" · "), 13f, Palette.muted), null)) }
            content.addView(card)
        }
        cleanup()
        if (inbox.confirmKey != null) commandKey()
        pastCommands(commands.past)
    }

    /** The older commands stay out of the way: one quiet row, which unfolds them in place. */
    private fun pastCommands(past: List<CommandRun>) {
        if (past.isEmpty()) return
        content.addView(text("${if (pastOpen) "Hide past" else "Past"} commands (${past.size})", 14f, Palette.muted).apply {
            setPadding(dp(4), dp(20), dp(4), dp(8))
            asButton { pastOpen = !pastOpen; draw() }
        })
        if (pastOpen) past.forEach(::ran)
    }

    /** The way to the Cleanup screen, as sessions the hub started pile up, and to who holds the agent limits. */
    private fun cleanup() {
        content.addView(section("SESSIONS"))
        val card = box()
        card.addView(text("Every hub task leaves agent sessions behind. Review them: active ones stay, dead ones can go, you pick among the stale ones.", 14f, Palette.muted))
        card.gap(12)
        card.addView(action("Clean up sessions", false) { startActivity(Intent(this, CleanupActivity::class.java)) })
        card.gap(10)
        card.addView(action("Agent limits", false) { startActivity(Intent(this, LimitsActivity::class.java)) })
        content.addView(card)
    }

    private fun notice(value: String) = content.addView(warning(value).apply { setPadding(dp(4), dp(8), dp(4), 0) })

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
        content.addSpaced(card)
    }

    /** The second key, which allows commands. Its number is compared when the admin service is installed. */
    private fun commandKey() {
        content.addView(section("KEY FOR COMMANDS"))
        val card = box()
        val number = settings.commandNumber
        if (number == null) {
            card.addView(text("Commands on the home computer that delete or change things need your fingerprint or PIN each time. For this the phone makes a second key. You confirm its code once, in Claude or ChatGPT.", 14f, Palette.muted))
            card.gap(12)
            card.addView(action("Make the key for commands") { work { Hub.enrollCommands(applicationContext); null } })
            return content.addView(card)
        }
        val code = number.take(8)
        if (settings.commandsApproved) {
            card.addView(text("This phone can allow commands, with your fingerprint or PIN each time.", 14f, Palette.muted))
        } else {
            card.addView(text("Say or paste in Claude or ChatGPT: \"AI Hub, approve phone code\" and the code. Approve no other code than this one.", 14f, Palette.muted))
            card.addView(text(code.chunked(4).joinToString(" "), 28f, bold = true).apply { setPadding(0, dp(10), 0, dp(10)); setTextIsSelectable(true) })
            card.addView(
                action("Copy the code") {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AI Hub", "AI Hub, approve phone code $code"))
                    say("Copied. Paste it in Claude or ChatGPT.")
                },
            )
            card.gap(10)
            card.addView(action("I have approved this code", false) { work { if (Hub.enrollCommands(applicationContext)) "This phone can allow commands now." else "The hub has no approval for this code yet." } })
        }
        card.gap(12)
        card.addView(text("Number of this key, to compare on the home computer:", 14f, Palette.muted))
        card.addView(text(number.chunked(4).joinToString(" "), 16f).apply { typeface = Typeface.MONOSPACE; setPadding(0, dp(6), 0, 0); setTextIsSelectable(true) })
        content.addView(card)
    }

    /** A command that needed the phone, and how it ended. A tap shows all of its output. */
    private fun ran(run: CommandRun) {
        val card = box()
        val time = run.requestedAtMs?.let { DateFormat.getTimeFormat(this).format(Date(it)) }
        val bad = run.state == "failed" || run.state == "refused"
        card.addView(text(listOfNotNull(run.state.uppercase(), run.outcome, time).joinToString(" · "), 12f, if (bad) Palette.amber else Palette.muted, bold = true))
        card.gap(4)
        card.addView(text(run.title, 16f, bold = true))
        card.gap(6)
        val lines = mutableListOf<TextView>()
        fun part(value: String, color: Int) = text(value, 13f, color).apply { typeface = Typeface.MONOSPACE; maxLines = SHORT; lines += this }
        card.addView(part(run.command, Palette.text))
        run.output?.takeIf { it.isNotBlank() }?.let { card.gap(6); card.addView(part(it.trim(), Palette.muted)) }
        card.asButton { lines.forEach { it.maxLines = if (it.maxLines == SHORT) Int.MAX_VALUE else SHORT } }
        content.addSpaced(card)
    }

    private fun item(item: InboxItem) {
        val card = box()
        val kind = when (item.kind) {
            ItemKind.QUESTION -> "QUESTION"
            ItemKind.MESSAGE -> "MESSAGE"
            ItemKind.CODE -> "SIGN-IN · NEEDS A CODE"
            else -> if (item.confirm) "COMMAND · NEEDS YOUR FINGERPRINT OR PIN" else if (item.highRisk) "PERMISSION · HIGH RISK" else "PERMISSION"
        }
        card.addView(text(kind, 12f, if (item.highRisk) Palette.amber else Palette.muted, bold = true))
        card.gap(4)
        card.addView(text(item.title, 16f, bold = true))
        card.gap(6)
        card.addView(text(item.text, 14f).apply {
            setTextIsSelectable(true)
            if (item.confirm) typeface = Typeface.MONOSPACE
            // The whole address stays readable, so a link shows where it goes. Commands get none: a tap there must not leave the card.
            if (item.kind == ItemKind.MESSAGE) Linkify.addLinks(this, WEB_LINK, null)
        })
        item.expiresAtMs?.let { card.addView(text("Until ${DateFormat.getTimeFormat(this).format(Date(it))}", 12f, Palette.muted).apply { setPadding(0, dp(6), 0, 0) }) }
        if (settings.keyApproved) {
            card.gap(12)
            if (item.confirm) decideCommand(card, item) else if (item.asks) decide(card, item) else if (item.kind == ItemKind.CODE) code(card, item) else reply(card, item)
            refusals[item.key]?.let { card.addView(warning("Not sent: $it").apply { setPadding(0, dp(10), 0, 0) }) }
        }
        content.addSpaced(card)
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
                .getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
        }
        // Another app drawn over this one must not lend it the tap.
        allow.filterTouchesWhenObscured = true
        buttons.addView(allow, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        card.addView(buttons)
    }

    /** Deny is a tap. Allow needs the key for commands, and so the fingerprint or PIN; that prompt is the second question. */
    private fun decideCommand(card: LinearLayout, item: InboxItem) {
        val buttons = LinearLayout(this)
        buttons.addView(action("Deny", false) { answer(item) { Answers.decision(item, false, Via.TAP, System.currentTimeMillis()) } }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (!item.intact) card.addView(warning("This text is not the one the home computer wrote, so it cannot be allowed.").apply { setPadding(0, 0, 0, dp(10)) })
        else if (!settings.commandsApproved) card.addView(text("To allow it, set up the key for commands at the end of this screen.", 14f, Palette.amber).apply { setPadding(0, 0, 0, dp(10)) })
        else {
            val allow = action("Allow") {
                if (jobs.busy) return@action say("One moment…")
                val payload = Answers.decision(item, true, Via.TAP, System.currentTimeMillis())
                Hub.commandSigner.sign(this, item.title, payload) { result ->
                    result.onSuccess { signed ->
                        SignInCode.keyOn(item)?.let { settings.codeKeys += it to System.currentTimeMillis() + SignInCode.VALID_MS }
                        answer(item, signed) { payload }
                    }.onFailure { refusals[item.key] = it.message ?: it.javaClass.simpleName; draw() }
                }
            }
            allow.filterTouchesWhenObscured = true
            buttons.addView(allow, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        }
        card.addView(buttons)
    }

    /** The link and the field for its code, only for the sign-in that was allowed on this phone. */
    private fun code(card: LinearLayout, item: InboxItem) {
        if (SignInCode.keyOf(item) !in settings.codeKeys || !SignInCode.linkOk(item.url)) {
            card.addView(warning("This does not belong to a sign-in you allowed on this phone in the last minutes, so it gets no code here."))
            return
        }
        card.addView(text("It belongs to the sign-in you allowed on this phone.", 14f, Palette.muted))
        card.gap(10)
        card.addView(action("Open the link", false) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url))) }.onFailure { say("No browser could open the link.") }
        })
        card.gap(10)
        val field = input("The code Google shows", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            setText(codes[item.key].orEmpty())
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable) { codes[item.key] = s.toString() }
            })
        }
        card.addView(field)
        card.gap(10)
        card.addView(action("Send the code") {
            val typed = field.text.toString().trim()
            if (!SignInCode.valid(typed)) say("Paste the whole code that Google shows first.")
            else answer(item) { Answers.code(item, SignInCode.seal(item, typed), System.currentTimeMillis()) }
        }.apply { filterTouchesWhenObscured = true })
    }

    private fun reply(card: LinearLayout, item: InboxItem) {
        val type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val field = input(if (item.kind == ItemKind.MESSAGE) "Your reply" else "Your answer", type).apply {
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
        codes.remove(item.key)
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
        /** Lines of a command or its output before a tap shows the rest. */
        private const val SHORT = 6
        /** Only https, without the punctuation of the sentence around it. */
        private val WEB_LINK = java.util.regex.Pattern.compile("""https://\S*[\p{L}\p{N}/=]""")
        private const val DRAFT_KEYS = "draft_keys"
        private const val DRAFT_TEXTS = "draft_texts"

        fun open(context: Context): PendingIntent =
            PendingIntent.getActivity(context, 0, Intent(context, InboxActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
    }
}
