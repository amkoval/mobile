package ai.hub.phone.sessions

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Holds the Kotlin types against the written schema of the core. */
class ContractTest {
    @Test
    fun kotlinTypesMatchTheSchema() {
        val definitions = Json.parseToJsonElement(File("../../session-core/contract/v$CONTRACT.schema.json").readText()).jsonObject.getValue("\$defs").jsonObject
        val comparison = SchemaComparison(definitions)
        comparison.compare(definitions.getValue("Command").jsonObject, Command.serializer().descriptor, "Command")
        comparison.compare(definitions.getValue("Event").jsonObject, Event.serializer().descriptor, "Event")
        assertEquals(emptyList(), comparison.differences)
        assertEquals(definitions.keys - setOf("Command", "Event"), comparison.seen)
    }
}
