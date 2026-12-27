package ai.hub.preview

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.hub.phone.app.Computer
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.Phase
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole preview, with the real web view and Keystore, against desktop/sample/computer.ts. Start it with Node, make
 * its ports reachable with `adb reverse`, and give what it prints as the arguments `offer` and `hub`. The app must be new
 * or cleared: it opens where it was left. The test finds things as a screen reader does. Pictures go to the
 * app's own files, folder `pictures`.
 */
@RunWith(AndroidJUnit4::class)
class PreviewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as PreviewApp
    private val arguments = InstrumentationRegistry.getArguments()
    private val name = arguments.getString("name") ?: "phone"
    private val pictures = File(app.filesDir, "pictures").apply { mkdirs() }
    private var ours = false

    @Before
    fun seeTheKeyboardToo() {
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
    }

    @After
    fun clean() {
        if (ours) runBlocking {
            app.preview.app.forget()
            app.preview.hub.forget()
        }
    }

    /** Without the cache, which misses what changes in an entry field. */
    private fun fresh(): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.rootInActiveWindow
    }

    private fun nodes(from: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (from == null) return@sequence
        yield(from)
        for (i in 0 until from.childCount) yieldAll(nodes(from.getChild(i)))
    }

    private fun find(text: String) = nodes(fresh()).firstOrNull { node -> listOf(node.text, node.contentDescription).any { it?.contains(text) == true } }

    private fun <T : Any> until(what: String, look: () -> T?): T {
        val end = System.currentTimeMillis() + 30_000
        while (true) {
            look()?.let { return it }
            if (System.currentTimeMillis() > end) {
                picture("failed")
                throw AssertionError("not there: $what")
            }
            Thread.sleep(100)
        }
    }

    private fun has(text: String) = until(text) { find(text) }
    private fun gone(text: String) = until("no $text") { true.takeIf { find(text) == null } }

    /** Large text can put it below what is on the screen. */
    private fun scrollTo(text: String) = until(text) {
        find(text) ?: null.also { nodes(fresh()).lastOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }
    }

    private fun click(text: String) = until("click on $text") {
        generateSequence(scrollTo(text)) { it.parent }.firstOrNull { it.isClickable }?.takeIf { it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
    }

    private fun keyboard() = instrumentation.uiAutomation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    private fun back() = instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)

    private fun picture(shows: String) {
        Thread.sleep(700)
        val shot = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(pictures, "$name-$shows.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun theWholeAppWorks() {
        val preview = app.preview
        runBlocking {
            withTimeout(30_000) { preview.app.phase.first { it != Phase.Loading } }
            // Never over what somebody has paired.
            assumeTrue(preview.app.computer.value == Computer.NONE && preview.hub.address() == null)
            ours = true
            assertEquals(null, preview.hub.save(arguments.getString("hub")!!, ""))
            assertEquals(Configured.DONE, preview.app.configure(arguments.getString("offer")!!, null))
        }
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        has("Trip to Lviv")
        picture("dashboard")
        click("Filter")
        click("Agent working (")
        picture("menu")
        back()
        has("Filter: Agent working")
        gone("Papers and taxes")
        picture("filter")
        click("Clear the filter")
        click("Waiting on you (")
        gone("App for phone and computer")
        click("Papers and taxes")
        has("Main agent")
        click("Review")
        has("Answer this in the AI Hub app.")
        picture("objective")

        // One Back from a session of an objective leads to the objective, with the key of the system.
        click("Tax letter: check the numbers")
        has("pdftotext")
        picture("request")
        click("Review")
        has("Allow this?")
        scrollTo("Reason for a refusal")
        picture("allow")
        click("Close")
        has("Asks for permission")
        instrumentation.uiAutomation.waitForIdle(1_000, 10_000)
        back()
        has("Main agent")
        back()
        has("Trip to Lviv")

        instrumentation.runOnMainSync { preview.state.go("sessions") }
        has("Search sessions")
        picture("sessions")
        click("Phone app: larger text")
        has("Good. Check the small phone too.")
        picture("session")
        val field = until("the entry field") { nodes(fresh()).firstOrNull { it.isEditable } }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Kept text") }))
        until("the draft is kept") { true.takeIf { preview.state.sessions!!.view.rows.any { it.draft } } }

        has("Kept text")
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        until("the keyboard") { true.takeIf { keyboard() } }
        picture("keyboard")
        click("Send")
        until("the message is sent") { true.takeIf { preview.state.sessions!!.view.rows.none { it.draft } } }
        has("Kept text")
        // The first Back only closes the keyboard.
        back()
        until("no keyboard") { true.takeIf { !keyboard() } }
        back()
        has("Search sessions")

        click("Connections")
        has("A computer is paired.")
        picture("connections")
        scrollTo("Get the newest build")
        click("Licences")
        has("androidx.compose")
        picture("licences")
        click("Close")
        until("only the connections") { true.takeIf { find("androidx.compose") == null } }
        back()
        has("Search sessions")
    }
}