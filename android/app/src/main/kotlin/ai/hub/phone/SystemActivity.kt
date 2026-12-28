package ai.hub.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import ai.hub.phone.core.AppActivity
import ai.hub.phone.core.AppOutcome
import ai.hub.phone.core.AppResult
import ai.hub.phone.core.CleanupReport
import ai.hub.phone.core.PhoneApp
import ai.hub.phone.core.PhoneApps
import ai.hub.phone.core.PhoneCleanup
import ai.hub.phone.core.WayOn

/**
 * What runs on the phone, in two parts: [WhatRunsPart] only looks; "Stop apps" stops one app, or all but those the phone needs and those the user keeps, and says what stopped,
 * stayed or could not be controlled. AI apps can also be held out of the background for good. Without AI Hub Test
 * Host it lists the apps to stop by hand.
 */
class SystemActivity : Activity() {
    private lateinit var content: LinearLayout
    private lateinit var said: TextView
    private lateinit var parts: LinearLayout
    private lateinit var whatRuns: WhatRunsPart

    /** The part on the screen: stopping, or only looking. */
    private var stopping = false
    private var found: List<PhoneApp>? = null

    /** Why the phone's apps cannot be listed or stopped from here. */
    private var problem: String? = null
    private var showNeeded = false

    /** An app the user stopped by itself, as it was then, and what became of it; without a result while that runs. */
    private class Single(val app: PhoneApp, val result: AppResult?)

    /** They keep their place in the list until the screen looks anew. */
    private val singles = linkedMapOf<String, Single>()
    private lateinit var pretended: View
    private val jobs = OneAtATime(this)
    private val settings by lazy { Settings(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = column()
        column.addView(titleBar("System"))
        column.gap(12)
        stopping = savedInstanceState?.getBoolean(STOPPING) == true
        parts = LinearLayout(this)
        column.addView(parts)
        pretended = warning(Admin.NOT_GENUINE)
        column.addView(pretended)
        column.gap(12)
        said = banner(selectable = true)
        column.addView(said, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        content = column()
        column.addView(content)
        whatRuns = WhatRunsPart(this, content)
        show(column)
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putBoolean(STOPPING, stopping)
    }

    override fun onResume() {
        super.onResume()
        Admin.shownOn(this)
        open()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        Admin.closed(requestCode)
    }

    override fun onPause() {
        whatRuns.stop()
        super.onPause()
    }

    private fun open() {
        pretended.visibility = if (Admin.pretended(this)) View.VISIBLE else View.GONE
        parts.removeAllViews()
        for ((i, part) in listOf("What runs" to false, "Stop apps" to true).withIndex()) {
            val (label, stops) = part
            val button = action(label, stops == stopping) {
                if (stopping != stops) {
                    stopping = stops
                    said.visibility = View.GONE
                    open()
                }
            }
            button.isSelected = stops == stopping
            parts.addView(button, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dp(10) })
        }
        if (stopping) {
            whatRuns.stop()
            draw()
            load()
        } else {
            whatRuns.start()
        }
    }

    private fun load() {
        if (!jobs.busy) singles.clear()
        jobs.start({ PhoneControl.apps(applicationContext) }, ::listed)
    }

    private fun listed(result: Result<List<PhoneApp>>) {
        found = result.getOrNull()
        problem = result.exceptionOrNull()?.reason()
        draw()
    }

    private fun Throwable.reason() = message ?: javaClass.simpleName

    /** Runs [what], then lists the apps again. A failure is shown, never swallowed. */
    private fun work(note: String, what: () -> String) {
        if (!jobs.busy) singles.clear()
        val started = jobs.start({
            val text = runCatching(what).getOrElse { "Not done: ${it.reason()}" }
            text to runCatching { PhoneControl.apps(applicationContext) }
        }) { result ->
            val (text, fresh) = result.getOrThrow()
            said.say(text, toTop = true)
            listed(fresh)
        }
        said.say(if (started) note else "One moment…", toTop = true)
        if (!started) draw()
    }

    private fun keep(app: PhoneApp, on: Boolean) {
        settings.keptApps = if (on) settings.keptApps + app.packageName else settings.keptApps - app.packageName
        draw()
    }

    /** Asks the first time, and whenever a messenger would fall silent. */
    private fun askThenClean(apps: PhoneApps) {
        val wanted = apps.toStop.map { it.packageName }.toSet()
        val messengers = apps.messengers
        if (settings.cleanupExplained && messengers.isEmpty()) return clean(wanted)
        fun go() {
            settings.cleanupExplained = true
            clean(wanted)
        }
        val names = messengers.joinToString(", ") { it.label }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Stop ${count(wanted.size)}?")
            .setMessage(
                STOPPED_MEANS +
                    if (messengers.isEmpty()) "" else "\n\nMessengers among them: $names.",
            )
            .setNegativeButton("Cancel", null)
        if (messengers.isEmpty()) {
            dialog.setPositiveButton("Stop") { _, _ -> go() }
        } else {
            dialog.setPositiveButton("Keep messengers") { _, _ ->
                settings.keptApps += messengers.map { it.packageName }
                go()
            }
            dialog.setNeutralButton("Stop them too") { _, _ -> go() }
        }
        dialog.show()
    }

    private fun clean(wanted: Set<String>) = work("Stopping the apps…") {
        val report = PhoneControl.cleanUp(applicationContext, wanted)
        val left = report.notControlled.size
        "Stopped ${count(report.stopped.size)}." + if (left == 0) "" else " ${count(left)} could not be kept stopped, see below."
    }

    /** Asks as [askThenClean] does. AI Hub's own background work loses nothing. */
    private fun askThenStop(app: PhoneApp) {
        val messenger = app.packageName in PhoneCleanup.MESSENGERS
        if (app.packageName == packageName || settings.cleanupExplained && !messenger) return stopOne(app)
        AlertDialog.Builder(this)
            .setTitle("Stop ${app.label}?")
            .setMessage(STOPPED_MEANS)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Stop") { _, _ ->
                settings.cleanupExplained = true
                stopOne(app)
            }
            .show()
    }

    /** The result stands in the app's own row, so the list stays where the user has scrolled it. */
    private fun stopOne(app: PhoneApp) {
        val name = app.packageName
        val started = jobs.start({
            val result = runCatching { PhoneControl.stopOne(applicationContext, name) }.getOrElse { AppResult(name, app.label, AppOutcome.FAILED, it.reason()) }
            result to runCatching { PhoneControl.apps(applicationContext) }
        }) { done ->
            val (result, fresh) = done.getOrThrow()
            singles[name] = Single(app, result)
            if (fresh.isFailure) said.say("${app.label}: ${result.words}", toTop = true)
            listed(fresh)
            readOut(name)
        }
        if (!started) {
            Toast.makeText(this, "One moment, still looking at what runs.", Toast.LENGTH_SHORT).show()
            return
        }
        singles[name] = Single(app, null)
        draw()
        readOut(name)
    }

    /** The list is drawn anew, which would take a screen reader back to its start. */
    private fun readOut(name: String) {
        if (!getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) return
        content.findViewWithTag<View>(name)?.run { post { performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) } }
    }

    private fun count(apps: Int) = "$apps app${if (apps == 1) "" else "s"}"

    private fun choose(choices: List<PhoneApp>) {
        val chosen = settings.keptApps.toMutableSet()
        AlertDialog.Builder(this)
            .setTitle("Never stop these apps")
            .setMultiChoiceItems(choices.map { it.label }.toTypedArray(), choices.map { it.packageName in chosen }.toBooleanArray()) { _, i, on ->
                if (on) chosen += choices[i].packageName else chosen -= choices[i].packageName
            }
            .setPositiveButton("Save") { _, _ ->
                settings.keptApps = chosen
                draw()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun draw() {
        if (!stopping) return
        content.removeAllViews()
        val apps = found
        val why = problem
        when {
            apps != null -> controlled(PhoneApps(apps, settings.keptApps))
            why != null -> byHand(why)
            else -> content.addView(muted("Looking at what runs…"))
        }
    }

    fun muted(value: String, size: Float = 15f) = text(value, size, Palette.muted).apply { setPadding(dp(4), 0, dp(4), 0) }

    private fun small(value: String) = text(value, 13f, Palette.muted)

    private fun controlled(apps: PhoneApps) {
        val card = box()
        card.addView(text("RUNNING APPS", 12f, Palette.muted, bold = true))
        card.addView(text(if (apps.toStop.isEmpty()) "Nothing to stop" else "${count(apps.toStop.size)} to stop", 24f, bold = true))
        card.addView(text("${apps.kept.count { it.running }} kept by you · ${apps.needed.size} needed by the phone", 14f, Palette.muted))
        card.gap(12)
        card.addView(if (apps.toStop.isEmpty()) action("Look again", false) { load() } else action("Stop ${count(apps.toStop.size)}") { askThenClean(apps) }.apply { usable(!jobs.busy) })
        content.addView(card)
        settings.lastCleanup?.let(::report)
        val (keptSingles, otherSingles) = singles.values.map { it.app }.partition { it.packageName in settings.keptApps }
        val toStop = PhoneApps.inPlace(apps.toStop, otherSingles)
        val kept = PhoneApps.inPlace(apps.kept, keptSingles)
        if (toStop.isNotEmpty()) list("CAN BE STOPPED", toStop) { stoppable(it, false, it in apps.toStop) }
        if (kept.isNotEmpty()) {
            list("KEPT · YOUR LIST", kept) { stoppable(it, true, it in apps.kept) }
            content.gap(8)
            content.addView(muted("Stopping all apps together leaves these running. An app's own Stop button still stops it; it stays on your list.", 13f))
        } else {
            content.addView(section("KEPT · YOUR LIST"))
            content.addView(muted("No apps yet. Turn on Keep for an app you want to leave running."))
        }
        content.gap(12)
        content.addView(action("Choose apps to keep", false) { choose(apps.choices) })
        if (apps.ai.isNotEmpty()) {
            list("AI APPS · NEVER IN THE BACKGROUND", apps.ai) { row(it.label, doing(it), restrictSwitch(it)) }
            content.gap(8)
            content.addView(muted("Switched on, Android ends the app's work soon after you leave it, also after a restart of the phone. This includes a voice chat you started yourself.", 13f))
            apps.ai.firstOrNull { it.assistant }?.let { assistant ->
                content.gap(8)
                content.addView(muted("${assistant.label} is the phone's assistant. Android keeps the assistant running, also with this switch on. To end that, choose None or another assistant.", 13f))
                content.gap(12)
                content.addView(action("Change the phone's assistant", false) { openAssistantSettings() })
            }
        }
        if (apps.needed.isNotEmpty()) {
            if (showNeeded) {
                list("NEEDED BY THE PHONE · NEVER STOPPED", apps.needed) { row(it.label, small(it.needed.orEmpty()), null) }
            } else {
                content.addView(section("NEEDED BY THE PHONE · NEVER STOPPED"))
                content.addView(action("Show ${count(apps.needed.size)}", false) {
                    showNeeded = true
                    draw()
                })
            }
        }
        limits("A cleanup stops what runs now. Another app or Android itself can start an app again; the phone's assistant comes back.")
    }

    /** A row with its own Stop. [listed] is false for an app that is only still shown because the user has just stopped it. */
    private fun stoppable(app: PhoneApp, kept: Boolean, listed: Boolean): LinearLayout {
        val single = singles[app.packageName]
        val detail = when {
            single == null -> doing(app)
            single.result == null -> small("Stopping…")
            else -> text(single.result.words, 13f, if (single.result.outcome == AppOutcome.STOPPED) Palette.green else Palette.amber)
        }
        detail.tag = app.packageName
        if (!listed) return row(app.label, detail, null)
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
        if (app.running) controls.addView(stopButton(app), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(12) })
        controls.addView(keepSwitch(app, kept))
        // Beside each other the app's name would get too little room.
        val narrow = resources.configuration.run { screenWidthDp / fontScale } < 380
        return if (narrow) column().apply {
            addView(row(app.label, detail, null))
            addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            gap(8)
        } else row(app.label, detail, controls)
    }

    private fun stopButton(app: PhoneApp) = text("Stop", 14f, bold = true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        minWidth = dp(56)
        setPadding(dp(12), 0, dp(12), 0)
        background = pressable(rounded(Palette.card, 14, Palette.line))
        contentDescription = "Stop ${app.label}"
        asButton { askThenStop(app) }
        usable(!jobs.busy)
    }

    private fun View.usable(on: Boolean) {
        isEnabled = on
        alpha = if (on) 1f else 0.4f
    }

    private fun openAssistantSettings() = try {
        startActivity(Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS))
    } catch (e: ActivityNotFoundException) {
        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }

    private fun list(title: String, apps: List<PhoneApp>, line: (PhoneApp) -> LinearLayout) {
        content.addView(section(title))
        content.addView(card().apply { apps.forEach { addView(line(it)) } })
    }

    private fun limits(first: String) {
        content.addView(section("WHAT ANDROID DOES NOT ALLOW"))
        content.addView(muted("$first\n\nAndroid does not say whether you or something else started an app, so AI Hub cannot block only the starts you did not make.", 13f))
    }

    private fun doing(app: PhoneApp) = small(listOfNotNull(app.activity.words, "the phone's assistant".takeIf { app.assistant }).joinToString(" · "))

    private fun switch(on: Boolean, description: String, change: (Boolean) -> Unit) = Switch(this).apply {
        isChecked = on
        contentDescription = description
        setOnCheckedChangeListener { _, checked -> change(checked) }
    }

    private fun keepSwitch(app: PhoneApp, on: Boolean) = switch(on, "Keep ${app.label} running") { keep(app, it) }.apply {
        text = "Keep"
        textSize = 14f
        setTextColor(Palette.muted)
        switchPadding = dp(8)
    }

    private fun restrictSwitch(app: PhoneApp) = switch(app.restricted, "Never let ${app.label} run in the background") { on ->
        work("Changing ${app.label}…") {
            PhoneControl.restrict(applicationContext, app.packageName, on)
            if (on) "${app.label} may no longer run in the background." else "${app.label} may run in the background again."
        }
    }.apply { isEnabled = app.needed == null || app.restricted }

    private fun report(report: CleanupReport) {
        val time = DateUtils.formatDateTime(this, report.at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
        content.addView(section("LAST CLEANUP · $time"))
        val card = box()
        fun group(title: String, color: Int, results: List<AppResult>, text: String) {
            if (results.isEmpty()) return
            if (card.childCount > 0) card.gap(10)
            card.addView(text("$title: ${results.size}", 14f, color, bold = true))
            card.addView(small(text))
        }
        fun reasons(results: List<AppResult>) = results.joinToString("\n") { listOfNotNull(it.label, it.why).joinToString(": ") }
        group("Could not be controlled", Palette.amber, report.notControlled, reasons(report.notControlled))
        group("Stopped", Palette.green, report.stopped, report.stopped.joinToString { it.label })
        group("Kept", Palette.text, report.kept, reasons(report.kept))
        if (card.childCount == 0) card.addView(small("Nothing ran that could be stopped."))
        content.addView(card)
    }

    /** What the user does so that the app with the rights answers, for the reason [why] that applies now. */
    fun wayOn(why: String, goal: WayOn.Goal, again: () -> Unit): LinearLayout = box().apply {
        val (helper, name) = PhoneControl.helper(context)
        val way = WayOn.of(why, name, goal)
        addView(text(way.title, 20f, bold = true).apply { if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
        gap(6)
        addView(text(if (goal == WayOn.Goal.STOP) "AI Hub stops other apps through $name." else "AI Hub sees what runs through $name. It changes nothing.", 14f, Palette.muted))
        way.message?.let {
            gap(10)
            addView(warning(it))
        }
        gap(12)
        addView(numbered(way.steps))
        gap(16)
        val open = when (way.go) {
            WayOn.Go.HELPER, WayOn.Go.AGAIN -> packageManager.getLaunchIntentForPackage(helper)
            WayOn.Go.DOWNLOAD -> Intent(Intent.ACTION_VIEW, Uri.parse(PhoneControl.TEST_HOST_APK))
            WayOn.Go.OWN_UPDATE -> Intent(context, ConfigActivity::class.java)
        }
        val againFirst = way.go == WayOn.Go.AGAIN || open == null
        val buttons = listOfNotNull(
            open?.let { action(way.button, !againFirst) { runCatching { startActivity(it) }.onFailure { e -> said.say("Android could not open it: ${e.reason()}", toTop = true) } } },
            action(WayOn.AGAIN, againFirst, again),
        )
        (if (againFirst) buttons.reversed() else buttons).forEachIndexed { i, button ->
            if (i > 0) gap(10)
            addView(button)
        }
        way.notes.forEach {
            gap(10)
            addView(text(it, 14f, Palette.muted))
        }
    }

    private fun lookAgain() {
        problem = null
        draw()
        load()
    }

    private fun byHand(why: String) {
        content.addView(wayOn(why, WayOn.Goal.STOP, ::lookAgain))
        content.addView(section("STOP BY HAND"))
        content.addView(muted("Open an app here and tap \"Force stop\". To keep it out of the background, open its battery usage there and choose \"Restricted\"."))
        val apps = PhoneControl.byHand(this)
        if (apps.isNotEmpty()) {
            content.gap(12)
            content.addView(card().apply { apps.forEach { addView(infoRow(it)) } })
        }
        if (MediaListener.lasting() == null) {
            content.gap(12)
            content.addView(muted("With notification access (under Permissions) this list also names other apps that work in the background."))
        }
        limits("Without ${PhoneControl.helper(this).second}, AI Hub cannot see all running apps.")
    }

    private fun infoRow(app: PhoneApp) =
        row(app.label, small(if (app.activity == AppActivity.SERVICE) "Has a lasting notification" else "AI app"), text("Open", 14f, Palette.accent, bold = true)) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null)))
        }

    private companion object {
        const val STOPPING = "stopping"
        const val STOPPED_MEANS = "A stopped app shows no messages, reminders or alarms until you open it again. Unsaved work in it can be lost."
    }
}
