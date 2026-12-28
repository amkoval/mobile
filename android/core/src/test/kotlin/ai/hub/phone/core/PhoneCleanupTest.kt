package ai.hub.phone.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class PhoneCleanupTest {
    private val state = """{"apps":[
        {"package":"com.example.notes","label":"Notes","activity":"idle","needed":null,"restricted":false,"assistant":false},
        {"package":"com.openai.chatgpt","label":"ChatGPT","activity":"service","needed":null,"restricted":true,"assistant":false},
        {"package":"com.whatsapp","label":"WhatsApp","activity":"active","needed":null,"restricted":false,"assistant":false},
        {"package":"com.anthropic.claude","label":"Claude","activity":"none","needed":null,"restricted":false,"assistant":false},
        {"package":"com.example.keys","label":"Keyboard","activity":"active","needed":"Keyboard","restricted":false,"assistant":false},
        {"package":"com.example.new","activity":"brand-new"}]}"""

    @Test
    fun sortsTheAppsByWhatACleanupDoes() {
        val apps = PhoneApps(PhoneCleanup.apps(state), setOf("com.example.notes", "com.example.keys", "com.anthropic.claude"))
        assertEquals(listOf("ChatGPT", "com.example.new", "WhatsApp"), apps.toStop.map { it.label })
        assertEquals(listOf("Notes", "Claude"), apps.kept.map { it.label })
        assertEquals(listOf("Keyboard" to "Keyboard"), apps.needed.map { it.label to it.needed })
        assertEquals(listOf("ChatGPT" to true, "Claude" to false), apps.ai.map { it.label to it.restricted })
        assertEquals(listOf("WhatsApp"), apps.messengers.map { it.label })
        assertFalse(apps.choices.any { it.label == "Keyboard" })
    }

    @Test
    fun anAppTheAnswerLeavesOutIsNotCalledStopped() {
        val asked = PhoneApps(PhoneCleanup.apps(state), emptySet()).toStop
        val results = PhoneCleanup.results("""{"results":[{"package":"com.openai.chatgpt","result":"stopped"},{"package":"com.whatsapp","result":"restarted","why":"Again."}]}""", asked)
        val report = CleanupReport(5, results)
        assertEquals(listOf("ChatGPT"), report.stopped.map { it.label })
        assertEquals(setOf("WhatsApp", "com.example.new", "Notes"), report.notControlled.map { it.label }.toSet())
        assertEquals(report, CleanupReport.parse(report.toJson()))
    }

    @Test
    fun anAppStoppedByItselfKeepsItsPlace() {
        val before = PhoneApps(PhoneCleanup.apps(state), emptySet()).toStop
        val chatGpt = before.first()
        val names = before.map { it.packageName }
        assertEquals(names, PhoneApps.inPlace(before - chatGpt, listOf(chatGpt)).map { it.packageName }, "gone")
        val back = chatGpt.copy(activity = AppActivity.IDLE)
        val list = PhoneApps.inPlace(before - chatGpt + back, listOf(chatGpt))
        assertEquals(names, list.map { it.packageName }, "came back, less active")
        assertEquals(back, list.first(), "as it is now")
    }

    @Test
    fun saysWhatBecameOfOneApp() {
        fun words(outcome: AppOutcome, why: String?) = AppResult("a", "A", outcome, why).words
        assertEquals("Stopped.", words(AppOutcome.STOPPED, null))
        assertEquals("It was no longer running.", words(AppOutcome.STOPPED, "It was not running."))
        assertEquals("It came back. Android or another app started it again.", words(AppOutcome.RESTARTED, "Android or another app started it again."))
        assertEquals("Not stopped, the phone needs it: Keyboard.", words(AppOutcome.KEPT, "Keyboard"))
        assertEquals("Not stopped. Android did not stop it.", words(AppOutcome.FAILED, "Android did not stop it."))
    }

    @Test
    fun readsWhatAdminSaysAboutAChangeAndAnUpdate() {
        assertEquals("Keyboard.", PhoneCleanup.failure("""{"results":[{"package":"com.example.keys","result":"failed","why":"Keyboard."}]}"""))
        assertNull(PhoneCleanup.failure("""{"results":[{"package":"com.example.notes","result":"restricted"}]}"""))
        assertNull(PhoneCleanup.failure("""{"package":"com.example.notes","restricted":true}"""), "Test Host's answer")
        assertEquals(listOf(true, false, false), listOf("""{"switches":{"update":true}}""", """{"switches":{"update":false}}""", "{}").map(PhoneCleanup::mayUpdate))
    }

    @Test
    fun saysWhenAnAnswerCannotBeRead() {
        assertFailsWith<IllegalArgumentException> { PhoneCleanup.apps("no") }
        assertNull(CleanupReport.parse("{}"))
    }
}
