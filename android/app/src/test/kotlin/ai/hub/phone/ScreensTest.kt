package ai.hub.phone

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import ai.hub.phone.core.HubClient
import ai.hub.phone.core.Pairing
import ai.hub.phone.core.PlayApp
import ai.hub.phone.core.Playlist
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress

/** Opens each screen, checks what it shows and saves a picture of it to build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class ScreensTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @After
    fun reset() {
        WakeState.set(false, "")
        Hub.connect = { null }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** No screen test talks to a hub. */
    @Before
    fun offline() {
        Hub.connect = { null }
    }

    private fun item(kind: String, id: String, title: String, text: String, more: String = "") =
        """{"kind":"$kind","id":"$id","request_id":"r","check":"c$id","title":"$title","text":"$text","way":"wait"$more}"""

    private fun waiting(vararg items: String, handsFree: String = "null", running: String = "") {
        Settings(app).run {
            pairing = Pairing("https://ai-hub.example", "k".repeat(32))
            inbox = """{"at":"2026-12-20T17:00:00Z","bridge_alive":true,"automations_stopped":false,"hands_free_until":$handsFree,"key":"approved","waiting":[${items.joinToString(",")}],"running":[$running]}"""
            keyApproved = true
            keyCode = "ABCD2345"
        }
    }

    private val push = item("permission", "t1", "Retries for uploads", "git push origin main", ",\"risk\":\"high\"")
    private val test = item("permission", "t2", "Docs check", "npm test", ",\"risk\":\"medium\"")
    private val question = item("question", "t3", "Name of the tool", "Should the tool be called Hub or Home?")
    private val message = item("message", "m1", "Message from release session", "Ship the release now?")

    @Test
    fun aKeptMessageOffersReplyAndDone() {
        waiting(message)
        val shown = screen(InboxActivity::class.java, "inbox-message").texts()
        assertTrue(shown.containsAll(listOf("MESSAGE", "Message from release session", "Ship the release now?", "Reply", "Done")))
        assertFalse(shown.contains("Allow") || shown.contains("Send answer"))
    }

    @Test
    fun aTapOpensTheHttpsAddressOfAMessageOnly() {
        val text = "Confirm at https://vercel.com/oauth/device?user_code=ABCD-EFGH. Not http://example.com or example.com."
        waiting(item("message", "m1", "Message from AI Hub", text), item("permission", "t1", "Fetch", "curl https://example.com/x", ",\"risk\":\"high\""))
        val views = screen(InboxActivity::class.java, "inbox-link").all().filterIsInstance<TextView>()
        fun links(shown: String) = views.first { it.text.toString() == shown }.urls.map { it.url }
        assertEquals(listOf("https://vercel.com/oauth/device?user_code=ABCD-EFGH"), links(text))
        assertEquals(emptyList<String>(), links("curl https://example.com/x"))
    }

    @Test
    fun inboxShowsWhatWaitsWithItsAnswers() {
        waiting(push, test, question, running = """{"id":"t2","title":"Docs check","state":"running","progress":"Runs the tests"}""")
        val shown = screen(InboxActivity::class.java, "inbox").texts()
        assertTrue(shown.containsAll(listOf("PERMISSION · HIGH RISK", "git push origin main", "npm test", "Send answer", "Start hands-free mode", "running · Runs the tests", "Clean up sessions", "Agent limits")))
        assertEquals(2, shown.count { it == "Allow" })
    }

    @Test
    fun aRefusedAnswerSaysWhyOnItsCard() {
        waiting(question)
        val inbox = screen(InboxActivity::class.java, "inbox-question")
        inbox.all().filterIsInstance<EditText>().single().setText("Hub")
        inbox.all().filterIsInstance<TextView>().first { it.text == "Send answer" }.performClick()
        val refusal = "Not sent: Connect the app to the hub first."
        val deadline = System.currentTimeMillis() + 10_000
        while (refusal !in inbox.texts() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(refusal in inbox.texts())
        assertEquals("Hub", inbox.all().filterIsInstance<EditText>().single().text.toString())
        picture(inbox, "inbox-refused")
    }

    /** A hub on this machine that answers the session routes as the connector does; records what was posted. */
    private fun sessionsHub(
        review: () -> String,
        keep: (String) -> Pair<Int, String> = { 200 to "{}" },
        archive: (String) -> String,
    ): Pair<HttpServer, MutableList<String>> {
        val posted = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/phone/sessions") { ex ->
                val (code, body) = when {
                    ex.requestMethod != "POST" -> 200 to review()
                    ex.requestURI.path.endsWith("/keep") -> keep(ex.requestBody.readBytes().decodeToString().also { posted += it })
                    else -> 200 to archive(ex.requestBody.readBytes().decodeToString().also { posted += it })
                }
                val bytes = body.toByteArray()
                ex.sendResponseHeaders(code, bytes.size.toLong())
                ex.responseBody.write(bytes)
                ex.close()
            }
            start()
        }
        val pairing = Pairing("http://127.0.0.1:${server.address.port}", "k".repeat(32))
        Settings(app).pairing = pairing
        Hub.connect = { HubClient(pairing) }
        return server to posted
    }

    private fun Activity.until(text: String) {
        val deadline = System.currentTimeMillis() + 10_000
        while (texts().none { text in it } && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue("\"$text\" not shown in ${texts()}", texts().any { text in it })
    }

    private fun Activity.untilGone(text: String) {
        val deadline = System.currentTimeMillis() + 10_000
        while (texts().any { text in it } && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue("\"$text\" still shown in ${texts()}", texts().none { text in it })
    }

    private val review = """{"ok":true,"idle_days":3,"counts":{"active":3,"stale":2,"dead":4,"recent":1},
        "active":[{"id":"a1","title":"Doc Recognizer coordinator","why":"working now"},{"id":"a2","title":"Release check","why":"asks you: Merge it?"},{"id":"a3","title":"AI Hub persistent","why":"persistent session switched on"}],
        "stale":[{"id":"s1","title":"Bind importer","description":"Bind importer; objective bind; idle 9.2 d (last 2026-12-16); idle; task done: Importer merged.; nothing open","idle_days":9.2},
                 {"id":"s2","title":"Docs audit","description":"Docs audit; no objective; idle 4 d (last 2026-12-21); closed; task failed: timeout; open: 2 sub-agents not archived","idle_days":4}],
        "dead":[]}"""

    @Test
    fun cleanupShowsTheReviewWithACheckboxPerStaleSession() {
        val (server, posted) = sessionsHub({ review }) { """{"ok":true,"archived":[{"id":"x","title":"x"}],"refused":[]}""" }
        try {
            val screen = screen(CleanupActivity::class.java, "cleanup-loading")
            screen.until("3 active · 2 stale · 4 dead")
            val shown = screen.texts()
            assertTrue(shown.containsAll(listOf("Archive dead (4)", "Archive selected", "Bind importer", "Docs audit", "STALE · IDLE OVER 3 DAYS", "ACTIVE · KEPT", "asks you: Merge it?")))
            assertEquals(2, screen.all().filterIsInstance<android.widget.CheckBox>().size)
            screen.all().filterIsInstance<android.widget.CheckBox>().first().performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Archive selected (1)" in screen.texts())
            checkLabels(screen)
            picture(screen, "cleanup")
            screen.all().filterIsInstance<TextView>().first { it.text == "Archive dead (4)" }.performClick()
            screen.until("Archived 1 session.")
            assertEquals("""{"dead":true}""", posted.single())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aRefusedArchiveSaysWhyOnTheSessionsCard() {
        val (server, posted) = sessionsHub({ review }) { """{"ok":true,"archived":[],"refused":[{"id":"s1","title":"Bind importer","reason":"active: a kept message waits for your reply"}]}""" }
        try {
            val screen = screen(CleanupActivity::class.java, "cleanup-start")
            screen.until("Bind importer")
            screen.all().filterIsInstance<android.widget.CheckBox>().first { it.text == "Bind importer" }.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            screen.all().filterIsInstance<TextView>().first { it.text == "Archive selected (1)" }.performClick()
            screen.until("Not archived: active: a kept message waits for your reply")
            assertEquals("""{"ids":["s1"]}""", posted.single())
            assertTrue(screen.texts().any { it.startsWith("Archived 0 sessions. 1 not archived.") })
            picture(screen, "cleanup-refused")
        } finally {
            server.stop(0)
        }
    }

    private fun limits(at: Long, stale: Boolean = false, archivedToo: Boolean = true): String {
        fun time(minutesAgo: Long) = java.time.Instant.ofEpochMilli(at - minutesAgo * 60_000).toString()
        val idle = """,{"id":"i1","title":"Level editor review","project":"p1","workspace":"editor","provider":"claude","model":"claude-opus-5-6","units":4,"started_at":"${time(190)}","state":"idle"}"""
        val held = if (archivedToo) 120 else 116
        return """{"at":"${time(0)}","stale":$stale,"limits":{"units":{"held":$held,"limit":120},"running":{"count":2,"limit":8},"starts":{"last_hour":5,"limit":30},"unread":1,
            "projects":[{"id":"p1","name":"Puzzle game","units":${held - 6},"running":1},{"id":"p2","name":"Website","units":6,"running":1}],
            "agents":[{"id":"r1","title":"Puzzle game coordinator","project":"p1","workspace":"main","provider":"claude","model":"claude-opus-5-6","units":6,"started_at":"${time(200)}","state":"running"}
                      ${if (archivedToo) idle else ""},
                      {"id":"r2","title":"Contact form","project":"p2","workspace":"main","provider":"codex","model":"gpt-6.2-sol","units":6,"started_at":"${time(12)}","state":"running"}],
            "agents_left_out":0,
            "waiting":[{"project":"p3","name":"Photo album","since":"${time(25)}","last_at":"${time(3)}","times":3,"rule":"dailyUnits"}],
            "refused":[{"at":"${time(3)}","project":"p3","name":"Photo album","provider":"claude","model":"claude-sonnet-5-6","rule":"dailyUnits"}]}}"""
    }

    /** Runs [test] with a hub that answers the limits with [answer] and an archive with [archive]; gives what was posted. */
    private fun withLimitsHub(answer: () -> String, archive: (String) -> String = { "{}" }, choose: (String) -> Pair<Int, String> = { 200 to "{}" }, test: (List<String>) -> Unit) {
        val (server, posted) = sessionsHub({ review }, archive = archive)
        server.createContext("/phone/limits") { ex ->
            val (code, body) = if (ex.requestURI.path.endsWith("/choice")) choose(ex.requestBody.readBytes().decodeToString()) else 200 to answer()
            body.toByteArray().let { ex.sendResponseHeaders(code, it.size.toLong()); ex.responseBody.write(it) }
            ex.close()
        }
        val signer = Hub.signer
        Hub.signer = object : AnswerSigner {
            override fun publicKey() = "public"
            override fun sign(payload: String) = "signed-by-phone"
        }
        Settings(app).keyApproved = true
        try {
            test(posted)
        } finally {
            Hub.signer = signer
            server.stop(0)
        }
    }

    @Test
    fun limitsShowWhoHoldsThemAndArchiveOnlyAfterTheNamedQuestion() {
        val at = System.currentTimeMillis()
        // The numbers are still those of before the archive: the agent and its units must go from the screen anyway.
        withLimitsHub({ limits(at) }, { """{"ok":true,"archived":[{"id":"i1","title":"Level editor review"}],"refused":[]}""" }) { posted ->
            val screen = screen(LimitsActivity::class.java, "limits-loading")
            screen.until("120 of 120 units held")
            screen.until("refused 3 times: not enough units left")
            assertTrue(screen.texts().containsAll(listOf("2 of 8 agents running", "5 of 30 starts in the last hour", "WAITING", "Photo album", "Puzzle game · 114 units", "Website · 6 units")))
            assertEquals("only the idle agent can be archived", 1, screen.texts().count { it == "Archive" })
            checkLabels(screen)
            picture(screen, "limits")
            screen.tap("Archive")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("Archive \"Level editor review\"?", shadowOf(dialog).title.toString())
            assertTrue(shadowOf(dialog).message.toString().startsWith("This frees 4 units."))
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured)
            answerDialog(AlertDialog.BUTTON_NEGATIVE)
            assertTrue(posted.isEmpty())
            screen.tap("Archive")
            answerDialog(AlertDialog.BUTTON_POSITIVE)
            screen.until("Archived Level editor review. 4 units freed.")
            assertEquals("""{"ids":["i1"]}""", posted.single())
            screen.until("116 of 120 units held")
            assertFalse("Level editor review" in screen.texts())
            picture(screen, "limits-archived")
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun oldLimitsSaySoAndARefusedArchiveShowsWhy() {
        withLimitsHub({ limits(System.currentTimeMillis() - 3_600_000, stale = true) }, { """{"ok":true,"archived":[],"refused":[{"id":"i1","title":"Level editor review","reason":"active: waits for your reply"}]}""" }) {
            val screen = screen(LimitsActivity::class.java, "limits-small-start")
            screen.until("The home computer has sent nothing since, so they may be wrong.")
            checkLabels(screen)
            screen.tap("Archive")
            answerDialog(AlertDialog.BUTTON_POSITIVE)
            screen.until("Not archived: active: waits for your reply")
            assertTrue("120 of 120 units held" in screen.texts())
            checkLabels(screen)
            picture(screen, "limits-small-refused")
        }
    }

    /** The limits of a home computer that takes choices, with a raise or without. */
    private fun choosable(at: Long, choices: String, units: Int = 120, running: Int = 8, stale: Boolean = false) =
        limits(at, stale).replace("\"limit\":120", "\"limit\":$units").replace("\"limit\":8", "\"limit\":$running").dropLast(2) + ""","day":"2026-12-28","base":{"units":120,"running":8},"raise_max":{"units":200,"running":10},
            "order":[{"id":"p3","name":"Photo album","listed":false},{"id":"p1","name":"Puzzle game","listed":false},{"id":"p2","name":"Website","listed":false}]},"choices":$choices}"""

    private val noChoices = """{"order":null,"raise":null}"""
    private fun raised(units: Int, running: Int, day: String = "2026-12-28") = """{"order":null,"raise":{"at":"x","day":"$day","units":$units,"running":$running}}"""

    private fun Activity.scrollTo(text: String) {
        val place = IntArray(2)
        all().filterIsInstance<TextView>().first { it.text.toString() == text }.getLocationInWindow(place)
        all().filterIsInstance<android.widget.ScrollView>().single().scrollBy(0, place[1])
    }

    private fun dialogViews() = views(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView)
    private fun press(description: String, times: Int = 1) = repeat(times) { dialogViews().single { it.contentDescription == description }.performClick() }

    @Test
    fun anOrderAndARaiseAreSignedOnlyWhenSaved() {
        val at = System.currentTimeMillis()
        var choices = noChoices
        val sent = mutableListOf<String>()
        withLimitsHub({ choosable(at, choices) }, choose = { sent += it; 200 to """{"ok":true,"text":"Saved."}""" }) {
            Settings(app).keyApproved = false
            val locked = screen(LimitsActivity::class.java, "limits-locked-start")
            locked.until("this phone's key must be approved")
            assertFalse(locked.texts().any { it == "Raise for today" || it == "Add" })

            Settings(app).keyApproved = true
            val screen = screen(LimitsActivity::class.java, "limits-choose-start")
            screen.until("WHO GOES FIRST")
            screen.tap("Add")
            screen.tap("Add")
            screen.tap("Up")
            assertTrue(screen.texts().containsAll(listOf("1. Puzzle game", "2. Photo album", "Save order", "Undo changes")))
            assertTrue(sent.isEmpty())
            shadowOf(Looper.getMainLooper()).idle()
            checkLabels(screen)
            screen.scrollTo("WHO GOES FIRST")
            picture(screen, "limits-order")
            choices = """{"order":{"at":"x","projects":["p1","p3"]},"raise":null}"""
            screen.tap("Save order")
            screen.until("The home computer has not taken this order over yet.")
            assertTrue(sent.single(), """\"kind\":\"limits_order\",\"projects\":[\"p1\",\"p3\"]}","signature":"signed-by-phone"}""" in sent.single())
            assertFalse("Save order" in screen.texts())

            screen.tap("Raise for today")
            val save = ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE)
            assertFalse("nothing changed yet", save.isEnabled)
            press("More units", 12)
            press("More agents at once")
            val shown = dialogViews().filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("$shown", shown.containsAll(listOf("120 → 200 units", "8 → 9 agents at once")))
            assertTrue(save.isEnabled && save.filterTouchesWhenObscured)
            choices = raised(200, 9)
            answerDialog(AlertDialog.BUTTON_POSITIVE)
            screen.until("You raised today's limits to 200 units and 9 agents at once.")
            assertTrue(sent.last(), """\"kind\":\"limits_raise\",\"day\":\"2026-12-28\",\"units\":200,\"running\":9}""" in sent.last())
            checkLabels(screen)
            picture(screen, "limits-raise-sent")
        }
    }

    @Test
    fun aRaiseEndsOnATapOrWithTheDay() {
        val at = System.currentTimeMillis()
        var answer = choosable(at, raised(200, 10), units = 200, running = 10)
        val sent = mutableListOf<String>()
        withLimitsHub({ answer }, choose = { sent += it; 200 to """{"ok":true,"text":"The normal limits count again."}""" }) {
            val screen = screen(LimitsActivity::class.java, "limits-raised-start")
            screen.until("Raised until the end of today. The normal limits are 120 units and 8 agents at once.")
            checkLabels(screen)
            picture(screen, "limits-raised")
            answer = choosable(at, noChoices, units = 200, running = 10)
            screen.tap("Back to the normal limits")
            screen.until("The raise is ended. The home computer has not taken that over yet.")
            assertTrue(sent.single(), """\"kind\":\"limits_raise_end\"}""" in sent.single())
            assertFalse("Back to the normal limits" in screen.texts())
            checkLabels(screen)
            picture(screen, "limits-raise-ended")

            // The next day the raise of the day before no longer counts, without a tap.
            answer = choosable(at, raised(200, 10, day = "2026-12-27"))
            screen.tap("Refresh")
            screen.until("120 of 120 units held")
            screen.until("Raise for today")
            assertFalse(screen.texts().any { "raise is ended" in it || "Raised until" in it || "You raised" in it })
        }
    }

    @Test
    fun aRefusedChoiceSaysWhyAndKeepsTheOrderBeingMade() {
        withLimitsHub({ choosable(System.currentTimeMillis(), noChoices) }, choose = { 403 to """{"ok":false,"text":"This phone's key is not approved."}""" }) {
            val screen = screen(LimitsActivity::class.java, "limits-choice-refused-start")
            screen.until("WHO GOES FIRST")
            screen.tap("Add")
            screen.tap("Save order")
            screen.until("Not changed: This phone's key is not approved.")
            assertTrue(screen.texts().containsAll(listOf("1. Photo album", "Save order")))
            checkLabels(screen)
            picture(screen, "limits-choice-refused")
        }
    }

    @Test
    fun limitsNotSentYetAndOldOnesOfferNoRaise() {
        var answer = """{"at":null,"stale":true,"limits":null,"choices":$noChoices}"""
        withLimitsHub({ answer }) {
            val screen = screen(LimitsActivity::class.java, "limits-none-start")
            screen.until("The home computer has not sent the agent limits yet.")
            picture(screen, "limits-none")
            answer = choosable(System.currentTimeMillis() - 3_600_000, noChoices, stale = true)
            screen.tap("Refresh")
            screen.until("so they may be wrong")
            assertFalse("Raise for today" in screen.texts())
            assertTrue("an order may be made at any time", "Add" in screen.texts())
            checkLabels(screen)
            picture(screen, "limits-stale")
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun limitsFitASmallScreenWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        withLimitsHub({ choosable(System.currentTimeMillis(), """{"order":{"at":"x","projects":["p1","p3"]},"raise":null}""") }) {
            val screen = Robolectric.buildActivity(LimitsActivity::class.java).setup().get()
            screen.until("1. Puzzle game")
            screen.until("Level editor review")
            checkLabels(screen)
            picture(screen, "limits-small-large-text")
            for ((name, text) in listOf("order" to "WHO GOES FIRST", "agents" to "Level editor review")) {
                screen.scrollTo(text)
                picture(screen, "limits-small-large-text-$name")
            }
            screen.tap("Raise for today")
            press("More units")
            shadowOf(Looper.getMainLooper()).idle()
            checkLabels(dialogViews())
            picture(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView, "limits-small-large-text-raise")
        }
    }

    private val keptReview = """{"ok":true,"idle_days":3,"counts":{"active":1,"stale":1,"dead":0,"recent":0,"kept":2},
        "active":[{"id":"a1","title":"Doc Recognizer coordinator","why":"working now; manual cleanup only"}],
        "stale":[{"id":"s2","title":"Docs audit","description":"Docs audit; no objective; idle 4 d (last 2026-12-21); closed; task failed: timeout; nothing open","idle_days":4}],
        "dead":[],
        "kept":[{"id":"s1","title":"Bind importer","idle_days":9.2,"description":"Bind importer; objective bind; idle 9.2 d; idle; task done: Importer merged.; manual cleanup only"},
                {"id":"k2","title":"Release notes","idle_days":12,"description":"Release notes; no objective; idle 12 d; closed; manual cleanup only"}]}"""

    @Test
    fun aKeepSwitchMarksTheSessionAndMovesItToKept() {
        var current = review
        val (server, posted) = sessionsHub({ current }, keep = { _ ->
            current = keptReview
            200 to """{"ok":true,"id":"s1","title":"Bind importer","keep":true,"task_id":"t9"}"""
        }) { """{"ok":true,"archived":[],"refused":[]}""" }
        try {
            val screen = screen(CleanupActivity::class.java, "cleanup-keep-start")
            screen.until("Bind importer")
            assertEquals(2 + 3, screen.all().filterIsInstance<android.widget.Switch>().size)
            screen.all().filterIsInstance<android.widget.CheckBox>().first { it.text == "Bind importer" }.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Archive selected (1)" in screen.texts())
            screen.all().filterIsInstance<android.widget.Switch>().first { it.contentDescription == "Keep Bind importer for manual cleanup only" }.performClick()
            screen.until("Kept Bind importer: manual cleanup only.")
            assertEquals("""{"id":"s1","keep":true}""", posted.single())
            val shown = screen.texts()
            assertTrue(shown.containsAll(listOf("KEPT · MANUAL CLEANUP ONLY", "Release notes", "Archive selected", "1 active · 1 stale · 0 dead", "2 marked keep", "working now")))
            assertEquals(1, summaryLines(screen))
            assertTrue(shown.any { it.startsWith("Bind importer; objective bind;") })
            // A kept session has no archive checkbox; its switch is on, and the selection forgot it.
            assertEquals(listOf("Docs audit"), screen.all().filterIsInstance<android.widget.CheckBox>().map { it.text.toString() })
            val switches = screen.all().filterIsInstance<android.widget.Switch>().associate { it.contentDescription.toString() to it.isChecked }
            assertEquals(true, switches["Keep Bind importer for manual cleanup only"])
            assertEquals(true, switches["Keep Doc Recognizer coordinator for manual cleanup only"])
            assertEquals(false, switches["Keep Docs audit for manual cleanup only"])
            checkLabels(screen)
            picture(screen, "cleanup-kept")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aRefusedKeepSaysWhyOnTheSessionsCard() {
        val (server, posted) = sessionsHub({ keptReview }, keep = { 409 to """{"ok":false,"id":"k2","title":"Release notes","keep":false,"error":"the home machine could not set the label"}""" }) { "{}" }
        try {
            val screen = screen(CleanupActivity::class.java, "cleanup-keep-refused-start")
            screen.until("Release notes")
            screen.all().filterIsInstance<android.widget.Switch>().first { it.contentDescription == "Keep Release notes for manual cleanup only" }.performClick()
            screen.until("Not sent: the home machine could not set the label")
            assertEquals("""{"id":"k2","keep":false}""", posted.single())
            assertEquals(true, screen.all().filterIsInstance<android.widget.Switch>().first { it.contentDescription == "Keep Release notes for manual cleanup only" }.isChecked)
            checkLabels(screen)
            picture(screen, "cleanup-keep-refused")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun cleanupWithoutTheHubSaysWhy() {
        Settings(app).pairing = Pairing("https://ai-hub.example", "k".repeat(32))
        val screen = screen(CleanupActivity::class.java, "cleanup-offline")
        screen.until("Hub not reached: Connect the app to the hub first.")
        assertTrue("Try again" in screen.texts())
    }

    @Test
    fun aHighRiskAllowAsksOnceMore() {
        waiting(push)
        val inbox = screen(InboxActivity::class.java, "inbox-high")
        inbox.all().filterIsInstance<TextView>().first { it.text == "Allow" }.performClick()
        assertEquals("git push origin main", ShadowAlertDialog.getLatestAlertDialog().findViewById<TextView>(android.R.id.message).text)
    }

    private val commandText = "AI Hub on HOME asks to run this once.\n\nCommand (PowerShell):\n| Remove-Item C:\\data-old -Recurse\nFolder: C:\\data\nRuns as administrator: no\nAsked by: cleanup session"

    /** An inbox with one command, as the hub sends it. */
    private fun commandInbox(check: String? = null, confirmKey: String = "approved"): String {
        val hash = check ?: java.security.MessageDigest.getInstance("SHA-256").digest(commandText.toByteArray()).joinToString("") { "%02x".format(it) }
        val shown = kotlinx.serialization.json.JsonPrimitive(commandText)
        return """{"at":"2026-12-20T17:00:00Z","bridge_alive":true,"key":"approved","confirm_key":"$confirmKey","running":[],
            "waiting":[{"kind":"permission","id":"t9","request_id":"r9","check":"$hash","title":"Drive cleanup","text":$shown,"way":"wait","risk":"high","confirm":true}],
            "commands":[{"id":"c1","title":"Throwaway file","command":"Remove-Item C:\\temp\\x.txt","state":"done","asked_by":"cleanup session","requested_at":"${ago(3)}","outcome":"exit code 0","output":"removed"},
                        {"id":"c2","title":"Old logs","command":"Remove-Item C:\\logs","state":"refused","asked_by":"cleanup session","requested_at":"${ago(5)}","outcome":"no answer in time"}]}"""
    }

    /** A time that many minutes before now, as the hub writes it: the screen shows only commands that ended lately. */
    private fun ago(minutes: Long) = java.time.Instant.now().minusSeconds(minutes * 60).toString()

    private fun endedCommands(vararg ages: Long): String {
        val runs = ages.mapIndexed { i, minutes -> """{"id":"e$i","title":"Sample job ${i + 1}","command":"echo ${i + 1}","state":"done","asked_by":"sample","requested_at":"${ago(minutes)}","outcome":"exit code 0","output":"fine ${i + 1}"}""" }
        return """{"at":"2026-12-20T17:00:00Z","bridge_alive":true,"key":"approved","running":[],"waiting":[],"commands":[${runs.joinToString(",")}]}"""
    }

    @Test
    fun commandsThatEndedHoursAgoFoldUnderPastCommands() {
        showCommand(endedCommands(300, 330))
        val inbox = screen(InboxActivity::class.java, "inbox-past-commands")
        val shown = inbox.texts()
        assertTrue("Nothing waits for you." in shown)
        assertTrue(shown.none { "Sample job" in it } && "COMMANDS ON THE HOME COMPUTER" !in shown)
        assertTrue("Past commands (2)" in shown)
        inbox.tap("Past commands (2)")
        inbox.until("Sample job 2")
        assertTrue(inbox.texts().containsAll(listOf("Sample job 1", "Sample job 2", "Hide past commands (2)")))
    }

    @Test
    fun aCommandAllowedJustNowStillShowsItsResult() {
        showCommand(endedCommands(1, 400))
        val inbox = screen(InboxActivity::class.java, "inbox-just-ran")
        val shown = inbox.texts()
        assertTrue(shown.containsAll(listOf("COMMANDS ON THE HOME COMPUTER", "Sample job 1", "fine 1", "Past commands (1)")))
        assertTrue("Sample job 2" !in shown)
    }

    private fun showCommand(inbox: String, approved: Boolean = true) {
        waiting()
        Settings(app).run {
            this.inbox = inbox
            commandNumber = "A9PBS6V6HW2KT4K6MGE8"
            commandsApproved = approved
        }
    }

    private fun Activity.tap(label: String) = all().filterIsInstance<TextView>().first { it.text == label }.performClick()

    @Test
    fun aCommandIsSentWithTheSignatureOfTheKeyForCommands() {
        val inbox = commandInbox()
        val sent = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/phone/inbox") { ex -> inbox.toByteArray().let { ex.sendResponseHeaders(200, it.size.toLong()); ex.responseBody.write(it) }; ex.close() }
            createContext("/phone/answer") { ex ->
                sent += ex.requestBody.readBytes().decodeToString()
                """{"text":"Allowed once."}""".toByteArray().let { ex.sendResponseHeaders(200, it.size.toLong()); ex.responseBody.write(it) }
                ex.close()
            }
            start()
        }
        val (ordinary, commands) = Hub.signer to Hub.commandSigner
        try {
            var prompt: Result<String> = Result.failure(IllegalStateException("Fingerprint cancelled"))
            Hub.signer = object : AnswerSigner {
                override fun publicKey() = "public"
                override fun sign(payload: String) = "ordinary"
            }
            Hub.commandSigner = object : CommandSigner {
                override fun publicKey() = "commands"
                override fun sign(activity: Activity, title: String, payload: String, then: (Result<String>) -> Unit) = then(prompt)
            }
            showCommand(inbox)
            val pairing = Pairing("http://127.0.0.1:${server.address.port}", "k".repeat(32))
            Settings(app).pairing = pairing
            Hub.connect = { HubClient(pairing) }
            val screen = screen(InboxActivity::class.java, "inbox-command")
            val shown = screen.texts()
            assertTrue(shown.containsAll(listOf("COMMAND · NEEDS YOUR FINGERPRINT OR PIN", commandText, "Allow", "Deny", "Throwaway file", "removed", "A9PB S6V6 HW2K T4K6 MGE8")))
            assertTrue(shown.any { it.startsWith("REFUSED · no answer in time") })
            assertTrue(screen.all().first { it is TextView && it.text == "Allow" }.filterTouchesWhenObscured)
            checkLabels(screen)
            screen.tap("Allow")
            screen.until("Not sent: Fingerprint cancelled")
            assertTrue(sent.isEmpty())
            prompt = Result.success("with-fingerprint")
            screen.tap("Allow")
            screen.until("Allowed once.")
            assertTrue(""""signature":"with-fingerprint"""" in sent.single() && """decision\":\"allow""" in sent.single())
            screen.tap("Deny")
            val deadline = System.currentTimeMillis() + 10_000
            while (sent.size < 2 && System.currentTimeMillis() < deadline) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
            assertTrue(""""signature":"ordinary"""" in sent[1] && """decision\":\"deny""" in sent[1])
        } finally {
            Hub.signer = ordinary
            Hub.commandSigner = commands
            server.stop(0)
        }
    }

    @Test
    fun aSignInCodeGoesSealedAndOnlyToTheSignInAllowedHere() {
        fun hex(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val public = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair().public.encoded
        val link = "https://accounts.google.com/o/oauth2/auth?response_type=code&client_id=32555940559.apps.googleusercontent.com" +
            "&redirect_uri=https%3A%2F%2Fsdk.cloud.google.com%2Fauthcode.html&code_challenge_method=S256"
        val text = "Activity: gcloud.login\nCode key: ${hex(public)}\nAsked by: cleanup session"
        fun inbox(item: String) = """{"at":"2026-12-20T17:00:00Z","bridge_alive":true,"key":"approved","confirm_key":"approved","running":[],"waiting":[$item]}"""
        val card = inbox("""{"kind":"permission","id":"t9","request_id":"r9","check":"${hex(text.toByteArray())}","title":"Sign in","text":${kotlinx.serialization.json.JsonPrimitive(text)},"way":"wait","risk":"high","confirm":true}""")
        val asks = inbox("""{"kind":"code","id":"s1","check":"c1","title":"Google Cloud sign-in","text":"Open the link.","way":"wait","url":"$link","public_key":"${java.util.Base64.getEncoder().encodeToString(public)}"}""")
        var current = asks
        val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/phone/inbox") { ex -> current.toByteArray().let { ex.sendResponseHeaders(200, it.size.toLong()); ex.responseBody.write(it) }; ex.close() }
            createContext("/phone/answer") { ex ->
                sent += ex.requestBody.readBytes().decodeToString()
                val said = if (sent.size == 1) "Allowed once." else "Your code is on its way."
                """{"text":"$said"}""".toByteArray().let { ex.sendResponseHeaders(200, it.size.toLong()); ex.responseBody.write(it) }
                ex.close()
            }
            start()
        }
        val (ordinary, commands) = Hub.signer to Hub.commandSigner
        try {
            Hub.signer = object : AnswerSigner {
                override fun publicKey() = "public"
                override fun sign(payload: String) = "ordinary"
            }
            Hub.commandSigner = object : CommandSigner {
                override fun publicKey() = "commands"
                override fun sign(activity: Activity, title: String, payload: String, then: (Result<String>) -> Unit) = then(Result.success("with-fingerprint"))
            }
            showCommand(asks)
            val pairing = Pairing("http://127.0.0.1:${server.address.port}", "k".repeat(32))
            Settings(app).pairing = pairing
            Hub.connect = { HubClient(pairing) }
            val foreign = screen(InboxActivity::class.java, "inbox-code-foreign")
            assertTrue(foreign.texts().any { it.startsWith("This does not belong to a sign-in you allowed") })
            assertTrue(foreign.all().none { it is EditText } && "Open the link" !in foreign.texts())

            current = card
            Settings(app).inbox = card
            val screen = screen(InboxActivity::class.java, "inbox-code-card")
            screen.tap("Allow")
            screen.until("Allowed once.")
            current = asks
            Hub.refresh(app)
            screen.until("It belongs to the sign-in you allowed on this phone.")
            checkLabels(screen)
            picture(screen, "inbox-code")
            screen.tap("Open the link")
            assertEquals(link, shadowOf(app).nextStartedActivity.dataString)
            screen.tap("Send the code")
            screen.until("Paste the whole code")
            screen.all().filterIsInstance<EditText>().single().setText(" 4/0AeanS0-test_code ")
            assertFalse("test_code" in android.os.Bundle().also { app.run { InboxActivity::class.java.getDeclaredMethod("onSaveInstanceState", android.os.Bundle::class.java).apply { isAccessible = true }.invoke(screen, it) } }.toString())
            screen.tap("Send the code")
            screen.until("Your code is on its way.")
            assertTrue(""""signature":"ordinary"""" in sent[1] && """kind\":\"code""" in sent[1])
            assertFalse("test_code" in sent[1])
            val notice = Asks.build(app, ai.hub.phone.core.Inbox.parse(asks).waiting.single(), false)
            assertEquals(null, notice.actions)
        } finally {
            Hub.signer = ordinary
            Hub.commandSigner = commands
            Settings(app).codeKeys = emptyMap()
            server.stop(0)
        }
    }

    @Test
    fun aCommandWithoutItsKeyOrWithAChangedTextCannotBeAllowed() {
        showCommand(commandInbox(confirmKey = "pending"), approved = false)
        val noKey = screen(InboxActivity::class.java, "inbox-command-key")
        assertFalse("Allow" in noKey.texts())
        assertTrue(noKey.texts().containsAll(listOf("Deny", "A9PB S6V6", "Copy the code")))
        showCommand(commandInbox(check = "0".repeat(64)))
        val changed = screen(InboxActivity::class.java, "inbox-command-changed")
        assertFalse("Allow" in changed.texts())
        assertTrue(changed.texts().any { it.startsWith("This text is not the one") } && "Deny" in changed.texts())
        val notice = Asks.build(app, Hub.cached(app)!!.waiting.single(), false)
        assertEquals(null, notice.actions)
        assertTrue(notice.extras.getCharSequence(Notification.EXTRA_TEXT)!!.startsWith("Open this to read all of it"))
    }

    @Test
    fun aHubWithoutTheKeyForCommandsIsNotOfferedOne() {
        waiting(push)
        assertFalse("KEY FOR COMMANDS" in screen(InboxActivity::class.java, "inbox-old-hub").texts())
    }

    @Test
    fun withoutAnApprovedKeyTheInboxShowsTheCodeAndNoAnswers() {
        waiting(push, question)
        Settings(app).keyApproved = false
        val inbox = screen(InboxActivity::class.java, "inbox-key")
        val shown = inbox.texts()
        assertTrue("ABCD 2345" in shown)
        assertFalse("Allow" in shown || "Send answer" in shown || "Start hands-free mode" in shown)
        inbox.all().filterIsInstance<TextView>().first { it.text == "Copy" }.performClick()
        assertEquals("AI Hub, approve phone code ABCD2345", app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text)
    }

    @Test
    fun handsFreeModeOffersToEnd() {
        waiting(handsFree = "\"2999-01-01T00:00:00Z\"")
        assertTrue("I'm parked" in screen(InboxActivity::class.java, "inbox-driving").texts())
    }

    @Test
    fun notificationsOfferOnlyWhatTheyMay() {
        waiting(push, test)
        val (high, medium) = Hub.cached(app)!!.waiting.map { Asks.build(app, it, false) }
        assertEquals(null, high.actions)
        assertEquals(listOf("Allow", "Deny"), medium.actions.map { it.title })
        assertTrue(medium.actions[0].isAuthenticationRequired)
        assertFalse(medium.publicVersion.extras.toString().contains("npm"))
        Settings(app).keyApproved = false
        assertEquals(null, Asks.build(app, Hub.cached(app)!!.waiting[1], false).actions)
    }

    @Test
    fun ringingTurnsTheAlarmUpAndBack() {
        val manager = app.getSystemService(NotificationManager::class.java)
        val audio = app.getSystemService(AudioManager::class.java)
        manager.createNotificationChannel(FindPhone.channel())
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 2, 0)
        repeat(2) { FindPhone.ring(app) }
        assertEquals(audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), audio.getStreamVolume(AudioManager.STREAM_ALARM))
        assertEquals(RingService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        assertEquals("Found it", FindPhone.notification(app).actions.single().title)
        assertEquals(null, manager.getNotificationChannel(HubApp.FIND).sound)
        FindPhone.stop(app)
        assertEquals(2, audio.getStreamVolume(AudioManager.STREAM_ALARM))
    }

    @Test
    fun widgetShowsTheCountAndTheFirst() {
        waiting(push, question)
        val parent = FrameLayout(app)
        val view = HubWidget.views(app).apply(app, parent)
        view.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(330, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 900, 330)
        val bitmap = Bitmap.createBitmap(900, 330, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File("build/screenshots/widget.png").apply { parentFile!!.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val shown = views(view).filterIsInstance<TextView>().map { it.text.toString() }
        assertEquals("2 waiting · 0 running", shown[0])
        assertEquals("Retries for uploads: git push origin main", shown[1])
    }

    private fun grant(vararg permissions: String) = shadowOf(app).grantPermissions(*permissions)

    private fun <T : Activity> screen(type: Class<T>, name: String): T {
        val activity = Robolectric.buildActivity(type).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        picture(activity, name)
        checkLabels(activity)
        return activity
    }

    private fun picture(activity: Activity, name: String) = picture(activity.window.decorView, name)

    private fun picture(view: View, name: String) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val file = File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup) (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()

    private fun Activity.all() = views(window.decorView)

    /** Every label is fully visible: none is cut off or broken inside a word. A hash is longer than a line, so it has to break. */
    private fun checkLabels(activity: Activity) = checkLabels(activity.all())

    private fun checkLabels(views: List<View>) = views.filterIsInstance<TextView>().filter { it.isShown && it.layout != null && it.text.isNotEmpty() }.forEach { view ->
        val layout = view.layout
        val hashes = Regex("\\b[0-9a-f]{64}\\b").findAll(view.text).map { it.range }.toList()
        assertTrue("\"${view.text}\" does not fit its height", layout.height <= view.height - view.paddingTop - view.paddingBottom)
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            if (hashes.any { end - 1 in it && end in it }) continue
            assertTrue("\"${view.text}\" breaks inside a word", !(view.text[end - 1].isLetter() && view.text[end].isLetter()))
        }
    }

    private fun Activity.texts() = all().filterIsInstance<TextView>().map { it.text.toString() }

    @Test
    fun homeShowsOneMainButtonAndHidesTheRest() {
        val home = screen(MainActivity::class.java, "home-off")
        val main = home.all().filterIsInstance<ListenButton>().single()
        assertEquals("Start listening", main.contentDescription)
        val others = home.all().filter { it.isClickable && it !is ListenButton }
        assertEquals(7, others.size)
        assertTrue(others.all { it.width * it.height < main.width * main.height })
        val row = others.filter { (it as? TextView)?.text in listOf("My playlists", "Phone status") }
        assertEquals(2, row.size)
        assertTrue(row.sumOf { it.width } > home.window.decorView.width * 0.8)
        assertTrue(home.texts().containsAll(listOf("Permissions", "Configuration", "Logs", "System")))
        assertFalse(home.texts().any { it == "Microphone" || it == "Hub URL" || it == "Share" })
    }

    @Test
    fun homeFollowsTheListeningService() {
        Settings(app).pairing = Pairing("https://ai-hub.example", "k".repeat(32))
        Settings(app).hubVersion = "0.2.0"
        WakeState.set(true, "Listening for \"Hey Hub, stop\"")
        val home = screen(MainActivity::class.java, "home-listening")
        val main = home.all().filterIsInstance<ListenButton>().single()
        assertEquals("Stop listening", main.contentDescription)
        assertTrue("App ${BuildConfig.VERSION_NAME} · Hub 0.2.0" in home.texts())
        WakeState.set(false, "Stopped: nothing played for 10 min")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Start listening", main.contentDescription)
        assertTrue(home.texts().contains("Stopped: nothing played for 10 min"))
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun homeOnASmallPhone() {
        screen(MainActivity::class.java, "home-small")
    }

    private fun phoneApp(name: String, label: String, activity: String, more: String = "") = """{"package":"$name","label":"$label","activity":"$activity"$more}"""

    /** Stands in for AI Hub Test Host; [asked] records what was asked of it. */
    private fun withTestHost(asked: MutableList<String>, vararg apps: String, stopped: String = "[]", test: () -> Unit) {
        val real = PhoneControl.ask
        PhoneControl.ask = { _, method, arg, packages ->
            if (method != "state" && method != "running") asked += listOfNotNull(method, arg, packages.joinToString().ifEmpty { null }).joinToString(" ")
            if (method == "stop") """{"results":$stopped}""" else """{"apps":[${apps.joinToString()}]}"""
        }
        try {
            test()
        } finally {
            PhoneControl.ask = real
        }
    }

    private val chatGpt = phoneApp("com.openai.chatgpt", "ChatGPT", "service")
    private val google = phoneApp("com.google.android.googlequicksearchbox", "Google", "active", ""","assistant":true,"restricted":true""")
    private val music = phoneApp("com.example.music", "Music", "service")
    private val keyboard = phoneApp("com.example.keys", "Gboard", "active", ""","needed":"Keyboard"""")
    private val whatsApp = phoneApp("com.whatsapp", "WhatsApp", "active")

    private fun answerDialog(button: Int) {
        ShadowAlertDialog.getLatestAlertDialog().getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun systemStopsAllButWhatIsKeptAndSaysWhatHappened() {
        val asked = mutableListOf<String>()
        Settings(app).keptApps = setOf("com.example.music")
        val stopped = """[{"package":"com.openai.chatgpt","result":"stopped"},{"package":"com.google.android.googlequicksearchbox","result":"restarted","why":"Android started it again."}]"""
        withTestHost(asked, chatGpt, google, music, keyboard, stopped = stopped) {
            val screen = screen(SystemActivity::class.java, "system-loading")
            screen.tap("Stop apps")
            screen.until("2 apps to stop")
            checkLabels(screen)
            picture(screen, "system")
            screen.tap("Stop 2 apps")
            assertTrue("nothing is stopped before the user confirms", asked.isEmpty())
            answerDialog(AlertDialog.BUTTON_POSITIVE)
            screen.until("Stopped 1 app. 1 app could not be kept stopped")
            assertEquals(listOf("stop com.openai.chatgpt, com.google.android.googlequicksearchbox"), asked)
            assertTrue(screen.texts().containsAll(listOf("Could not be controlled: 1", "Google: Android started it again.", "Stopped: 1", "Kept: 2", "Music: On your list\nGboard: Keyboard")))
            picture(screen, "system-done")
        }
    }

    private fun SystemActivity.stopButton(name: String) = all().first { it.contentDescription == "Stop $name" }

    /** Answers as Test Host does: an app in [ends] is gone after its stop, any other one is back. */
    private fun withStoppable(asked: MutableList<String>, ends: Set<String>, vararg apps: String, during: () -> Unit = {}, test: (MutableSet<String>) -> Unit) {
        val real = PhoneControl.ask
        val gone = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        PhoneControl.ask = { _, method, _, packages ->
            if (method == "stop") {
                asked += packages.joinToString()
                during()
                val name = packages.single()
                if (name in ends) """{"results":[{"package":"$name","result":"stopped"}]}""".also { gone += name }
                else """{"results":[{"package":"$name","result":"restarted","why":"Android or another app started it again."}]}"""
            } else """{"apps":[${apps.filter { app -> gone.none { "\"$it\"" in app } }.joinToString()}]}"""
        }
        try {
            test(gone)
        } finally {
            PhoneControl.ask = real
        }
    }

    @Test
    fun oneAppStopsByItselfAndItsRowSaysWhatHappened() {
        val asked = mutableListOf<String>()
        val hold = java.util.concurrent.CountDownLatch(1)
        Settings(app).keptApps = setOf("com.example.music")
        val last = ai.hub.phone.core.CleanupReport(5, emptyList())
        Settings(app).lastCleanup = last
        withStoppable(asked, setOf("com.openai.chatgpt", "com.example.music"), chatGpt, google, music, keyboard, during = { hold.await() }) {
            val screen = screen(SystemActivity::class.java, "system-one-loading")
            screen.tap("Stop apps")
            screen.until("2 apps to stop")
            assertTrue("the phone needs it", screen.all().none { it.contentDescription == "Stop Gboard" })
            screen.stopButton("ChatGPT").performClick()
            assertTrue("nothing is stopped before the user confirms", asked.isEmpty())
            answerDialog(AlertDialog.BUTTON_POSITIVE)
            screen.until("Stopping…")
            assertFalse("one at a time", screen.stopButton("Google").isEnabled)
            screen.stopButton("Google").performClick()
            picture(screen, "system-one-stopping")
            hold.countDown()
            screen.until("Stopped.")
            assertEquals(listOf("com.openai.chatgpt"), asked)
            assertTrue("1 app to stop" in screen.texts())
            assertTrue("its row keeps its place", screen.texts().run { indexOf("ChatGPT") < indexOf("Google") })
            assertTrue(screen.all().none { it.contentDescription == "Stop ChatGPT" })

            // The question comes once; an app that is kept stops too and stays on the list.
            screen.stopButton("Music").performClick()
            screen.until("Stopping…")
            screen.untilGone("Stopping…")
            assertEquals("the kept app's row says it too", 2, screen.texts().count { it == "Stopped." })
            screen.stopButton("Google").performClick()
            screen.until("It came back. Android or another app started it again.")
            assertEquals(listOf("com.openai.chatgpt", "com.example.music", "com.google.android.googlequicksearchbox"), asked)
            assertTrue(screen.stopButton("Google").isEnabled)
            assertEquals(setOf("com.example.music"), Settings(app).keptApps)
            assertEquals("the report of the last cleanup stays as it was", last, Settings(app).lastCleanup)
            checkLabels(screen)
            picture(screen, "system-one-done")
        }
    }

    @Test
    fun anAppThePhoneNeedsByNowIsNotStopped() {
        val asked = mutableListOf<String>()
        Settings(app).cleanupExplained = true
        var needed = false
        val real = PhoneControl.ask
        PhoneControl.ask = { _, method, _, _ ->
            if (method == "stop") asked += method
            """{"apps":[${if (needed) phoneApp("com.example.music", "Music", "service", ""","needed":"Has the next alarm"""") else music}]}"""
        }
        try {
            val screen = screen(SystemActivity::class.java, "system-one-needed")
            screen.tap("Stop apps")
            screen.until("1 app to stop")
            needed = true
            screen.stopButton("Music").performClick()
            screen.until("Not stopped, the phone needs it: Has the next alarm.")
            assertTrue(asked.isEmpty())
            assertTrue(screen.all().none { it.contentDescription == "Stop Music" })
        } finally {
            PhoneControl.ask = real
        }
    }

    @Test
    fun aMessengerIsAskedAboutEachTime() {
        val asked = mutableListOf<String>()
        Settings(app).cleanupExplained = true
        withStoppable(asked, setOf("com.whatsapp"), whatsApp) {
            val screen = screen(SystemActivity::class.java, "system-one-messenger")
            screen.tap("Stop apps")
            screen.until("1 app to stop")
            screen.stopButton("WhatsApp").performClick()
            answerDialog(AlertDialog.BUTTON_NEGATIVE)
            assertTrue(asked.isEmpty())
            screen.stopButton("WhatsApp").performClick()
            answerDialog(AlertDialog.BUTTON_POSITIVE)
            screen.until("Stopped.")
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun stoppingOneAppFitsASmallPhoneWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        Settings(app).keptApps = setOf("com.example.music")
        Settings(app).cleanupExplained = true
        withStoppable(mutableListOf(), emptySet(), chatGpt, google, music, keyboard) {
            val screen = Robolectric.buildActivity(SystemActivity::class.java).setup().get()
            screen.tap("Stop apps")
            screen.until("2 apps to stop")
            screen.stopButton("ChatGPT").performClick()
            screen.until("It came back.")
            checkLabels(screen)
            picture(screen.stopButton("ChatGPT").parent.parent.parent as View, "system-one-small-large-text")
        }
    }

    @Test
    fun systemKeepsMessengersWhenAskedTo() {
        val asked = mutableListOf<String>()
        Settings(app).cleanupExplained = true
        withTestHost(asked, chatGpt, whatsApp) {
            val screen = screen(SystemActivity::class.java, "system-messenger")
            screen.tap("Stop apps")
            screen.until("2 apps to stop")
            screen.tap("Stop 2 apps")
            answerDialog(AlertDialog.BUTTON_POSITIVE)
            screen.until("could not be kept stopped")
            assertEquals(listOf("stop com.openai.chatgpt"), asked)
            assertEquals(setOf("com.whatsapp"), Settings(app).keptApps)
        }
    }

    @Test
    fun systemHoldsAnAiAppOutOfTheBackground() {
        val asked = mutableListOf<String>()
        withTestHost(asked, chatGpt, google) {
            val screen = screen(SystemActivity::class.java, "system-ai")
            screen.tap("Stop apps")
            screen.until("2 apps to stop")
            fun change(name: String) = screen.all().first { it.contentDescription == "Never let $name run in the background" }.performClick()
            change("ChatGPT")
            screen.until("ChatGPT may no longer run in the background.")
            change("Google")
            screen.until("Google may run in the background again.")
            assertEquals(listOf("restrict com.openai.chatgpt", "unrestrict com.google.android.googlequicksearchbox"), asked)
            screen.tap("Change the phone's assistant")
            assertEquals(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS, shadowOf(app).nextStartedActivity.action)
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun systemOnASmallPhone() = withTestHost(mutableListOf(), chatGpt, google, music, keyboard) {
        val screen = screen(SystemActivity::class.java, "system-small-start")
        screen.tap("Stop apps")
        screen.until("3 apps to stop")
        checkLabels(screen)
        picture(screen, "system-small")
    }

    @Test
    fun systemWithoutTestHostSaysWhyAndHelpsByHand() {
        val screen = screen(SystemActivity::class.java, "system-start")
        screen.tap("Stop apps")
        screen.until("Install AI Hub Test Host to stop apps")
        assertTrue("STOP BY HAND" in screen.texts())
        assertFalse(screen.texts().any { Regex("Stop \\d+ apps?").matches(it) })
        checkLabels(screen)
        picture(screen, "system-by-hand")
    }

    private fun running(name: String, label: String, activity: String, more: String = "", vararg processes: String) =
        """{"package":"$name","label":"$label","activity":"$activity"$more,"processes":[${processes.joinToString()}]}"""

    private fun process(name: String, activity: String, vararg ongoing: String) =
        """{"name":"$name","pid":1,"activity":"$activity"${if (ongoing.isEmpty()) "" else ongoing.joinToString(prefix = ""","ongoing":[""", postfix = "]") { "\"$it\"" }}}"""

    private val whatRuns = listOf(
        running("com.example.caller", "Caller", "service", "", process("com.example.caller", "idle"), process("com.example.caller:voice", "service", "Phone call", "Microphone in use")),
        running("com.example.music", "Music", "service", "", process("com.example.music:voice", "service", "Plays media")),
        running("com.android.chrome", "Chrome", "active", "", process("com.android.chrome", "active"), process("com.android.chrome:sandboxed_process0:org.chromium.content.app.SandboxedProcessService0:0", "active")),
        running("com.example.keys", "Gboard", "active", ""","needed":"Keyboard"""", process("com.example.keys", "active")),
        running("com.example.notes", "Notes", "idle", ""","other_profile":true""", process("com.example.notes", "idle")),
        running("com.android.systemui", "System UI", "active", ""","system":true,"needed":"Part of Android"""", process("com.android.systemui", "active")),
    )

    private fun look(apps: List<String> = whatRuns, gaps: String = "") =
        """{"apps":[${apps.joinToString()}],"system":[${process("android.hardware.sensors-service.multihal", "unknown")},${process("init", "unknown")}],"kernel_threads":160,"gaps":[$gaps]}"""

    /** Test Host with only the switch for seeing what runs; [answer] gives each look. */
    private fun whileWatching(answer: () -> String, test: (asked: List<String>) -> Unit) {
        val real = PhoneControl.ask
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        PhoneControl.ask = { _, method, _, _ ->
            asked += method
            if (method == "running") answer() else error("Phone cleanup is off.")
        }
        try {
            test(asked)
        } finally {
            PhoneControl.ask = real
        }
    }

    @Test
    fun whatRunsNamesEveryAppAndWhatItDoes() = whileWatching({ look() }) { asked ->
        val screen = screen(SystemActivity::class.java, "runs-loading")
        screen.until("6 apps")
        assertTrue(screen.texts().containsAll(listOf("2 with ongoing work · 10 processes in all", "ONGOING WORK · 2", "Phone call · Microphone in use\n2 processes", "Plays media\n1 process", "Works in the background\n1 process · never stopped: keyboard", "Idle, kept in memory\n1 process · other profile")))
        assertTrue(screen.texts().any { "Who started an app" in it && "between two looks" in it })
        assertFalse("Android's own stay in their closed group", "System UI" in screen.texts())
        checkLabels(screen)
        picture(screen, "runs")
        screen.all().first { it.isClickable && it is ViewGroup && views(it).any { v -> (v as? TextView)?.text == "Caller" } }.performClick()
        screen.tap("Show 1 part and 2 processes")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(screen.texts().any { "Main process: Idle, kept in memory\nvoice: Phone call · Microphone in use" in it })
        assertTrue("System UI" in screen.texts() && screen.texts().any { "160 threads" in it })
        assertEquals("looking asks for nothing else", setOf("running"), asked.toSet())
        checkLabels(screen)
        picture(screen, "runs-open")
        screen.tap("Stop apps")
        screen.until("Phone cleanup is off.")
        screen.tap("What runs")
        screen.until("6 apps")
    }

    @Test
    fun whatRunsLooksAgainOnlyWhileItIsOpen() {
        var answer = { look() }
        whileWatching({ answer() }) { asked ->
            val started = Robolectric.buildActivity(SystemActivity::class.java).setup()
            val screen = started.get()
            screen.until("6 apps")
            fun later() {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(WhatRunsPart.AGAIN_MS))
                Thread.sleep(200)
                shadowOf(Looper.getMainLooper()).idle()
            }
            answer = { look(whatRuns.drop(1), "\"Android did not list its own system processes.\"") }
            later()
            screen.until("5 apps")
            screen.until("Android did not list its own system processes.")
            answer = { error("Wireless debugging: off") }
            later()
            screen.until("This list is old. Wireless debugging: off")
            assertTrue("5 apps" in screen.texts())
            answer = { look() }
            screen.tap("Look again")
            screen.until("6 apps")
            started.pause()
            val before = asked.size
            repeat(3) { later() }
            assertEquals(before, asked.size)
        }
    }

    private val adminKey = android.content.pm.Signature(byteArrayOf(1, 2, 3))
    private val adminCertificate = java.security.MessageDigest.getInstance("SHA-256").digest(adminKey.toByteArray()).joinToString("") { "%02x".format(it) }

    /** AI Hub Admin as this app meets it: it asks the user, and [allow] is what the user says. */
    private fun withAdmin(asked: MutableList<String>, allow: () -> Boolean, refuse: () -> String? = { null }, certificate: String = adminCertificate, test: () -> Unit) {
        val real = Admin.call
        val built = Admin.certificate
        Admin.certificate = certificate
        val signing = org.robolectric.shadow.api.Shadow.newInstanceOf(android.content.pm.SigningInfo::class.java)
        shadowOf(signing).setSignatures(arrayOf(adminKey))
        shadowOf(app.packageManager).installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = Admin.PACKAGE
                signingInfo = signing
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = Admin.PACKAGE }
            },
        )
        shadowOf(app.packageManager).addOrUpdateProvider(
            android.content.pm.ProviderInfo().apply {
                packageName = Admin.PACKAGE
                name = "AdminProvider"
                authority = "${Admin.PACKAGE}.hub"
            },
        )
        Admin.call = { _, method, extras ->
            assertEquals(1, extras.getInt("contract"))
            val request = extras.getString("request")
            if (method != "state") asked += listOfNotNull(method, request, extras.getStringArrayList("packages")?.joinToString()).joinToString(" ")
            android.os.Bundle().apply {
                val no = refuse()
                when {
                    no != null -> putString("error", no)
                    method == "state" -> putString("json", """{"apps":[$chatGpt,$music]}""")
                    method == "version" -> putString("json", """{"contract":1,"switches":{"update":true}}""")
                    method == "running" -> putString("json", look())
                    method == "update_ai_hub" -> putString("json", """{"updated":false,"version":null}""")
                    request == null -> {
                        putString("request", "id1")
                        putParcelable("confirm", android.app.PendingIntent.getActivity(app, 0, Intent("question"), android.app.PendingIntent.FLAG_IMMUTABLE))
                    }
                    allow() -> putString("json", """{"results":[{"package":"com.openai.chatgpt","result":"${if (method == "stop") "stopped" else "restricted"}"}]}""")
                    else -> putString("error", "Not confirmed in AI Hub Admin, or too late. Nothing was changed.")
                }
            }
        }
        try {
            test()
        } finally {
            Admin.call = real
            Admin.certificate = built
        }
    }

    /** Waits for Admin's question on the screen and closes it, as Android does after the user's answer. */
    private fun SystemActivity.closeQuestion() {
        val until = System.currentTimeMillis() + 5_000
        while (shadowOf(this).lastIntentSenderRequest == null && System.currentTimeMillis() < until) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        val request = shadowOf(this).lastIntentSenderRequest!!
        Admin.closed(request.requestCode)
    }

    @Test
    fun adminAsksTheUserBeforeAnythingStops() {
        val asked = mutableListOf<String>()
        var allow = false
        Settings(app).cleanupExplained = true
        Settings(app).keptApps = setOf("com.example.music")
        withAdmin(asked, { allow }) {
            val screen = screen(SystemActivity::class.java, "system-admin")
            screen.tap("Stop apps")
            screen.until("1 app to stop")
            screen.tap("Stop 1 app")
            screen.closeQuestion()
            screen.until("Not done: Not confirmed in AI Hub Admin")
            assertNull(Settings(app).lastCleanup)
            assertEquals(listOf("stop com.openai.chatgpt", "stop id1"), asked.filter { it.startsWith("stop") })
        }
    }

    @Test
    fun adminAsksAlsoForOneAppAndItsNoStandsInTheRow() {
        val asked = mutableListOf<String>()
        Settings(app).cleanupExplained = true
        withAdmin(asked, { false }) {
            val screen = screen(SystemActivity::class.java, "system-admin-one")
            screen.tap("Stop apps")
            screen.until("2 apps to stop")
            screen.stopButton("Music").performClick()
            screen.closeQuestion()
            screen.until("Not stopped. Not confirmed in AI Hub Admin")
            assertEquals(listOf("stop com.example.music", "stop id1"), asked.filter { it.startsWith("stop") })
        }
    }

    @Test
    fun adminStopsAfterTheUsersYes() {
        Settings(app).cleanupExplained = true
        Settings(app).keptApps = setOf("com.example.music")
        withAdmin(mutableListOf(), { true }) {
            val screen = screen(SystemActivity::class.java, "system-admin-yes")
            screen.tap("Stop apps")
            screen.until("1 app to stop")
            screen.tap("Stop 1 app")
            screen.closeQuestion()
            screen.until("Stopped 1 app.")
        }
    }

    @Test
    fun adminsRefusalIsShownAndNotGoneAround() {
        val asked = mutableListOf<String>()
        withAdmin(asked, { true }, { "This is off. In AI Hub Admin turn on \"See what runs\"." }) {
            val screen = screen(SystemActivity::class.java, "runs-admin-off")
            screen.until("Turn on \"See what runs\"")
            assertEquals(listOf("running "), asked.distinct())
            picture(screen, "runs-admin-off")
        }
    }

    @Test
    fun anAppThatOnlyHasAdminsNameIsNotUsed() {
        val asked = mutableListOf<String>()
        for ((name, certificate) in listOf("runs-admin-wrong" to "f".repeat(64), "runs-admin-unset" to "")) withAdmin(asked, { true }, certificate = certificate) {
            assertFalse(Admin.installed(app))
            assertEquals(PhoneControl.TEST_HOST, PhoneControl.helper(app).first)
            assertTrue(runCatching { Admin.ask(app, "stop", listOf("com.openai.chatgpt")) }.isFailure)
            assertEquals("Allow \"Install unknown apps\" for AI Hub first.", Updates.check(app))
            val screen = screen(SystemActivity::class.java, name)
            screen.until("Install AI Hub Test Host to see what runs")
            assertEquals(certificate.isNotEmpty(), screen.all().filterIsInstance<TextView>().any { it.isShown && it.text.toString() == Admin.NOT_GENUINE })
            picture(screen, name)
        }
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun anotherAppInAdminsPlaceGetsNoAnswerAndItsQuestionStaysClosed() {
        val asked = mutableListOf<String>()
        withAdmin(asked, { true }, { Admin.certificate = "f".repeat(64); null }) {
            val screen = screen(SystemActivity::class.java, "system-admin-replaced")
            asked.clear()
            Admin.certificate = adminCertificate
            assertTrue(runCatching { Admin.ask(app, "stop", listOf("com.openai.chatgpt")) }.isFailure)
            assertEquals(listOf("stop com.openai.chatgpt"), asked)
            assertNull(shadowOf(screen).lastIntentSenderRequest)
        }
    }

    @Test
    fun aQuestionForARequestThatChangesNothingIsNotShown() {
        val asked = mutableListOf<String>()
        withAdmin(asked, { true }) { assertTrue(runCatching { Admin.ask(app, "unrestrict", listOf("com.openai.chatgpt")) }.isFailure) }
        assertEquals(listOf("unrestrict com.openai.chatgpt"), asked)
    }

    @Test
    fun adminUpdatesTheAppWhenSwitchedOnThere() {
        val asked = mutableListOf<String>()
        var told = 0
        withAdmin(asked, { true }) { assertEquals("This is the newest version.", Updates.check(app) { told++ }) }
        assertEquals(listOf("version ", "update_ai_hub "), asked)
        withAdmin(asked, { true }, { "Not now." }) { assertEquals("Allow \"Install unknown apps\" for AI Hub first.", Updates.check(app) { told++ }) }
        assertEquals(1, told)
    }

    @Test
    fun anOldTestHostIsToBeUpdated() {
        screen(SystemActivity::class.java, "runs-none").until("Install AI Hub Test Host to see what runs")
        shadowOf(app.packageManager).addOrUpdateProvider(
            android.content.pm.ProviderInfo().apply {
                packageName = PhoneControl.TEST_HOST
                name = "CleanupProvider"
                authority = "${PhoneControl.TEST_HOST}.cleanup"
            },
        )
        screen(SystemActivity::class.java, "runs-old").until("Update AI Hub Test Host to see what runs")
    }

    private val reasons = mapOf(
        "pair" to ("Wireless debugging: pair with wireless debugging in AI Hub Test Host" to "Pair your phone once to stop apps"),
        "pair-again" to ("Wireless debugging: the phone has forgotten the pairing; pair again in AI Hub Test Host" to "Pair your phone again to stop apps"),
        "off" to ("Wireless debugging: wireless debugging is off or the phone is not on Wi-Fi; turn it on in the developer options" to "Turn on wireless debugging to stop apps"),
        "switch" to ("Phone cleanup is off. In AI Hub Test Host turn on \"Let AI Hub stop other apps\"." to "Turn on \"Let AI Hub stop other apps\""),
        "install" to ("AI Hub Test Host is not installed on this phone." to "Install AI Hub Test Host to stop apps"),
        "update" to (PhoneControl.TOO_OLD to "Update AI Hub Test Host to stop apps"),
        "no-answer" to ("Wireless debugging: wireless debugging did not answer" to "Try again to stop apps"),
        "other" to ("Android did not say which apps run." to "Try again to stop apps"),
    )

    private fun installTestHost() = shadowOf(app.packageManager).run {
        val main = android.content.ComponentName(PhoneControl.TEST_HOST, "Main")
        addActivityIfNotPresent(main)
        addIntentFilterForActivity(main, android.content.IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }

    /** Draws the whole card of each reason, also the part below the edge of the screen. */
    private fun drawSteps(more: String) {
        installTestHost()
        val real = PhoneControl.ask
        try {
            for ((name, texts) in reasons) {
                val (reason, title) = texts
                PhoneControl.ask = { _, _, _, _ -> error(reason) }
                val screen = Robolectric.buildActivity(SystemActivity::class.java).setup().get()
                screen.tap("Stop apps")
                screen.until(title)
                checkLabels(screen)
                picture(screen.all().filterIsInstance<TextView>().first { it.text.toString() == title }.parent as View, "steps-$name$more")
            }
        } finally {
            PhoneControl.ask = real
        }
    }

    @Test
    fun eachReasonHasItsSteps() = drawSteps("")

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun theStepsFitASmallPhoneWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        drawSteps("-small-large-text")
    }

    @Test
    fun theStepsAreAListAndGoAwayOnceDone() {
        installTestHost()
        val real = PhoneControl.ask
        var paired = false
        PhoneControl.ask = { _, _, _, _ -> if (paired) """{"apps":[$chatGpt]}""" else error(reasons.getValue("pair").first) }
        try {
            val started = Robolectric.buildActivity(SystemActivity::class.java).setup()
            val screen = started.get()
            screen.tap("Stop apps")
            screen.until("Pair your phone once to stop apps")
            val step = screen.all().filterIsInstance<TextView>().first { it.text.startsWith("2.  ") }
            assertEquals(1, step.createAccessibilityNodeInfo().collectionItemInfo.rowIndex)
            assertEquals(6, (step.parent as View).createAccessibilityNodeInfo().collectionInfo.rowCount)
            screen.tap("Open AI Hub Test Host")
            assertEquals(PhoneControl.TEST_HOST, shadowOf(app).nextStartedActivity.component!!.packageName)
            started.pause()
            paired = true
            started.resume()
            screen.until("1 app to stop")
        } finally {
            PhoneControl.ask = real
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun whatRunsOnASmallPhoneWithLargeText() = whileWatching({ look(gaps = "\"Android did not say what the apps do right now, so this is estimated from their priority.\"") }) {
        RuntimeEnvironment.setFontScale(2f)
        val screen = Robolectric.buildActivity(SystemActivity::class.java).setup().get()
        screen.until("6 apps")
        screen.tap("Show 1 part and 2 processes")
        shadowOf(Looper.getMainLooper()).idle()
        checkLabels(screen)
        picture(screen, "runs-small-large-text")
    }

    @Test
    fun permissionsMarkWhatIsGranted() {
        grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS)
        val rows = screen(PermissionsActivity::class.java, "permissions").all().mapNotNull { it.contentDescription?.toString() }
        assertTrue(rows.any { it.startsWith("Microphone, allowed") })
        assertTrue(rows.any { it.startsWith("Contacts, allowed") })
        assertTrue(rows.any { it.startsWith("Phone calls, not allowed") })
    }

    @Test
    fun configurationHoldsTheSettings() {
        val texts = screen(ConfigActivity::class.java, "configuration").texts()
        assertTrue(texts.containsAll(listOf("Hub URL", "Phone key", "Connect", "Microphone source", "Sensitivity", "Confirmation tone", "Update by itself", "Check for an update")))
    }

    @Test
    fun logsHoldTheLogActions() {
        WakeLog.add(app, "started (app button): source VOICE_RECOGNITION, threshold 0.25")
        WakeLog.add(app, "HEARD \"Hey Hub, stop\" #1: pause paused via session com.example.player in 120 ms")
        val logs = screen(LogsActivity::class.java, "logs")
        assertTrue(logs.texts().containsAll(listOf("Refresh", "Share", "Clear")))
        assertTrue(logs.texts().any { "HEARD" in it })
    }

    @Test
    fun playlistsShowWhatIsSaved() {
        Settings(app).playlists = listOf(
            Playlist("Workout", "PLworkout", PlayApp.YOUTUBE_MUSIC),
            Playlist("Evening jazz", "PLjazz", PlayApp.YOUTUBE),
        )
        val shown = screen(PlaylistsActivity::class.java, "playlists")
        assertTrue(shown.texts().containsAll(listOf("Workout", "Evening jazz", "Add by link")))
        val described = shown.all().mapNotNull { it.contentDescription?.toString() }
        assertTrue(described.containsAll(listOf("Play Workout in YouTube Music", "Remove Evening jazz")))
    }

    @Test
    fun aSharedPlaylistIsSavedOnlyAfterTheUserConfirms() {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://music.youtube.com/playlist?list=PLshared&si=x")
        Robolectric.buildActivity(PlaylistsActivity::class.java, share).setup()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(Settings(app).playlists.isEmpty())
        views(dialog.window!!.decorView).filterIsInstance<EditText>().single().setText("Gym")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("Gym" to PlayApp.YOUTUBE_MUSIC), Settings(app).playlists.map { it.name to it.app })
    }

    /** The counts at the top of Cleanup: one line, also with kept sessions and on a small phone. */
    private fun summaryLines(screen: Activity) = screen.all().filterIsInstance<TextView>().single { it.text.endsWith(" dead") }.lineCount

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun cleanupCountsStayOnOneLineOnASmallPhone() {
        val big = keptReview.replace(""""counts":{"active":1,"stale":1,"dead":0,"recent":0,"kept":2}""", """"counts":{"active":12,"stale":31,"dead":14,"recent":0,"kept":12}""")
        val (server, _) = sessionsHub({ big }) { "{}" }
        try {
            val screen = screen(CleanupActivity::class.java, "cleanup-small-start")
            screen.until("12 active · 31 stale · 14 dead")
            assertEquals(1, summaryLines(screen))
            assertEquals(1, screen.all().filterIsInstance<TextView>().single { it.text == "12 marked keep" }.lineCount)
            checkLabels(screen)
            picture(screen, "cleanup-small")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aFailedKeyCheckDoesNotHideTheInbox() {
        val inbox = """{"at":"2026-12-20T17:00:00Z","bridge_alive":true,"key":"approved","waiting":[$question],"running":[]}"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/phone/inbox") { ex -> inbox.toByteArray().let { ex.sendResponseHeaders(200, it.size.toLong()); ex.responseBody.write(it) }; ex.close() }
            createContext("/phone/key") { ex -> ex.sendResponseHeaders(500, -1); ex.close() }
            start()
        }
        val signer = Hub.signer
        try {
            Hub.signer = object : AnswerSigner {
                override fun publicKey() = "public"
                override fun sign(payload: String) = "signed"
            }
            val pairing = Pairing("http://127.0.0.1:${server.address.port}", "k".repeat(32))
            Settings(app).run {
                this.pairing = pairing
                keyCode = "ABCD2345"
                keyApproved = false
                inboxError = "old"
            }
            Hub.connect = { HubClient(pairing) }
            assertEquals(listOf("Name of the tool"), Hub.refresh(app)?.waiting?.map { it.title })
            assertEquals(null, Settings(app).inboxError)
            assertFalse(Settings(app).keyApproved)
        } finally {
            Hub.signer = signer
            server.stop(0)
        }
    }

    @Test
    fun aPairingLinkToAnotherHubAsksFirst() {
        val mine = Pairing("https://my-hub.example", "k".repeat(32))
        Settings(app).pairing = mine
        val link = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("aihub://pair?url=https%3A%2F%2Fother.example&key=${"x".repeat(32)}"))
        val config = Robolectric.buildActivity(ConfigActivity::class.java, link).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(shadowOf(dialog).message.toString().contains("other.example instead of my-hub.example"))
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(mine, Settings(app).pairing)
        assertEquals("https://my-hub.example", config.all().filterIsInstance<EditText>().first().text.toString())
    }

    @Test
    fun aTypedAnswerSurvivesTurningThePhone() {
        waiting(question)
        val controller = Robolectric.buildActivity(InboxActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        controller.get().all().filterIsInstance<EditText>().single().setText("Hub, not Home")
        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Hub, not Home", controller.get().all().filterIsInstance<EditText>().single().text.toString())
    }

    @Test
    fun theHighRiskConfirmationIgnoresTapsThroughOverlays() {
        waiting(push)
        val inbox = screen(InboxActivity::class.java, "inbox-high-confirm")
        inbox.all().filterIsInstance<TextView>().first { it.text == "Allow" }.performClick()
        assertTrue(ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured)
    }

    @Test
    fun aResultAfterTheScreenClosedGoesNowhere() {
        val controller = Robolectric.buildActivity(LogsActivity::class.java).setup()
        val gate = java.util.concurrent.CountDownLatch(1)
        var delivered = false
        val jobs = OneAtATime(controller.get())
        assertTrue(jobs.start({ gate.await() }) { delivered = true })
        assertFalse(jobs.start({}) {})
        controller.pause().stop().destroy()
        gate.countDown()
        val deadline = System.currentTimeMillis() + 5_000
        while (jobs.busy && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertFalse(jobs.busy)
        assertFalse(delivered)
    }

    @Test
    fun launcherIcon() {
        val size = 432
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        app.getDrawable(R.mipmap.ic_launcher)!!.apply { setBounds(0, 0, size, size) }.draw(Canvas(bitmap))
        File("build/screenshots/icon.png").apply { parentFile!!.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
