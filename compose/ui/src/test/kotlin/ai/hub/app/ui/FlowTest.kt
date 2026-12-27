package ai.hub.app.ui

import ai.hub.phone.link.AppLink
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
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
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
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
    private val state = AppState(link)

    @Test
    fun followsTheFlowOfTheContract() = runComposeUiTest {
        setContent { AiHubTheme(dark = false) { App(state) {} } }
        val steps = listOf<ComposeUiTest.() -> Unit>(
            {},
            { onNodeWithText("Waiting on you (1)").performClick() },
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
        onNodeWithText("Waiting on you (1)").performClick()
        waitForIdle()
        assertEquals(listOf("you", null), asked())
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
        // Sending clears it by the word of the core, not before.
        onNodeWithContentDescription("Send now").performClick()
        waitForIdle()
        assertEquals("Written elsewhere", said.last().getValue("action").jsonObject.word("text"))
        onNode(hasText("Written elsewhere")).assertExists()
        draft("")
        onNode(hasText("Written elsewhere")).assertDoesNotExist()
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
