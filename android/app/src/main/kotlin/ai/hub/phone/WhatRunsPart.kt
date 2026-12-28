package ai.hub.phone

import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import android.widget.TextView
import ai.hub.phone.core.AppActivity
import ai.hub.phone.core.RunningApp
import ai.hub.phone.core.RunningProcess
import ai.hub.phone.core.WayOn
import ai.hub.phone.core.WhatRuns

/**
 * The part of the System screen that only looks: every app and process that runs, and what each does as far as Android
 * says. It looks again every few seconds while it is on the screen, and keeps nothing.
 */
class WhatRunsPart(private val activity: SystemActivity, private val content: LinearLayout) {
    private val jobs = OneAtATime(activity)
    private val later = Handler(Looper.getMainLooper())
    private var on = false
    private var seen: WhatRuns? = null
    private var problem: String? = null
    private val open = mutableSetOf<Pair<String, Boolean>>()
    private var showAndroid = false

    fun start() {
        on = true
        draw()
        look()
    }

    fun stop() {
        on = false
        later.removeCallbacksAndMessages(null)
    }

    private fun look() {
        later.removeCallbacksAndMessages(null)
        jobs.start({ WhatRuns.parse(PhoneControl.ask(activity.applicationContext, "running", null, emptyList())) }) { result ->
            val before = seen to problem
            result.onSuccess { seen = it }
            problem = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
            if (!on) return@start
            if (before != seen to problem) draw()
            if (problem == null && looksByItself) later.postDelayed(::look, AGAIN_MS)
        }
    }

    /** A list that is drawn anew takes a screen reader back to its start. */
    private val looksByItself get() = !activity.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled

    private fun draw() {
        content.removeAllViews()
        val now = seen
        val why = problem
        when {
            now != null -> list(now, why)
            why != null -> content.addView(activity.wayOn(why, WayOn.Goal.LOOK) { again() })
            else -> content.addView(activity.muted("Looking at what runs…"))
        }
    }

    /** The list stays when a later look fails, so there is only room for what to do in one line. */
    private fun short(why: String) = WayOn.of(why, PhoneControl.helper(activity).second, WayOn.Goal.LOOK).run { message ?: "$title." }

    private fun again() {
        problem = null
        draw()
        look()
    }

    private fun list(now: WhatRuns, why: String?) {
        val card = activity.box()
        card.addView(activity.text("RUNNING NOW", 12f, Palette.muted, bold = true))
        card.addView(activity.text(count(now.apps.size, "app"), 24f, bold = true))
        card.addView(activity.text("${now.ongoing.size} with ongoing work · ${count(now.processes, "process", "es")} in all", 14f, Palette.muted))
        for (gap in listOfNotNull(why?.let { "This list is old. ${short(it)}" }) + now.gaps) {
            card.gap(8)
            card.addView(activity.warning(gap))
        }
        if (why != null || !looksByItself) {
            card.gap(12)
            card.addView(activity.action("Look again", false) { again() })
        } else {
            card.gap(8)
            card.addView(activity.text("Looks again every ${AGAIN_MS / 1000} seconds while you are here. Nothing is stopped or recorded.", 13f, Palette.muted))
        }
        content.addView(card)

        group("ONGOING WORK", now.ongoing)
        group("OTHER RUNNING APPS", now.working)
        group("IDLE, KEPT IN MEMORY", now.idle)
        android(now)
        content.addView(activity.section("WHAT ANDROID DOES NOT SHOW"))
        content.addView(activity.muted(LIMITS, 13f))
    }

    private fun group(title: String, apps: List<RunningApp>) {
        if (apps.isEmpty()) return
        content.addView(activity.section("$title · ${apps.size}"))
        content.addView(activity.card().apply { apps.forEach { app(it) } })
    }

    private fun LinearLayout.app(app: RunningApp) {
        val key = app.packageName to app.otherProfile
        val shown = key in open
        val doing = app.ongoing.ifEmpty { listOf(words(app.activity)) }.joinToString(" · ")
        val more = listOfNotNull(count(app.processes.size, "process", "es"), "other profile".takeIf { app.otherProfile }, app.needed?.let { "never stopped: ${it.replaceFirstChar(Char::lowercase)}" })
        val detail = activity.text("$doing\n${more.joinToString(" · ")}", 13f, Palette.muted)
        addView(activity.row(app.label, detail, activity.text(if (shown) "Hide" else "Show", 14f, Palette.accent, bold = true)) {
            if (!open.remove(key)) open += key
            draw()
        })
        if (shown) {
            addView(names("${app.packageName}\n\n" + app.processes.joinToString("\n") { "${it.within(app.packageName)}: ${words(it)}" }))
            gap(8)
        }
    }

    private fun android(now: WhatRuns) {
        content.addView(activity.section("ANDROID'S OWN · PROTECTED"))
        if (!showAndroid) {
            content.addView(activity.action("Show ${count(now.android.size, "part")} and ${count(now.system.size, "process", "es")}", false) { showAndroid = true; draw() })
            return
        }
        content.addView(activity.action("Hide Android's own", false) { showAndroid = false; draw() })
        content.gap(12)
        if (now.android.isNotEmpty()) content.addView(activity.card().apply { now.android.forEach { app(it) } })
        if (now.system.isNotEmpty()) {
            content.gap(12)
            content.addView(activity.box().apply {
                addView(activity.text("Processes that belong to no app", 16f, bold = true))
                gap(6)
                addView(names(now.system.joinToString("\n") { it.name }))
            })
        }
        content.gap(8)
        content.addView(activity.muted("Also ${count(now.kernelThreads, "thread")} of Android's kernel, which are only counted.", 13f))
    }

    /** Process names are long and have no spaces: they may break after a dot, a colon or an underscore. */
    private fun names(value: String): TextView = activity.text(value.replace(Regex("[._:/@-](?=\\S)"), "$0\u200B"), 13f, Palette.muted)

    private fun words(process: RunningProcess) = process.ongoing.ifEmpty { listOf(words(process.activity)) }.joinToString(" · ")

    private fun words(activity: AppActivity?) = activity?.words ?: "Android does not say what it does"

    private fun count(n: Int, one: String, more: String = "s") = "$n $one${if (n == 1) "" else more}"

    companion object {
        const val AGAIN_MS = 5_000L
        private const val LIMITS =
            "This list is what Android tells, not everything that happens.\n\n" +
                "• What a process does inside. \"Microphone in use\" or \"Phone call\" is what the app itself declared to Android.\n" +
                "• Calls, sound or recording that an app does not declare as ongoing work.\n" +
                "• Who started an app: you, another app or Android.\n" +
                "• Processes that started and ended between two looks."
    }
}
