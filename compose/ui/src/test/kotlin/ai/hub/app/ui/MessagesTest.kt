package ai.hub.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer

class MessagesTest {
    @Test
    fun knowsEveryMessageOfTheExamples() {
        for (event in json("app/examples.json").getValue("AppEvent").jsonArray) {
            // Comes only to an interface that asks for it, and these screens do not.
            val agents = event.jsonObject["part"]?.jsonObject?.get("type") == JsonPrimitive("agents")
            if (agents) assertEquals(null, AppState.read(event.toString())) else assertNotNull(AppState.read(event.toString()), event.toString())
        }
        assertEquals(null, AppState.read("""{"type":"later","new":1}"""))
        assertEquals(null, AppState.read("""{"type":"part","module":"later","part":{"type":"list"}}"""))
    }

    /** A field that no message has would stay empty on the screen, and one that may be missing would lose the message. */
    @Test
    fun readsOnlyFieldsOfTheContract() {
        compare(serializer<Shell>().descriptor, "AppEvent", "shell")
        compare(serializer<Result>().descriptor, "AppEvent", "result")
        compare(serializer<ObjectiveList>().descriptor, "DashboardPart", "list")
        compare(serializer<ObjectiveShown>().descriptor, "DashboardPart", "objective")
        compare(serializer<Labels>().descriptor, "SessionsPart", "labels")
        compare(serializer<SessionList>().descriptor, "SessionsPart", "sessions")
        compare(serializer<SessionShown>().descriptor, "SessionsPart", "session")
        compare(serializer<Said>().descriptor, "SessionsPart", "conversation")
        compare(serializer<Dictation>().descriptor, "SessionsPart", "dictation")
        compare(serializer<Draft>().descriptor, "SessionsPart", "draft")
        val outbox = shapes(defined("SessionsPart"), "outbox").single().getValue("properties").jsonObject
        fields(serializer<List<Outgoing>>().descriptor, listOf(outbox.getValue("messages").jsonObject), "messages")
        val connection = shapes(defined("SessionsPart"), "connection").single().getValue("properties").jsonObject
        fields(serializer<Connection>().descriptor, listOf(connection.getValue("status").jsonObject), "status")
    }

    private val contract = json("app/v1.schema.json").getValue("\$defs").jsonObject
    private val sessions = json("v1.schema.json").getValue("\$defs").jsonObject
    private val compared = HashSet<String>()

    private fun defined(name: String) = (contract[name] ?: sessions.getValue(name)).jsonObject

    private fun compare(ours: SerialDescriptor, name: String, type: String) = fields(ours, shapes(defined(name), type), type)

    /** All forms that [schema] allows, or those with this [type]. */
    private fun shapes(schema: JsonObject, type: String? = null): List<JsonObject> {
        schema["\$ref"]?.let { return shapes(defined(it.jsonPrimitive.content.substringAfterLast('/')), type) }
        (schema["anyOf"] ?: schema["oneOf"])?.let { forms -> return forms.jsonArray.flatMap { shapes(it.jsonObject, type) } }
        val own = schema["properties"]?.jsonObject?.get("type")?.jsonObject?.get("const")
        return if (type == null || own == JsonPrimitive(type)) listOf(schema) else emptyList()
    }

    private fun fields(ours: SerialDescriptor, schemas: List<JsonObject>, where: String) {
        val forms = schemas.flatMap { shapes(it) }.filter { it["type"] != JsonPrimitive("null") }
        assertTrue(forms.isNotEmpty(), where)
        when (ours.kind) {
            // Read by its `type` elsewhere, or a value the screens take as it is.
            is PolymorphicKind -> return
            StructureKind.LIST -> fields(ours.getElementDescriptor(0), forms.mapNotNull { it["items"]?.jsonObject }.ifEmpty { return }, "$where[]")
            StructureKind.MAP -> assertTrue(forms.all { "additionalProperties" in it || "propertyNames" in it }, "$where is no map")
            StructureKind.CLASS -> {
                // The kinds of block share one class: a field belongs to some of them, so it has to be optional.
                if (!compared.add("${ours.serialName} $where")) return
                for ((index, name) in ours.elementNames.withIndex()) {
                    val having = forms.filter { name in it.getValue("properties").jsonObject }
                    assertTrue(having.isNotEmpty(), "$where.$name is not in the contract")
                    if (!ours.isElementOptional(index)) for (form in forms) {
                        assertTrue(form["required"]?.jsonArray.orEmpty().any { it.jsonPrimitive.content == name }, "$where.$name can be missing")
                        assertFalse(nullable(form.getValue("properties").jsonObject.getValue(name).jsonObject) && !ours.getElementDescriptor(index).isNullable, "$where.$name can be null")
                    }
                    if (where.count { it == '.' } < 8) fields(ours.getElementDescriptor(index), having.map { it.getValue("properties").jsonObject.getValue(name).jsonObject }, "$where.$name")
                }
            }
            else -> assertTrue(forms.none { it["type"] == JsonPrimitive("object") || it["type"] == JsonPrimitive("array") }, "$where is more than one value")
        }
    }

    private fun nullable(schema: JsonObject): Boolean = when (val type = schema["type"]) {
        is JsonArray -> JsonPrimitive("null") in type
        JsonPrimitive("null") -> true
        else -> schema["anyOf"]?.jsonArray?.any { nullable(it.jsonObject) } == true
    }

    @Test
    fun keepsTheConversationInOrder() {
        fun said(reset: Boolean, vararg seqs: Int, removed: List<Int> = emptyList(), session: String = "a") =
            Said(session, Said.State("live", false), reset, seqs.map { Item(it, "", "agent", "text $it") }, removed)
        fun Talk.seqs() = items.map { it.seq }
        var talk = Talk.next(null, said(false, 3, 4))
        talk = Talk.next(talk, said(false, 5, 2, removed = listOf(4)))
        assertEquals(listOf(2, 3, 5), talk.seqs())
        assertEquals(listOf(7), Talk.next(talk, said(true, 7)).seqs())
        assertEquals(listOf(1), Talk.next(talk, said(false, 1, session = "b")).seqs())
    }

    @Test
    fun answersWithWhatWasChosenOrWritten() {
        val one = Question("one", "?", listOf(Question.Option("A"), Question.Option("B")), multiple = false, freeText = true, optional = false)
        val more = Question("more", "?", listOf(Question.Option("A"), Question.Option("B")), multiple = true, freeText = false, optional = true)
        val questions = listOf(one, more)
        val answers = Answers()
        assertFalse(answers.complete(questions))
        answers.choose(one, "A")
        answers.choose(one, "B")
        answers.choose(more, "B")
        answers.choose(more, "A")
        assertEquals(mapOf("one" to "B", "more" to "A, B"), answers.of(questions))
        answers.write(one, " neither ")
        assertEquals("neither", answers.of(questions)["one"])
        answers.choose(one, "A")
        assertEquals("A", answers.of(questions)["one"])
        answers.choose(one, "A")
        assertFalse(answers.complete(questions))
    }

    @Test
    fun writesAPathAsTheContractAsks() = assertEquals("sessions/a%2Fb%20%D0%BB~1", sessionPath("a/b л~1"))

    @Test
    fun saysTheDayOfWhatIsNotFromToday() {
        val now = Instant.parse("2027-01-04T09:00:00Z")
        assertFalse("2027" in time("2027-01-04T08:00:00Z", ZoneOffset.UTC, now))
        assertTrue("2027" in time("2027-01-03T08:00:00Z", ZoneOffset.UTC, now))
        assertEquals("later", time("later", ZoneOffset.UTC, now))
    }

    @Test
    fun showsHowFarSomethingIsScrolledToTheSide() {
        assertEquals(null, thumb(0, 0, 300f))
        assertEquals(0f to 225f, thumb(0, 100, 300f))
        // At the end it touches the edge.
        assertEquals(75f to 225f, thumb(100, 100, 300f))
    }

    /** 4.5 to 1, as WCAG asks of text, and 3 to 1 for what else has to be seen. */
    @Test
    fun textStandsOutFromWhatIsBehindIt() {
        for ((name, colours) in mapOf("light" to Light, "dark" to Dark)) {
            for (tone in Tone.entries) tone.paint(colours).let { readable("$name $tone", it.text, it.back) }
            for (back in listOf(colours.background, colours.surface, colours.surfaceContainer, colours.surfaceContainerHigh, colours.secondaryContainer, Tone.YOU.paint(colours).back)) {
                readable("$name text", colours.onSurface, back)
                readable("$name quiet", colours.onSurfaceVariant, back)
                readable("$name link", colours.primary, back)
                for (tone in Tone.entries) seen("$name $tone mark", tone.paint(colours).mark, back)
                seen("$name edge of a field or a button", colours.outline, back)
                for (tone in listOf(Tone.YOU, Tone.WRONG, Tone.WAIT)) readable("$name $tone word", tone.paint(colours).text, back)
            }
            readable("$name button", colours.onPrimary, colours.primary)
            readable("$name mine", colours.onPrimaryContainer, colours.primaryContainer)
            readable("$name error", colours.onErrorContainer, colours.errorContainer)
        }
    }

    private fun readable(what: String, text: Color, back: Color) = stands(what, text, back, 4.5f)

    private fun seen(what: String, mark: Color, back: Color) = stands(what, mark, back, 3f)

    private fun stands(what: String, front: Color, back: Color, least: Float) {
        val (low, high) = listOf(front.luminance(), back.luminance()).sorted()
        val contrast = (high + 0.05f) / (low + 0.05f)
        assertTrue(contrast >= least, "$what: $contrast")
    }

    private fun json(name: String) = Json.parseToJsonElement(File("../../session-core/contract/$name").readText()).jsonObject
}
