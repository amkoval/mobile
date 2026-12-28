package ai.hub.phone.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** [activity] is null when Android does not say; [ongoing] is work with a lasting notification, in Test Host's words. */
data class RunningProcess(val name: String, val activity: AppActivity?, val ongoing: List<String>) {
    /** What tells this process from the others of its app: names start with the app's own. */
    fun within(packageName: String): String = if (name == packageName) "Main process" else name.removePrefix("$packageName:")
}

data class RunningApp(
    val packageName: String,
    val label: String,
    val activity: AppActivity?,
    val system: Boolean,
    val otherProfile: Boolean,
    val needed: String?,
    val processes: List<RunningProcess>,
) {
    val ongoing: List<String> = processes.flatMap { it.ongoing }.distinct()
}

/** Everything that ran at one look, as AI Hub Test Host answers it. [gaps] says what Android did not tell this time. */
data class WhatRuns(val apps: List<RunningApp>, val system: List<RunningProcess>, val kernelThreads: Int, val gaps: List<String>) {
    /** Ongoing work is shown whoever does it, also a part of Android. */
    val ongoing: List<RunningApp> get() = apps.filter { it.ongoing.isNotEmpty() }
    val working: List<RunningApp> get() = ordinary.filter { it.activity != AppActivity.IDLE }
    val idle: List<RunningApp> get() = ordinary.filter { it.activity == AppActivity.IDLE }
    val android: List<RunningApp> get() = apps.filter { it.ongoing.isEmpty() && it.system }
    val processes: Int get() = apps.sumOf { it.processes.size } + system.size

    private val ordinary get() = apps.filter { it.ongoing.isEmpty() && !it.system }

    companion object {
        fun parse(json: String): WhatRuns {
            val all = jsonObject(json, PhoneCleanup.UNREADABLE)
            require(all["apps"] is JsonArray) { PhoneCleanup.UNREADABLE }
            val apps = all.objects("apps").mapNotNull { app ->
                val name = app.string("package") ?: return@mapNotNull null
                RunningApp(
                    name, app.string("label") ?: name, activity(app), app.flag("system") == true, app.flag("other_profile") == true, app.string("needed"),
                    app.objects("processes").mapNotNull(::process),
                )
            }
            return WhatRuns(
                apps.sortedWith(compareBy({ it.activity ?: AppActivity.NONE }, { it.label.lowercase() }, { it.packageName }, { it.otherProfile })),
                all.objects("system").mapNotNull(::process).sortedBy { it.name.lowercase() },
                all.int("kernel_threads") ?: 0,
                all.texts("gaps"),
            )
        }

        private fun activity(from: JsonObject) = AppActivity.entries.find { it.wire == from.string("activity") }
        private fun process(from: JsonObject) = from.string("name")?.let { RunningProcess(it, activity(from), from.texts("ongoing")) }
        private fun JsonObject.texts(name: String) = (this[name] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    }
}
