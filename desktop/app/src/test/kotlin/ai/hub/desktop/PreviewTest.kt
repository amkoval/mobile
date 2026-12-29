package ai.hub.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import kotlin.test.assertEquals
import kotlin.test.Test
import kotlinx.serialization.json.JsonPrimitive

/** What the requester does, on the whole app. The pictures it makes are to be looked at. */
@OptIn(ExperimentalTestApi::class)
class PreviewTest {
    @Test
    fun allowsARequestOnlyInTheWindowOfTheHost() = Preview.run(412, 860) { app ->
        app.has("Papers and taxes")
        onAllNodesWithText("Papers and taxes").onFirst().performClick()
        // The dashboard has a "Review" and an "Open the session" too.
        app.has("Next step")
        // This one waits at the hub, where the preview cannot answer.
        onNodeWithText("Review").performClick()
        app.has("Answer this in the AI Hub app.")
        app.picture("narrow-elsewhere")
        onNodeWithText("Open the session").performClick()
        app.has("I have to read the letter")
        app.has("Asks for permission")
        onNodeWithText("Review").performClick()
        app.has("Allow this?")
        app.has("Reason for a refusal")
        app.picture("narrow-allow")
        onNodeWithText("Allow").performClick()
        app.gone("Allow this?")
        app.gone("Asks for permission")
        // One Back leads to the objective, not to the list of the sessions.
        onNodeWithContentDescription("Back").performClick()
        app.has("Next step")
    }

    @Test
    fun answersWritesAndStops() = Preview.run { app ->
        app.has("Trip to Lviv")
        runOnUiThread { app.host.state.go("sessions/s2") }
        app.has("Night train")
        // The list tells what it waits for, and which session is open.
        app.has(hasText("Plan the trip to Lviv") and hasText("Question · ", substring = true) and isSelected())
        onNodeWithText("Night train").performClick()
        app.picture("wide-question-chosen")
        onNodeWithText("Reply").performClick()
        app.gone("Night train")

        onNode(hasText("Message") and hasSetTextAction()).performTextInput("Not on a Sunday")
        waitForIdle()
        runOnUiThread { app.host.state.go("sessions/s1") }
        app.has("Nothing was said here yet.")
        app.gone("Not on a Sunday")
        // The list knows of it, and it is there again in the session.
        fun drafts() = app.host.state.sessions!!.view.rows.filter { it.draft }.map { it.id }
        app.until("the draft is kept") { drafts() == listOf("s2") }
        runOnUiThread { app.host.state.go("sessions/s2") }
        app.has("Not on a Sunday")
        onNodeWithContentDescription("Send now").performClick()
        app.until("the message is taken") { onAllNodes(hasText("Not on a Sunday") and hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        app.until("the draft is gone") { drafts().isEmpty() }
        app.until("the message is sent") { app.host.state.outbox.isEmpty() }

        onNodeWithText("Stop").performClick()
        waitForIdle()
        assertEquals(null, app.host.state.notice)
    }

    @Test
    fun keepsAnUnsentTextAndEmptiesTheFieldAfterSending() = Preview.run { app ->
        val field = hasText("Message") and hasSetTextAction()
        fun go(path: String, shows: String, text: String) {
            runOnUiThread { app.host.state.go(path) }
            app.has(shows)
            app.has(field and hasText(text))
        }
        fun away() {
            runOnUiThread { app.host.state.switch("dashboard") }
            app.gone("Send now")
            app.until("no field") { onAllNodes(field).fetchSemanticsNodes().isEmpty() }
            runOnUiThread { app.host.state.switch("sessions") }
            app.has(field)
        }
        app.has("Trip to Lviv")
        go("sessions/s2", "Night train", "")
        onNode(field).performTextInput("For the trip")
        away()
        onNode(field and hasText("For the trip")).assertExists()
        go("sessions/s1", "Nothing was said here yet.", "")
        onNode(field).performTextInput("For the other")
        go("sessions/s2", "Night train", "For the trip")
        app.restart()
        app.has(field and hasText("For the trip"))
        go("sessions/s1", "Nothing was said here yet.", "For the other")

        onNode(field).performClick()
        onNode(field).performKeyInput { pressKey(Key.Enter); pressKey(Key.Enter) }
        app.until("the message is sent") { app.host.state.outbox.isEmpty() && app.host.state.sending.isEmpty() }
        fun empty() = app.until("an empty field") { app.host.state.field("s1").text.isEmpty() && app.host.state.sessions?.view?.rows?.none { it.draft && it.id == "s1" } == true }
        empty()
        away()
        empty()
        app.restart()
        empty()
        app.until("sent once") { app.host.state.talk?.items?.count { it.text == "For the other" } == 1 }
    }

    @Test
    fun dictatesIntoTheSessionWhereItWasStarted() = Preview.run(412, 860) { app ->
        val field = hasText("Message") and hasSetTextAction()
        app.has("Trip to Lviv")
        runOnUiThread { app.host.state.go("sessions/s2") }
        app.has("Night train")
        bothWays(app, "narrow-dictation-rest")
        onNodeWithContentDescription("Dictate").performClick()
        app.has("The microphone is on. Listening for “Plan the trip to Lviv”.")
        assertEquals(true, app.listening)
        // What was understood so far.
        app.has("Pleas")
        bothWays(app, "narrow-dictation-listening")
        app.scale = 2f
        bothWays(app, "narrow-dictation-listening-large")
        app.scale = 1f
        runOnUiThread { app.host.state.go("sessions/s1") }
        app.has("Nothing was said here yet.")
        onNodeWithText("Stop and write").performClick()
        app.until("it is over") { app.host.state.dictation == null }
        assertEquals(false, app.listening)
        onNode(field and hasText("Please look")).assertDoesNotExist()
        runOnUiThread { app.host.state.go("sessions/s2") }
        app.has(field and hasText("Please look at the day train too."))
        // Not sent, and the open question is as it was.
        app.has("Night train")
        assertEquals(0, app.host.state.talk?.items?.count { it.text == "Please look at the day train too." })

        onNodeWithContentDescription("Dictate").performClick()
        app.has("The microphone is on.")
        app.host.app.window(false)
        app.until("the microphone is closed") { !app.listening && app.host.state.dictation == null }
        assertEquals(null, app.host.state.notice)
    }

    @Test
    fun saysWhyItCannotDictate() {
        for ((form, size) in mapOf("narrow" to (412 to 860), "wide" to (1200 to 800))) for (model in listOf(true, false)) Preview.run(size.first, size.second, model = model) { app ->
            app.hasMicrophone = false
            app.has("Trip to Lviv")
            runOnUiThread { app.host.state.go("sessions/s2") }
            app.has("Night train")
            onNodeWithContentDescription("Dictate").performClick()
            app.has(if (model) "No microphone can be used." else "Paseo cannot take dictation now.")
            app.until("it is over") { app.host.state.dictation == null }
            onNodeWithContentDescription("Dictate").assertIsEnabled()
            bothWays(app, "$form-dictation-" + if (model) "no-microphone" else "no-model")
            if (form == "narrow" || !model) return@run
            onNodeWithText("Close").performClick()
            app.hasMicrophone = true
            onNodeWithContentDescription("Dictate").performClick()
            app.has("The microphone is on.")
            app.has("Pleas")
            bothWays(app, "wide-dictation-listening")
            onNodeWithText("Discard").performClick()
            app.until("it is dropped") { app.host.state.dictation == null }
            assertEquals("", app.host.state.field("s2").text)
        }
    }

    private fun bothWays(app: Preview, name: String) {
        app.picture(name)
        app.dark = true
        app.picture("$name-dark")
        app.dark = false
    }

    @Test
    fun theListSlidesOverTheConversationInANarrowWindow() = Preview.run(412, 860) { app ->
        app.has("Trip to Lviv")
        runOnUiThread { app.host.state.go("sessions/s5") }
        app.has("works on both screens")
        onNodeWithContentDescription("Show the list").performClick()
        app.has("Search sessions")
        app.picture("narrow-drawer", whole = true)
        onNodeWithContentDescription("Hide the list").performClick()
        app.gone("Search sessions")
        onNodeWithContentDescription("Show the list").performClick()
        app.has("Search sessions")
        onAllNodesWithText("Plan the trip to Lviv").onFirst().performClick()
        app.gone("Search sessions")
        app.has("Night train")
        assertEquals("sessions/s2", app.host.state.shell?.path)
        // It is not what the wide window remembers.
        assertEquals(false, "listOpen" in app.saved())
    }

    @Test
    fun remembersTheListAndTheChatTextOnThisDevice() = Preview.run { app ->
        app.has("Trip to Lviv")
        runOnUiThread { app.host.state.go("sessions/s5") }
        app.has("works on both screens")
        onNodeWithContentDescription("Width of the list").requestFocus()
        onNodeWithContentDescription("Width of the list").performKeyInput { pressKey(Key.MoveHome) }
        app.picture("wide-list-narrow")
        onNodeWithContentDescription("Chat text size").performClick()
        repeat(3) { onNodeWithContentDescription("Larger chat text").performClick() }
        app.picture("wide-chat-text", whole = true)
        onAllNodes(isRoot()).onFirst().performMouseInput { click(Offset(1f, 1f)) }
        app.gone("Same as the app")
        onNodeWithContentDescription("Hide the list").performClick()
        app.gone("Search sessions")
        app.picture("wide-list-closed")
        app.until("it is saved") { app.saved().let { "\"listWidth\":260" in it && "\"listOpen\":false" in it && "\"chatText\":130" in it } }
        app.restart()
        app.has("works on both screens")
        onNodeWithContentDescription("Show the list").performClick()
        app.has("Search sessions")
        onNodeWithContentDescription("Chat text size").performClick()
        app.has("130 %")
    }

    @Test
    fun opensALinkThroughTheHost() = Preview.run { app ->
        app.has("Trip to Lviv")
        runOnUiThread { app.host.state.act("sessions", "link") { put("url", JsonPrimitive("https://example.org/")) } }
        app.until("the link is open") { app.opened == listOf("https://example.org/") }
    }

    @Test
    fun connectsAndRemoves() = Preview.run(412, 860, connect = false) { app ->
        app.has("Connections")
        app.picture("narrow-not-connected")
        onNodeWithText("Connections").performClick()
        app.has("Not connected. The dashboard needs it.")
        val links = onAllNodes(hasSetTextAction())
        links[0].performTextInput("aihub://pair?url=https%3A%2F%2Fhub.example&key=short")
        onAllNodesWithText("Connect")[0].performClick()
        app.has("at least 24 characters")
        links[2].performTextInput("https://example.org/")
        onAllNodesWithText("Connect")[1].performScrollTo().performClick()
        app.has("This is not a pairing link of Paseo.")
        app.picture("narrow-connections")

        links[0].performTextReplacement(app.hub)
        onAllNodesWithText("Connect")[0].performScrollTo().performClick()
        links[2].performTextReplacement(app.offer)
        onAllNodesWithText("Connect")[1].performScrollTo().performClick()
        app.has("A computer is paired.")
        app.has("Version of the test")
        onNodeWithText("Licences").performScrollTo().performClick()
        app.has("org.jetbrains.skiko")
        app.picture("narrow-licences")
        onAllNodesWithText("Close").onLast().performClick()
        app.has("Reads the objectives from http://127.0.0.1")
        onNodeWithText("Close").performScrollTo().performClick()
        app.has("Trip to Lviv")
        onAllNodesWithText("Sessions").onFirst().performClick()
        app.has("Phone app: larger text")

        onNodeWithText("Connections").performClick()
        onAllNodesWithText("Remove")[1].performScrollTo().performClick()
        app.has("Not connected. The sessions need it.")
        onNodeWithText("Close").performScrollTo().performClick()
        app.gone("Phone app: larger text")
    }

    @Test
    fun choosesTheInterface() = Preview.run(720, 780) { app ->
        app.has("Trip to Lviv")
        app.note = "The other one did not open."
        app.has("The other one did not open.")
        app.picture("interface-note")
        onNodeWithText("Close").performClick()
        app.gone("The other one did not open.")

        app.outside = true
        app.gone("Trip to Lviv")
        app.connecting = true
        app.has("Another one")
        app.gone("Open it now")
        onNodeWithText("Another one").performScrollTo().performClick()
        app.has("Open it now")
        onNodeWithText("Open it now").performScrollTo()
        app.picture("interface-choice")
        assertEquals("compose", app.host.setting.state().now)
        onNodeWithText("Open it now").performClick()
        assertEquals(1, app.reopened)
        assertEquals("other", app.host.setting.opening())
    }

    @Test
    fun allowsWithoutTheScreens() = Preview.run(720, 780) { app ->
        app.has("Papers and taxes")
        runOnUiThread { app.host.state.go("sessions/s0") }
        app.has("Asks for permission")
        onNodeWithText("Review").performClick()
        app.has("Allow this?")
        app.outside = true
        app.gone("Asks for permission")
        app.has("Allow this?")
        app.picture("interface-allow")
        onNodeWithText("Allow").performClick()
        app.gone("Allow this?")
        app.outside = false
        app.has("I have to read the letter")
        app.gone("Asks for permission")
    }

    @Test
    fun looksRight() {
        for ((form, size) in mapOf("narrow" to (412 to 860), "wide" to (1200 to 800))) Preview.run(size.first, size.second) { app ->
            fun go(path: String, shows: String) {
                runOnUiThread { app.host.state.go(path) }
                app.has(shows)
            }
            app.has("Which train should I look at?")
            app.picture("$form-dashboard")
            go("dashboard/trip", "Main agent")
            app.picture("$form-objective")
            go("sessions", "Phone app: larger text")
            app.picture("$form-sessions")
            go("sessions/s5", "works on both screens")
            app.picture("$form-session")
            if (form == "narrow") {
                onNode(hasScrollToNodeAction()).performScrollToNode(hasText("1 failed", substring = true))
                onNode(hasText("1 failed", substring = true)).performClick()
                app.has(hasStateDescription("Unfolded"))
                app.picture("$form-steps")
            }
            go("sessions/s2", "Night train")
            app.picture("$form-question")
            app.dark = true
            app.picture("$form-question-dark")
            // The question is in the session too, which is still there.
            go("dashboard", "In progress")
            app.picture("$form-dashboard-dark")
            onNodeWithContentDescription("Filter").performClick()
            app.picture("$form-dashboard-dark-menu", whole = true)
            onNodeWithText("Agent working (", substring = true).performClick()
            app.has(hasContentDescription("Filter: Agent working"))
            onNodeWithText("Active (", substring = true).performClick()
            app.has(hasContentDescription("Filter: Agent working, Active"))
            onAllNodes(isRoot()).onFirst().performMouseInput { click(Offset(1f, 1f)) }
            app.gone("Who has to act")
            app.picture("$form-dashboard-dark-filter")
            app.dark = false
            app.picture("$form-dashboard-filter")
            app.dark = true
            app.scale = 2f
            app.picture("$form-dashboard-dark-large-filter")
            onNodeWithContentDescription("Clear the filter").performClick()
            app.has("Which train should I look at?")
            app.picture("$form-dashboard-dark-large")
            app.dark = false
            go("sessions/s5", "works on both screens")
            app.picture("$form-session-large")
            if (form == "wide") return@run
            onNodeWithContentDescription("Show the list").performClick()
            app.has("Search sessions")
            app.picture("$form-drawer-large", whole = true)
        }
    }
}
