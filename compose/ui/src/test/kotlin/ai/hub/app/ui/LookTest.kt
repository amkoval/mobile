package ai.hub.app.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LookTest {
    @Test
    fun isTheSameAfterARestart() {
        var saved: String? = null
        Look { saved = it }.apply {
            widen(500)
            assertEquals(null, saved, "a drag is kept when it ends")
            keep()
            openList(false)
            chatText(140)
        }
        val again = Look(saved)
        assertEquals(listOf<Any>(500, false, 140), listOf(again.listWidth, again.listOpen, again.chatText))
    }

    @Test
    fun startsWithoutWhatItCannotRead() {
        for (kept in listOf(null, "", "{", """{"listWidth":"wide"}""")) Look(kept).let { assertEquals(listOf<Any>(380, true, 100), listOf(it.listWidth, it.listOpen, it.chatText), "$kept") }
        // What a later build adds does not cost the rest.
        assertEquals(false, Look("""{"listOpen":false,"later":1}""").listOpen)
        assertEquals(250, Look("""{"chatText":9000}""").chatText)
    }

    @Test
    fun theChatTextFollowsTheAppUntilItHasItsOwnSize() {
        val look = Look()
        look.appText = 1.5f
        assertEquals(150 to 1f, look.chatText to look.chatScale)
        look.chatText(120)
        for (app in listOf(1f, 1.5f, 2f)) {
            look.appText = app
            assertEquals(1.2f, look.chatScale * app, 0.001f)
        }
        look.chatText(null)
        assertEquals(200 to 1f, look.chatText to look.chatScale)
        look.chatText(1000)
        assertEquals(250, look.chatText)
    }

    @Test
    fun theListLeavesRoomForTheConversation() {
        assertEquals(260.dp..380.dp, listLimits(820.dp, 1f, beside = true))
        assertEquals(260.dp..640.dp, listLimits(2000.dp, 1f, beside = true))
        // Beside it at 200 % text, and over it on a phone.
        assertEquals(390.dp..840.dp, listLimits(1720.dp, 2f, beside = true))
        assertEquals(260.dp..356.dp, listLimits(412.dp, 1f, beside = false))
        assertEquals(356.dp..356.dp, listLimits(412.dp, 2f, beside = false))
        for (room in 0..3000 step 50) for (text in listOf(0.7f, 1f, 1.5f, 2.5f)) for (beside in listOf(true, false)) {
            val limits = listLimits(room.dp, text, beside)
            assertTrue(limits.start <= limits.endInclusive && limits.start >= 0.dp, "$room $text $beside: $limits")
        }
    }
}
