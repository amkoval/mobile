package ai.hub.phone.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DrivingTalkTest {
    private val said = mutableListOf<String>()
    private val sent = mutableListOf<String>()
    private val heard = ArrayDeque<String?>()
    private var call = false
    private var listens = true
    private var now = 1_000L
    private val voice = object : Voice {
        override fun say(text: String) = !call.also { if (!it) said += text }
        override fun hear(timeoutMs: Long): String? = heard.removeFirstOrNull()
    }
    private val talk = DrivingTalk(voice, { listens }, { now }, { sent += it; "Allowed." })

    private fun item(n: Int, say: String? = "Docs wants to run test $n.", kind: ItemKind = ItemKind.PERMISSION) =
        InboxItem(kind, "t$n", if (kind == ItemKind.PERMISSION) "r$n" else null, "c$n", "Docs", "npm test $n", "medium", null, say)

    private fun inbox(vararg items: InboxItem, until: Long? = Long.MAX_VALUE) = Inbox(now, true, false, until, KeyState.APPROVED, items.toList(), emptyList())

    @Test fun aWholeYesAllowsOnce() {
        heard += "Yes."
        repeat(2) { talk.handle(inbox(item(1))) }
        assertEquals(listOf("Docs wants to run test 1. Say yes, no, or later.", "Allowed."), said)
        assertTrue(sent.single().contains("\"decision\":\"allow\"") && sent.single().contains("\"via\":\"voice\""))
    }

    @Test fun aYesInsideOtherWordsIsAskedAgainAndThenWaits() {
        heard += listOf("oh yes the traffic", "yeah baby yes")
        talk.handle(inbox(item(1)))
        assertEquals(listOf("I did not get that. Say yes, no, or later.", "Saved for later."), said.drop(1))
        assertTrue(sent.isEmpty())
    }

    @Test fun silenceIsLaterAtOnce() {
        talk.handle(inbox(item(1)))
        assertEquals("Saved for later.", said.last())
        assertEquals(2, said.size)
    }

    @Test fun noRefuses() {
        heard += "no"
        talk.handle(inbox(item(1)))
        assertTrue(sent.single().contains("\"decision\":\"deny\""))
    }

    @Test fun whatCannotBeReadOutOnlyWaits() {
        heard += "yes"
        talk.handle(inbox(item(1, say = null)))
        assertEquals(listOf("A request from Docs waits until you are parked."), said)
        assertTrue(sent.isEmpty())
    }

    @Test fun withoutListeningNothingIsAsked() {
        listens = false
        talk.handle(inbox(item(1)))
        assertFalse(said.single().contains("yes"))
    }

    @Test fun atMostFiveQuestionsInTenMinutes() {
        repeat(7) { heard += "no" }
        talk.handle(inbox(*(1..6).map { item(it) }.toTypedArray()))
        assertEquals(5, sent.size)
        assertTrue(said.last().endsWith("waits until you are parked."))
        now += DrivingTalk.WINDOW_MS
        talk.handle(inbox(item(7)))
        assertEquals(6, sent.size)
    }

    @Test fun duringACallItWaitsAndComesBack() {
        call = true
        talk.handle(inbox(item(1)))
        call = false
        heard += "no"
        talk.handle(inbox(item(1)))
        assertEquals(1, sent.size)
    }

    @Test fun offMeansSilent() {
        talk.handle(inbox(item(1), until = null))
        talk.handle(inbox(item(1), until = now))
        assertTrue(said.isEmpty())
    }

    @Test fun anAnswerIsReadBackBeforeItIsSent() {
        heard += listOf("call it huh", "no", "call it Hub", "yes")
        talk.handle(inbox(item(1, "Which name?", ItemKind.QUESTION)))
        assertEquals(listOf("Docs asks: Which name? Say your answer, or later.", "Docs asked: Which name? Your answer: call it huh. Send it?", "Then say it again, or later.", "Docs asked: Which name? Your answer: call it Hub. Send it?", "Allowed."), said)
        assertTrue(sent.single().contains("\"answer\":\"call it Hub\""))
    }

    @Test fun aLongAnswerOrNoneIsNotSent() {
        heard += "x".repeat(151)
        talk.handle(inbox(item(1, "Which name?", ItemKind.QUESTION)))
        heard += "later"
        talk.handle(inbox(item(2, "Which name?", ItemKind.QUESTION)))
        assertTrue(sent.isEmpty())
    }

    @Test fun whatWaitedBeforeIsCountedNotReadOneByOne() {
        val old = inbox(item(1, say = null), item(2, say = null))
        talk.begin(old)
        talk.handle(old)
        assertEquals(listOf("Hands-free mode is on. 2 things are already waiting for you."), said)
    }

    @Test fun noticesAreCutAtAWord() {
        talk.notice("Finished", "word ".repeat(60))
        assertTrue(said.single().endsWith("word, and more"))
        assertTrue(said.single().length < 230)
    }

    @Test fun knownPhrasesOnly() {
        assertEquals(Spoken.YES, Spoken.parse("Yes, please!"))
        assertEquals(Spoken.NO, Spoken.parse("No, don’t."))
        assertEquals(Spoken.LATER, Spoken.parse("not now"))
        listOf("yes no", "unclear yes", "yesterday", "yes to everything", "", null).forEach { assertEquals(Spoken.UNCLEAR, Spoken.parse(it)) }
    }
}
