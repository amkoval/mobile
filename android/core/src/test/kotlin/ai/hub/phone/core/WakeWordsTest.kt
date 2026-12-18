package ai.hub.phone.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WakeWordsTest {
    @Test fun mapsEachKeywordToItsCommand() {
        assertEquals(MediaCommand.PAUSE, WakeWords.command("HEY_HUB_STOP"))
        assertEquals(MediaCommand.PAUSE, WakeWords.command("HEY_HUB_PAUSE"))
        assertEquals(MediaCommand.PLAY, WakeWords.command("HEY_HUB_PLAY"))
        assertEquals(MediaCommand.NEXT, WakeWords.command("HEY_HUB_NEXT"))
        assertEquals(MediaCommand.PREVIOUS, WakeWords.command("HEY_HUB_PREVIOUS"))
    }

    @Test fun toleratesCaseAndSpaces() {
        assertEquals(MediaCommand.NEXT, WakeWords.command(" hey hub next "))
        assertEquals(MediaCommand.PAUSE, WakeWords.command("Hey-Hub-Stop"))
    }

    @Test fun ignoresUnknownAndEmptyKeywords() {
        assertNull(WakeWords.command(null))
        assertNull(WakeWords.command(""))
        assertNull(WakeWords.command("HEY_HUB"))
        assertNull(WakeWords.command("HEY_HUB_LOUDER"))
    }

    @Test fun spokenFormForTheLog() {
        assertEquals("Hey Hub, stop", WakeWords.spoken("HEY_HUB_STOP"))
        assertEquals("Hey Hub, previous", WakeWords.spoken("HEY_HUB_PREVIOUS"))
    }

    @Test fun onlyStopAndPauseHandBack() {
        assertTrue(WakeWords.handsBack(MediaCommand.PAUSE))
        assertFalse(WakeWords.handsBack(MediaCommand.PLAY))
        assertFalse(WakeWords.handsBack(MediaCommand.NEXT))
        assertFalse(WakeWords.handsBack(MediaCommand.PREVIOUS))
    }

    @Test fun debounceIsPerCommand() {
        val debounce = WakeDebounce(3_000)
        assertTrue(debounce.accept(MediaCommand.PAUSE, 10_000))
        assertFalse(debounce.accept(MediaCommand.PAUSE, 12_000))
        assertTrue(debounce.accept(MediaCommand.NEXT, 12_500))
        assertFalse(debounce.accept(MediaCommand.NEXT, 13_000))
        assertTrue(debounce.accept(MediaCommand.PAUSE, 13_000))
        assertTrue(debounce.accept(MediaCommand.NEXT, 15_500))
    }

    @Test fun handBackCyclesThroughTheChoices() {
        assertEquals(HandBack.CHATGPT, HandBack.NONE.next())
        assertEquals(HandBack.CLAUDE, HandBack.CHATGPT.next())
        assertEquals(HandBack.DEFAULT_ASSISTANT, HandBack.CLAUDE.next())
        assertEquals(HandBack.NONE, HandBack.DEFAULT_ASSISTANT.next())
    }

    @Test fun handBackMigratesTheOldSwitch() {
        assertEquals(HandBack.NONE, HandBack.fromStored(null, oldOpenClaude = false))
        assertEquals(HandBack.CLAUDE, HandBack.fromStored(null, oldOpenClaude = true))
        assertEquals(HandBack.CHATGPT, HandBack.fromStored("chatgpt", oldOpenClaude = true))
        assertEquals(HandBack.NONE, HandBack.fromStored("bogus", oldOpenClaude = false))
    }
}
