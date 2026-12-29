package ai.hub.app.ui

import ai.hub.phone.link.AppLink
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Plays the recorded flow of the contract: the user clicks, the screens say what the flow says, and draw what the core answers. */
@OptIn(ExperimentalTestApi::class)
class FlowTest {
    private val said = CopyOnWriteArrayList<JsonObject>()
    private var ear: ((String) -> Unit)? = null
    private val link = object : AppLink {
        override fun say(text: String) {
            said += Json.parseToJsonElement(text).jsonObject
        }

        override fun listen(ear: (String) -> Unit): AutoCloseable {
            this@FlowTest.ear = ear
            return AutoCloseable { this@FlowTest.ear = null }
        }
    }
    private val state = AppState(link, canDictate = true)

    @Test
    fun followsTheFlowOfTheContract() = runComposeUiTest {
        setContent { AiHubTheme(dark = false) { App(state) {} } }
        val steps = listOf<ComposeUiTest.() -> Unit>(
            {},
            { onNode(hasText("Waiting for you") and hasClickAction()).performClick() },
            { onNode(hasText("Website") and hasClickAction()).performClick() },
            { onNode(hasText("Build the pages") and hasText("Running") and hasClickAction()).performClick() },
            { onNodeWithContentDescription("Back").performClick() },
            { onNodeWithContentDescription("Back").performClick() },
        ).iterator()
        var id = ""
        for (step in Json.parseToJsonElement(File("../../session-core/contract/app/flow.json").readText()).jsonArray.map { it.jsonObject }) {
            val message = step.getValue("message").jsonObject
            when (step.getValue("from").jsonPrimitive.content) {
                "interface" -> {
                    waitForIdle()
                    val before = if (message.word("do") == "attach") 0 else said.size
                    steps.next()()
                    waitUntil(message.toString(), 5_000) { said.size > before }
                    id = said[before].word("id")
                    assertEquals(message - "id", said[before] - "id")
                    assertEquals(before + 1, said.size)
                }
                "core" -> hear(if (message.word("type") == "result") JsonObject(message + ("id" to Json.parseToJsonElement("\"$id\""))) else message)
            }
        }
        waitForIdle()
        assertEquals(false, steps.hasNext())
        assertEquals(null, state.notice)
        onNode(hasText("Website") and hasClickAction()).assertExists()
    }

    @Test
    fun filtersWithAMenuAndTheKeyboard() = runComposeUiTest {
        setContent { AiHubTheme(dark = false) { App(state) {} } }
        val messages = Json.parseToJsonElement(File("../../session-core/contract/app/flow.json").readText()).jsonArray.map { it.jsonObject }
            .filter { it.getValue("from").jsonPrimitive.content == "core" }.map { it.getValue("message").jsonObject }
        hear(messages.first { it.word("type") == "shell" })
        val list = messages.first { it["part"]?.jsonObject?.word("type") == "list" && it.getValue("part").jsonObject.word("current") == "true" }
        fun hearFilter(who: String?, about: String?) {
            fun quoted(code: String?) = code?.let { "\"$it\"" }
            hear(JsonObject(list + ("part" to JsonObject(list.getValue("part").jsonObject + ("filter" to Json.parseToJsonElement("""{"who":${quoted(who)},"state":${quoted(about)}}"""))))))
        }
        fun asked() = said.last().getValue("action").jsonObject.let { action -> listOf("who", "state").map { action.getValue(it).jsonPrimitive.contentOrNull } }
        fun press(key: Key) = onAllNodes(isRoot()).onLast().performKeyInput { pressKey(key) }
        hearFilter(null, null)
        onNodeWithContentDescription("Clear the filter").assertDoesNotExist()

        onNodeWithContentDescription("Filter").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)).requestFocus()
        press(Key.Enter)
        waitForIdle()
        onNodeWithText("State").assertExists()
        press(Key.DirectionDown)
        press(Key.Enter)
        waitForIdle()
        assertEquals(listOf("agent", null), asked())
        hearFilter("agent", null)
        onNode(hasText("Agent working", substring = true) and hasStateDescription("On")).assertExists()
        // Escape reaches it only through a real window.
        onAllNodes(isRoot()).onFirst().performMouseInput { click(Offset(1f, 1f)) }
        waitForIdle()
        onNodeWithText("State").assertDoesNotExist()

        // The name says what is on, also to a screen reader.
        onNodeWithContentDescription("Filter: Agent working").assert(hasText("Agent working"))
        // Two do not fit beside the other chip.
        val state = list.getValue("part").jsonObject.getValue("choices").jsonObject.getValue("state").jsonArray.map { it.jsonObject }.first { it.word("count") != "0" }
        hearFilter("agent", state.word("code"))
        onNodeWithContentDescription("Filter: Agent working, ${state.word("label")}").assert(hasText("Filter (2)"))
        hearFilter("agent", null)
        onNodeWithContentDescription("Clear the filter").performClick()
        waitForIdle()
        assertEquals(listOf(null, null), asked())
        // Together with what is one tap away.
        onNode(hasText("Waiting for you") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(listOf("you", null), asked())
    }

    @Test
    fun largeTextLeavesTheTitleWholeOnAPhone() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                AiHubTheme(dark = false) {
                    Box(Modifier.width(412.dp)) {
                        Head("Phone app: larger text", {}, { Act(Icons.less, "List") {} }, narrow = true) {
                            Act(Icons.text, "Size") {}
                            Act(Icons.stop, "Stop") {}
                        }
                    }
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        onNodeWithText("Phone app: larger text").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(false, layouts.single().hasVisualOverflow)
    }

    @Test
    fun doesNotTakeBackWhatIsBeingTyped() = runComposeUiTest {
        setContent { AiHubTheme(dark = false) { App(state) {} } }
        for (step in Json.parseToJsonElement(File("../../session-core/contract/app/flow.json").readText()).jsonArray.map { it.jsonObject }) {
            val message = step.getValue("message").jsonObject
            if (step.getValue("from").jsonPrimitive.content == "core") hear(message)
            if (message.word("id") == "i6" && message.word("type") == "result") break
        }
        val field = hasText("Message")
        onNode(field).performTextInput("Hello")
        waitForIdle()
        fun draft(text: String) = hear(Json.parseToJsonElement("""{"type":"part","module":"sessions","part":{"type":"draft","session":"a","text":"$text"}}""").jsonObject)
        // From before the core heard of "Hello".
        draft("Hel")
        onNode(hasText("Hello")).assertExists()
        for (each in said.filter { it["action"]?.jsonObject?.word("do") == "draft" }) hear(Json.parseToJsonElement("""{"type":"result","id":"${each.word("id")}","ok":true}""").jsonObject)
        draft("Written elsewhere")
        onNode(hasText("Written elsewhere")).assertExists()
        onNodeWithContentDescription("Send now").performClick()
        waitForIdle()
        assertEquals("Written elsewhere", said.last().getValue("action").jsonObject.word("text"))
        onNode(hasText("Written elsewhere")).assertDoesNotExist()
    }

    @Test
    fun clearsTheFieldAfterEachMessage() = runComposeUiTest {
        openSession()
        for (text in listOf("Hello", "Hello again")) {
            onNode(field).performTextInput(text)
            onNodeWithContentDescription("Send now").performClick()
            waitForIdle()
            hearDraft("")
            finish("draft", "send")
            assertEquals("", written())
        }
        assertEquals(listOf("Hello", "Hello again"), sent())
    }

    @Test
    fun keepsADraftWhileAnotherModuleIsOpen() = runComposeUiTest {
        openSession()
        val messages = Json.parseToJsonElement(File("../../session-core/contract/app/flow.json").readText()).jsonArray.map { it.jsonObject.getValue("message").jsonObject }
        val here = messages.last { it.word("type") == "shell" && it.word("path") == "sessions/a" }
        val away = messages.last { it.word("type") == "shell" && it.word("path") == "dashboard" }
        onNode(field).performTextInput("Unfinished")
        // Right after the last key: the core has not answered yet.
        hear(away)
        onNode(field).assertDoesNotExist()
        hear(here)
        assertEquals("Unfinished", written())
        finish("draft")
        hear(away)
        // The session stayed open in the core, so it does not say the draft again.
        hear(here)
        assertEquals("Unfinished", written())
    }

    @Test
    fun sendsOnceWithEnterAndAddsALineWithShift() = runComposeUiTest {
        openSession()
        fun press(key: Key = Key.Enter, times: Int = 1, shift: Boolean = false) = onNode(field).performKeyInput { repeat(times) { if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key) } }
        onNode(field).requestFocus()
        press(Key.Enter)
        onNode(field).performTextInput(" \n ")
        press(Key.Enter)
        assertEquals(emptyList(), sent())
        assertEquals(" \n ", written())

        onNode(field).performTextReplacement("onetwo")
        onNode(field).performTextInputSelection(TextRange(3))
        press(shift = true)
        onNode(field).performTextInput("and\npasted ")
        assertEquals(emptyList(), sent())
        press(times = 2)
        assertEquals(listOf("one\nand\npasted two"), sent())
        assertEquals("", written())

        // The first one is not taken yet.
        onNode(field).performTextInput("next")
        press(Key.Enter)
        assertEquals("next", written())
        hearDraft("")
        assertEquals("next", written())
        finish("send", "draft")
        press(Key.NumPadEnter)
        assertEquals(listOf("one\nand\npasted two", "next"), sent())
    }

    @Test
    fun leavesAnEnterToTheInputMethod() = runComposeUiTest {
        var enter by mutableStateOf<((KeyEvent, Boolean) -> Enter)?>(null)
        openSession { content -> enter?.let { CompositionLocalProvider(LocalEnter provides it, content) } ?: content() }
        onNode(field).requestFocus()
        fun press() = onNode(field).performKeyInput { pressKey(Key.Enter) }
        runOnUiThread { state.type("a", TextFieldValue("かな", TextRange(2), TextRange(0, 2))) }
        press()
        assertEquals("かな", written())
        // As from an on-screen keyboard.
        runOnUiThread { state.type("a", TextFieldValue("line", TextRange(4))) }
        waitForIdle()
        enter = { _, _ -> Enter.FIELD }
        waitForIdle()
        onNode(field).requestFocus()
        press()
        assertEquals("line\n", written())
        assertEquals(emptyList(), sent())
    }

    @Test
    fun bringsBackWhatWasNotSent() = runComposeUiTest {
        openSession()
        onNode(field).performTextInput("Hello")
        onNodeWithContentDescription("Send now").performClick()
        onNode(field).performTextInput("typed since")
        finish("draft")
        hear(Json.parseToJsonElement("""{"type":"result","id":"${actions("send").last().word("id")}","ok":false,"problem":{"code":"failed","label":"This does not work now."}}""").jsonObject)
        assertEquals("Hello\ntyped since", written())
        assertEquals("Hello\ntyped since", actions("draft").last().getValue("action").jsonObject.word("text"))
        onNodeWithText("This does not work now.").assertExists()

        // Unchanged, it keeps its id, by which the computer knows it if it did arrive.
        onNode(field).performTextReplacement("Hello")
        onNodeWithContentDescription("Send now").performClick()
        waitForIdle()
        assertEquals(1, actions("send").map { it.getValue("action").jsonObject.word("message") }.distinct().size)
        assertEquals(listOf("Hello", "Hello"), sent())
    }

    @Test
    fun keepsTheDraftsOfTwoSessionsApart() = runComposeUiTest {
        openSession()
        onNode(field).performTextInput("For a")
        // While the last key is on its way.
        hear(Json.parseToJsonElement("""{"type":"part","module":"sessions","part":{"type":"draft","session":"b","text":"For b"}}""").jsonObject)
        assertEquals("For a", written())
        assertEquals("For b", state.field("b").text)
        // What the core says on opening it can be older than the last key.
        hearDraft("")
        assertEquals("For a", written())
    }

    @Test
    fun writesWhatWasSaidIntoTheFieldWhereItWasStarted() = runComposeUiTest {
        openSession()
        val messages = Json.parseToJsonElement(File("../../session-core/contract/app/flow.json").readText()).jsonArray.map { it.jsonObject.getValue("message").jsonObject }
        val here = messages.last { it.word("type") == "shell" && it.word("path") == "sessions/a" }
        val away = messages.last { it.word("type") == "shell" && it.word("path") == "dashboard" }
        fun part(what: String, text: String = "") =
            hear(Json.parseToJsonElement("""{"type":"part","module":"sessions","part":{"type":"dictation","session":"a","state":"$what","text":"$text"}}""").jsonObject)
        fun result(fields: String) = hear(Json.parseToJsonElement("""{"type":"result","id":"${actions("dictate").last().word("id")}",$fields}""").jsonObject)
        onNode(field).performTextInput("Look at links.")
        onNode(field).performTextInputSelection(TextRange(8))

        onNodeWithContentDescription("Dictate").performClick()
        waitForIdle()
        onNodeWithText("Do not speak yet", substring = true).assertExists()
        part("listening", "the old")
        onNodeWithText("The microphone is on.", substring = true).assertExists()
        onNodeWithContentDescription("Stop dictating and write").assertExists()
        hear(away)
        // It is seen everywhere, and typing goes on.
        onNodeWithText("the old").assertExists()
        onNodeWithText("Stop and write").performClick()
        waitForIdle()
        assertEquals(1, actions("dictated").size)
        part("writing", "the old")
        onNodeWithText("The microphone is off.", substring = true).assertExists()
        part("off")
        result(""""ok":true,"text":"the old"""")
        onNodeWithText("The microphone is", substring = true).assertDoesNotExist()
        hear(here)
        assertEquals("Look at the old links.", written())
        assertEquals("Look at the old links.", actions("draft").last().getValue("action").jsonObject.word("text"))

        onNodeWithContentDescription("Dictate").performClick()
        part("listening")
        onNodeWithText("Discard").performClick()
        waitForIdle()
        assertEquals(1, actions("undictate").size)
        result(""""ok":true,"text":""""")
        assertEquals("Look at the old links.", written())

        onNodeWithContentDescription("Dictate").performClick()
        result(""""ok":false,"problem":{"code":"no_sound","label":"The microphone gives no sound."}""")
        onNodeWithText("The microphone gives no sound.").assertExists()
        // The next one starts without the old problem.
        onNodeWithContentDescription("Dictate").performClick()
        waitForIdle()
        onNodeWithText("The microphone gives no sound.").assertDoesNotExist()
        result(""""ok":true,"text":""""")
        onNodeWithContentDescription("Dictate").assertExists()
        assertEquals(emptyList(), sent())
        assertEquals(emptyList(), actions("reply") + actions("deny") + actions("review"))
    }

    @Test
    fun opensAndClosesTheListWithTheKeyboard() = runComposeUiTest {
        val look = Look()
        openSession(look)
        val before = onNode(field).fetchSemanticsNode().size.width
        fun ctrlB() = onNode(field).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.B) } }
        onNode(field).requestFocus()
        ctrlB()
        onNodeWithContentDescription("Hide the list").assertDoesNotExist()
        assertEquals(false, look.listOpen)
        // The conversation takes the room, up to the width that can be read well.
        assertTrue(onNode(field).fetchSemanticsNode().size.width > before + 150)
        onNodeWithContentDescription("Show the list").performClick()
        onNodeWithContentDescription("Hide the list").performClick()
        // The button is gone, but not the place of the keyboard.
        onNodeWithContentDescription("Show the list").assertIsFocused()
        ctrlB()
        onNodeWithContentDescription("Hide the list").assertExists()
        assertEquals(before, onNode(field).fetchSemanticsNode().size.width)
    }

    @Test
    fun changesTheWidthOfTheListWithTheKeyboardAndByDragging() = runComposeUiTest {
        var saved = 0
        val look = Look { saved++ }
        openSession(look)
        val edge = onNodeWithContentDescription("Width of the list")
        edge.requestFocus()
        edge.performKeyInput { pressKey(Key.DirectionLeft) }
        assertEquals(360 to 1, look.listWidth to saved)
        edge.performKeyInput { pressKey(Key.MoveHome) }
        assertEquals(260, look.listWidth)
        edge.performKeyInput { pressKey(Key.DirectionLeft); pressKey(Key.DirectionRight) }
        assertEquals(280, look.listWidth)
        saved = 0
        edge.performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(Offset(10f, 0f)) }
        }
        waitForIdle()
        assertTrue(look.listWidth in 360..380, "${look.listWidth}")
        assertEquals(0, saved)
        edge.performMouseInput { release() }
        waitForIdle()
        assertEquals(1, saved)
        // The conversation keeps its room.
        edge.performKeyInput { pressKey(Key.MoveEnd) }
        assertEquals(504, look.listWidth)
    }

    @Test
    fun changesOnlyTheTextOfTheChat() = runComposeUiTest {
        val look = Look()
        openSession(look)
        fun height(of: SemanticsMatcher) = onNode(of).fetchSemanticsNode().size.height
        val title = hasText("Sessions") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        val before = height(field) to height(title)
        onNodeWithContentDescription("Chat text size").performClick()
        repeat(5) { onNodeWithContentDescription("Larger chat text").performClick() }
        onNodeWithText("150 %").assertExists()
        assertTrue(height(field) > before.first)
        assertEquals(before.second, height(title))
        onNodeWithText("Same as the app").performClick()
        onNodeWithText("100 %").assertExists()
        assertEquals(before.first, height(field))
        onAllNodes(isRoot()).onFirst().performMouseInput { click(Offset(1f, 1f)) }
        onNode(field).requestFocus()
        onNode(field).performKeyInput { withKeyDown(Key.CtrlLeft) { withKeyDown(Key.ShiftLeft) { pressKey(Key.Period); pressKey(Key.Period); pressKey(Key.Comma) } } }
        assertEquals(110, look.chatText)
        assertEquals("", written())
    }

    @Test
    fun foldsTheStepsAndStillTellsWhatFailed() = runComposeUiTest {
        openSession()
        fun hearItems(vararg items: String) = hear(Json.parseToJsonElement(
            """{"type":"part","module":"sessions","part":{"type":"conversation","session":"a","reset":false,"removed":[],"state":{"sync":"live","older":false},"items":[${items.joinToString(",")}]}}""",
        ).jsonObject)
        fun step(seq: Int, text: String, status: String) = """{"seq":$seq,"at":"2027-01-04T08:00:00.000Z","turn":"t","kind":"tool","text":"$text","tool":{"name":"Bash","status":"$status"}}"""
        hearItems(
            """{"seq":3,"at":"2027-01-04T08:00:00.000Z","turn":"t","kind":"thinking","text":"First I look."}""",
            step(4, "npm test", "failed"), step(5, "ls -la", "completed"),
            """{"seq":6,"at":"2027-01-04T08:00:00.000Z","turn":"t","kind":"agent","text":"Read them."}""",
            step(7, "npm run build ".repeat(40), "running"),
        )
        val line = hasText("2 steps: ls -la") and hasClickAction()
        onNode(line and hasText("1 failed", substring = true) and hasStateDescription("Folded")).assertIsDisplayed()
        onNodeWithText("npm test").assertDoesNotExist()
        // A long command does not push away what it does.
        onNodeWithText("Running", substring = true, useUnmergedTree = true).assertIsDisplayed()

        onNode(line).requestFocus()
        onNode(line).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        // It stays in view, with the steps under it.
        onNode(line and hasStateDescription("Unfolded")).assertIsDisplayed()
        onNodeWithText("First I look.").assertIsDisplayed()
        onNode(hasText("npm test") and hasText("Failed")).assertIsDisplayed()
        onNode(line).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNode(line and hasStateDescription("Folded")).assertIsDisplayed()
        onNodeWithText("npm test").assertDoesNotExist()
    }

    /** The window lays out what it draws for the first time while it measures, where the list must not lay out itself. */
    @Test
    fun drawsAConversationThatIsThereAtOnceAndStaysAtItsEnd() = runComposeUiTest {
        var shown by mutableStateOf(true)
        openSession { if (shown) it() }
        onNodeWithText("Done.").assertIsDisplayed()
        runOnUiThread { shown = false }
        waitForIdle()
        onNodeWithText("Done.").assertDoesNotExist()
        runOnUiThread { shown = true }
        waitForIdle()
        onNodeWithText("Done.").assertIsDisplayed()

        val more = (3..40).joinToString(",") { """{"seq":$it,"at":"2027-01-04T08:00:00.000Z","turn":"t","kind":"agent","text":"Line $it."}""" }
        hear(Json.parseToJsonElement("""{"type":"part","module":"sessions","part":{"type":"conversation","session":"a","reset":false,"removed":[],"state":{"sync":"live","older":false},"items":[$more]}}""").jsonObject)
        onNodeWithText("Line 40.").assertIsDisplayed()
    }

    @Test
    fun tellsInWordsWhatEachSessionWaitsFor() = runComposeUiTest {
        openSession()
        fun row(id: String, state: String, requests: String = "") = """{"id":"$id","title":"Session $id","provider":"claude","state":"$state","busy":false,"modes":[],"waiting":${state == "needs_input"},"labels":["home"],"coordinator":false,"requests":[$requests],"activeAt":"2027-01-04T08:00:00.000Z","children":[],"draft":false}"""
        fun request(kind: String, questions: String = "") = """{"id":"r","kind":"$kind","title":"Bash","body":"","questions":[$questions],"route":"here"}"""
        val question = """{"key":"q","text":"Which?","options":[{"label":"One","description":"The first."},{"label":"Two"}],"multiple":false,"freeText":true,"optional":false}"""
        val rows = listOf(row("a", "needs_input", request("question", question)), row("b", "needs_input", request("tool")), row("c", "failed"))
        fun hearList(folded: Boolean) = hear(Json.parseToJsonElement(
            """{"type":"part","module":"sessions","part":{"type":"sessions","current":true,"view":{"options":{},"rows":[${rows.joinToString(",")}],"total":3,"groups":[{"key":"home","kind":"label","title":"home","sessions":["a","b","c"],"waiting":2,"folded":$folded}]}}}""",
        ).jsonObject)
        hearList(folded = false)
        fun session(id: String, about: String) = onNode(hasText("Session $id") and hasText(about, substring = true) and hasClickAction())
        session("a", "Question").assertIsSelected()
        session("b", "Permission").assertIsNotSelected()
        session("c", "Failed").assertIsNotSelected()
        // Closed, the heading says that some wait.
        hearList(folded = true)
        onNode(hasText("home") and hasText("3 sessions") and hasText("2 waiting") and hasStateDescription("Closed")).assertExists()

        hear(Json.parseToJsonElement("""{"type":"part","module":"sessions","part":{"type":"session","session":"a","row":${rows[0]}}}""").jsonObject)
        val option = hasText("One") and hasText("The first.")
        onNode(option).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).assertIsOff().requestFocus()
        onNode(option).performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        onNode(option).assertIsOn()
        onNodeWithText("Reply").performClick()
        assertEquals("One", actions("reply").single().getValue("action").jsonObject.getValue("answers").jsonObject.word("q"))
    }

    @Test
    fun startsWithWhatWaitsAndReadsTheNumberAgain() = runComposeUiTest {
        openSession()
        fun row(id: String, state: String, requests: String = "") = """{"id":"$id","title":"Session $id","provider":"claude","state":"$state","busy":false,"modes":[],"waiting":${state == "needs_input"},"labels":[],"coordinator":false,"requests":[$requests],"activeAt":"2027-01-04T08:00:00.000Z","children":[],"draft":false}"""
        fun hearList(vararg rows: String) = hear(Json.parseToJsonElement(
            """{"type":"part","module":"sessions","part":{"type":"sessions","current":true,"view":{"options":{},"rows":[${rows.joinToString(",")}],"total":${rows.size},"groups":[]}}}""",
        ).jsonObject)
        hearList(row("a", "needs_input", """{"id":"r","kind":"tool","title":"Run a command","body":"","questions":[],"route":"here"}"""), row("b", "failed"), row("c", "done"))
        hear(Json.parseToJsonElement("""{"type":"shell","modules":[{"id":"dashboard","title":"Dashboard","icon":"dashboard"},{"id":"sessions","title":"Sessions","icon":"chat"}],"module":"sessions","path":"sessions","route":"sessions","params":{},"back":false}""").jsonObject)
        onNodeWithText("1 session waits for you").assertIsDisplayed()
        onNodeWithText("No session is working. 1 failed. Everything else is done.").assertIsDisplayed()
        onNode(hasText("Session b") and hasText("Failed") and hasClickAction()).assertExists()
        onNodeWithContentDescription("Dashboard, 5 things wait for you").assertExists()
        mainClock.advanceTimeBy(4_000)
        waitForIdle()
        val before = actions("reload").size

        // Answered: the number at the dashboard is no longer sure.
        hearList(row("a", "running"), row("b", "failed"), row("c", "done"))
        onNodeWithText("No session waits for you").assertIsDisplayed()
        mainClock.advanceTimeBy(4_000)
        waitForIdle()
        assertEquals(before + 1, actions("reload").size)
        onNode(hasText("Session a") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals("sessions/a", said.last().word("path"))
    }

    private val field = hasText("Message") and hasSetTextAction()

    private fun ComposeUiTest.written() = onNode(field).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    /** The session "a" of the flow, whose saved draft is empty. */
    private fun ComposeUiTest.openSession(look: Look = Look(), around: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
        setContent { AiHubTheme(dark = false) { around { App(state, look) {} } } }
        for (step in Json.parseToJsonElement(File("../../session-core/contract/app/flow.json").readText()).jsonArray.map { it.jsonObject }) {
            val message = step.getValue("message").jsonObject
            if (step.getValue("from").jsonPrimitive.content == "core") hear(message)
            if (message.word("id") == "i6" && message.word("type") == "result") break
        }
    }

    private fun actions(what: String) = said.filter { it["action"]?.jsonObject?.word("do") == what }

    private fun sent() = actions("send").map { it.getValue("action").jsonObject.word("text") }

    private fun ComposeUiTest.hearDraft(text: String) = hear(Json.parseToJsonElement("""{"type":"part","module":"sessions","part":{"type":"draft","session":"a","text":"$text"}}""").jsonObject)

    /** The core has done these actions. */
    private fun ComposeUiTest.finish(vararg what: String) {
        for (each in what.flatMap(::actions)) hear(Json.parseToJsonElement("""{"type":"result","id":"${each.word("id")}","ok":true}""").jsonObject)
    }

    private fun ComposeUiTest.hear(message: JsonObject) {
        waitUntil("the screens listen", 5_000) { ear != null }
        ear!!(message.toString())
        // Read off the main thread, so idle alone does not tell.
        Thread.sleep(30)
        waitForIdle()
    }

    private fun JsonObject.word(name: String) = get(name)?.jsonPrimitive?.content.orEmpty()
}
