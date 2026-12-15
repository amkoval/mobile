package ai.hub.phone.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ContactMatchTest {
    private val device = FakeDevice().apply {
        contactList = listOf(
            Contact("Olena Shevchenko", "+380501110001", label = "mobile", id = "1"),
            Contact("Olena Shevchenko", "+380441110002", label = "work", id = "1"),
            Contact("Taras Bondar", "+380441110003", label = "home", primary = true, id = "2"),
            Contact("Taras Bondar", "+380501110004", label = "mobile", id = "2"),
            Contact("Ihor Melnyk", "+380501110005", id = "3"),
            Contact("Ihor Melnyk", "+380501110006", id = "3"),
            Contact("Андрій Коваль", "+380501110007", label = "mobile", id = "4"),
            Contact("Serhii Lysenko", "+380501110008", id = "5"),
            Contact("Oleksandr Petrenko", "+380501110009", id = "6", nicknames = listOf("Sasha")),
            Contact("Юлія", "+380501110010", id = "7"),
        )
    }
    private val actions = Actions(device, confirmMs = 2_000, sleep = {})
    private fun args(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })
    private fun names(query: String) = ContactMatch.find(device.contactList, query).map { it.name }.distinct()

    @Test fun mobileWinsWhenThereIsNoPrimary() {
        val out = actions.run("phone_call", args("contact" to "Olena"))
        assertTrue(out.ok, out.text)
        assertEquals("Calling Olena Shevchenko, mobile (+380501110001).", out.text)
        assertEquals(listOf("call +380501110001"), device.did)
    }

    @Test fun primaryNumberWins() {
        assertTrue(actions.run("phone_call", args("contact" to "taras")).ok)
        assertEquals(listOf("call +380441110003"), device.did)
    }

    @Test fun twoUnlabelledNumbersAskAndDialNothing() {
        val out = actions.run("phone_call", args("contact" to "Ihor"))
        assertFalse(out.ok)
        assertTrue(out.text.contains("+380501110005") && out.text.contains("+380501110006"), out.text)
        assertTrue(out.text.contains("Nothing was dialed"), out.text)
        assertTrue(device.did.isEmpty())
    }

    @Test fun latinAndCyrillicSpellingsMatch() {
        assertEquals(listOf("Андрій Коваль"), names("Andrii"))
        assertEquals(listOf("Андрій Коваль"), names("Andriy Koval"))
        assertEquals(listOf("Serhii Lysenko"), names("Сергій"))
        assertEquals(listOf("Юлія"), names("Yulia"))
        assertEquals(listOf("Юлія"), names("Julia"))
    }

    @Test fun oneWrongLetterStillMatches() {
        assertEquals(listOf("Serhii Lysenko"), names("Sergey"))
        assertEquals(listOf("Olena Shevchenko"), names("Olna"))
        assertEquals(listOf("Taras Bondar"), names("Taras Bandar"))
    }

    @Test fun nicknamesMatch() {
        assertEquals(listOf("Oleksandr Petrenko"), names("Sasha"))
        assertTrue(names("Zed").isEmpty())
        assertTrue(names("Iv").isEmpty())
    }

    @Test fun contactsListsNumbersWithLabelsWithoutDialing() {
        val out = actions.run("phone_contacts", args("query" to "olena"))
        assertTrue(out.ok, out.text)
        assertEquals("Found Olena Shevchenko, mobile: +380501110001.", out.text)
        val data = out.data!!
        assertEquals(2, (data["matches"] as JsonArray).size)
        assertEquals("mobile", data["pick"]!!.jsonObject["label"]!!.jsonPrimitive.content)
        assertTrue(device.did.isEmpty())

        val both = actions.run("phone_contacts", args("query" to "Ihor")).data!!
        assertEquals(JsonNull, both["pick"])
        assertFalse(actions.run("phone_contacts", args()).ok)
    }
}
