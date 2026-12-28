package ai.hub.phone.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What an app does right now, from most to least active, in the words the user sees. */
enum class AppActivity(val wire: String, val words: String) {
    SCREEN("screen", "On the screen"),
    SERVICE("service", "Works in the background, with a notification"),
    ACTIVE("active", "Works in the background"),
    IDLE("idle", "Idle, kept in memory"),
    NONE("none", "Not running"),
}

/** [needed] says why the phone relies on the app; such an app is never stopped. */
data class PhoneApp(
    val packageName: String,
    val label: String,
    val activity: AppActivity,
    val needed: String? = null,
    val restricted: Boolean = false,
    val assistant: Boolean = false,
) {
    val running: Boolean get() = activity != AppActivity.NONE
}

/** The phone's apps, sorted by what a cleanup does with them. [kept] is the user's own list. */
class PhoneApps(apps: List<PhoneApp>, kept: Set<String>) {
    private val sorted = inPlace(apps, emptyList())
    val toStop: List<PhoneApp> = sorted.filter { it.running && it.needed == null && it.packageName !in kept }
    val kept: List<PhoneApp> = sorted.filter { it.needed == null && it.packageName in kept }
    val needed: List<PhoneApp> = sorted.filter { it.running && it.needed != null }
    val ai: List<PhoneApp> = sorted.filter { it.packageName in PhoneCleanup.AI_APPS }.sortedBy { it.label.lowercase() }

    /** What the user may put on the list. */
    val choices: List<PhoneApp> = sorted.filter { it.needed == null }.sortedBy { it.label.lowercase() }

    /** A stopped messenger is silent until it is opened. */
    val messengers: List<PhoneApp> = toStop.filter { it.packageName in PhoneCleanup.MESSENGERS }

    companion object {
        /**
         * [apps] from most to least active. An app of [held] stays where it was when the user acted on it, also when it
         * no longer runs, so that the list does not jump under the finger.
         */
        fun inPlace(apps: List<PhoneApp>, held: Collection<PhoneApp>): List<PhoneApp> {
            val before = held.associateBy { it.packageName }
            val now = apps.mapTo(HashSet()) { it.packageName }
            return (apps + held.filter { it.packageName !in now }).sortedWith(compareBy({ (before[it.packageName] ?: it).activity }, { it.label.lowercase() }))
        }
    }
}

enum class AppOutcome(val wire: String) { STOPPED("stopped"), KEPT("kept"), RESTARTED("restarted"), FAILED("failed") }

data class AppResult(val packageName: String, val label: String, val outcome: AppOutcome, val why: String? = null) {
    /** What became of this one app, when it was stopped by itself. */
    val words: String get() = when (outcome) {
        AppOutcome.STOPPED -> if (why == NOT_RUNNING) "It was no longer running." else listOfNotNull("Stopped.", why).joinToString(" ")
        AppOutcome.RESTARTED -> "It came back. ${why.orEmpty()}".trim()
        AppOutcome.KEPT -> "Not stopped, the phone needs it: ${why ?: "no reason given"}."
        AppOutcome.FAILED -> "Not stopped. ${why.orEmpty()}".trim()
    }

    companion object {
        /** Also Test Host's and Admin's own words. */
        const val NOT_RUNNING = "It was not running."
    }
}

/** What the last cleanup did, for the screen. */
data class CleanupReport(val at: Long, val results: List<AppResult>) {
    val stopped: List<AppResult> get() = results.filter { it.outcome == AppOutcome.STOPPED }
    val kept: List<AppResult> get() = results.filter { it.outcome == AppOutcome.KEPT }
    val notControlled: List<AppResult> get() = results.filter { it.outcome == AppOutcome.RESTARTED || it.outcome == AppOutcome.FAILED }

    fun toJson(): String = buildJsonObject {
        put("at", at)
        putJsonArray("results") {
            for (r in results) addJsonObject {
                put("package", r.packageName)
                put("label", r.label)
                put("result", r.outcome.wire)
                r.why?.let { put("why", it) }
            }
        }
    }.toString()

    companion object {
        fun parse(json: String): CleanupReport? = runCatching {
            val all = jsonObject(json, "Not a report.")
            CleanupReport(all.string("at")!!.toLong(), PhoneCleanup.results(all) { null })
        }.getOrNull()
    }
}

/** Reads what AI Hub Admin or AI Hub Test Host answers, and knows which apps are AI apps and messengers. */
object PhoneCleanup {
    val AI_APPS = setOf(
        "com.openai.chatgpt", "com.google.android.apps.bard", "com.google.android.googlequicksearchbox", "com.google.android.apps.googleassistant", "com.anthropic.claude",
        "com.microsoft.office.officehubrow", "ai.perplexity.app.android", "ai.x.grok", "com.deepseek.chat", "ai.mistral.chat", "com.facebook.stella", "com.poe.android",
    )
    val MESSENGERS = setOf("com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.viber.voip", "com.facebook.orca")

    fun apps(json: String): List<PhoneApp> = jsonObject(json, UNREADABLE).objects("apps").mapNotNull { app ->
        val name = app.string("package") ?: return@mapNotNull null
        PhoneApp(
            name,
            app.string("label") ?: name,
            // An unknown word is a newer Test Host's: the app does run.
            AppActivity.entries.find { it.wire == app.string("activity") } ?: AppActivity.ACTIVE,
            app.string("needed"),
            app.flag("restricted") == true,
            app.flag("assistant") == true,
        )
    }

    /** Every app of [asked] gets a result: one the answer leaves out counts as not stopped. */
    fun results(json: String, asked: List<PhoneApp>): List<AppResult> {
        val said = results(jsonObject(json, UNREADABLE)) { name -> asked.find { it.packageName == name }?.label }.associateBy { it.packageName }
        return asked.map { said[it.packageName] ?: AppResult(it.packageName, it.label, AppOutcome.FAILED, "No answer about this app.") }
    }

    internal fun results(answer: JsonObject, label: (String) -> String?): List<AppResult> = answer.objects("results").mapNotNull { r ->
        val name = r.string("package") ?: return@mapNotNull null
        AppResult(name, r.string("label") ?: label(name) ?: name, AppOutcome.entries.find { it.wire == r.string("result") } ?: AppOutcome.FAILED, r.string("why"))
    }

    /** Why a change to one app did not happen, or null when it did. */
    fun failure(json: String): String? =
        jsonObject(json, UNREADABLE).objects("results").firstOrNull { it.string("result") == "failed" }?.let { it.string("why") ?: "It could not be changed." }

    /** From Admin's version answer. */
    fun mayUpdate(json: String): Boolean = (jsonObject(json, UNREADABLE)["switches"] as? JsonObject)?.flag("update") == true

    /** When Admin has installed a new version, Android ends this app, so this is mostly read when there was none. */
    fun updated(json: String): String = if (jsonObject(json, UNREADABLE).flag("updated") == true) "Installed a new version." else "This is the newest version."

    internal const val UNREADABLE = "The other AI Hub app gave an answer this app cannot read. Update both apps."
}
