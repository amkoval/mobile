package ai.hub.phone.app

import ai.hub.phone.sessions.SchemaComparison
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** Holds the host's types against the written schema of the app core, and against its examples. */
class AppContractTest {
    private val folder = File("../../session-core/contract")
    private fun definitions(name: String) = Json.parseToJsonElement(File(folder, name).readText()).jsonObject.getValue("\$defs").jsonObject

    @Test
    fun kotlinTypesMatchTheSchema() {
        val app = definitions("app/v$APP_CONTRACT.schema.json")
        val comparison = SchemaComparison(definitions("v1.schema.json") + app)
        comparison.compare(app.getValue("HostCommand").jsonObject, HostCommand.serializer().descriptor, "HostCommand")
        comparison.compare(app.getValue("HostEvent").jsonObject, HostEvent.serializer().descriptor, "HostEvent")
        comparison.compare(app.getValue("InterfaceChoice").jsonObject, InterfaceChoice.serializer().descriptor, "InterfaceChoice")
        // The host passes the results of an interface on, and needs none of what only those carry.
        val left = setOf("HostEvent result: the schema has", "HostEvent result.problem.code: the schema has")
        assertEquals(emptyList(), comparison.differences.filter { found -> left.none(found::startsWith) })
        assertTrue(comparison.seen.containsAll(listOf("Ask", "Permission", "PermissionRequest")), comparison.seen.toString())
    }

    @Test
    fun readsTheExamples() {
        val examples = Json.parseToJsonElement(File(folder, "app/examples.json").readText()).jsonObject
        for (one in examples.getValue("HostEvent").jsonArray) {
            val event = AppWire.decodeFromJsonElement(HostEvent.serializer(), one)
            assertTrue(event != HostEvent.Unknown && (event as? HostEvent.Asked)?.ask != Ask.Unknown, one.toString())
        }
        for (one in examples.getValue("HostCommand").jsonArray) {
            assertEquals(one, AppWire.encodeToJsonElement(HostCommand.serializer(), AppWire.decodeFromJsonElement(HostCommand.serializer(), one)))
        }
    }
}
