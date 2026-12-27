package ai.hub.phone.core

enum class Spoken {
    YES, NO, LATER, UNCLEAR;

    companion object {
        private val yes = setOf("yes", "yes please", "yes allow", "yes allow it", "yes send it", "yes do it")
        private val no = setOf("no", "nope", "no thanks", "no thank you", "no don't", "no do not", "don't", "deny", "no deny it", "refuse")
        private val later = setOf("later", "not now", "skip", "skip it", "no later", "ask me later", "maybe later")

        /**
         * Counts only a whole utterance that is one of the known phrases: "yes" inside a longer sentence may be
         * the radio or a passenger, so it is unclear.
         */
        fun parse(heard: String?): Spoken {
            val said = heard.orEmpty().lowercase().replace('’', '\'').replace(Regex("[^a-z' ]"), " ").trim().replace(Regex("\\s+"), " ")
            return when (said) {
                in yes -> YES
                in no -> NO
                in later -> LATER
                else -> UNCLEAR
            }
        }
    }
}

/** The phone's speaker and microphone; both calls wait until they are done. */
interface Voice {
    /** False when it could not speak, such as during a phone call. Nothing may then be asked. */
    fun say(text: String): Boolean
    /** What was heard, or null for silence, noise or no recogniser. */
    fun hear(timeoutMs: Long): String?
}

/**
 * What the phone says and asks while the user drives. One thing at a time; "later", silence and anything unclear
 * leave the item waiting. Only the hub's own sentence is read before a yes, never the agent's text.
 */
class DrivingTalk(
    private val voice: Voice,
    private val canListen: () -> Boolean,
    private val now: () -> Long,
    /** Signs and sends an answer; returns what the hub says to it. */
    private val send: (payload: String) -> String,
) {
    private val done = mutableSetOf<String>()
    private val asked = ArrayDeque<Long>()

    /** Forgets what waited when the mode was switched on, so that it is counted but not read one by one. */
    fun begin(inbox: Inbox) {
        val open = inbox.waiting.size
        voice.say(if (open == 0) "Hands-free mode is on." else "Hands-free mode is on. ${things(open)} already waiting for you.")
        done += inbox.waiting.filter { it.say == null }.map { it.key }
    }

    fun notice(title: String, text: String) {
        val short = if (text.length <= NOTICE_MAX) text else text.take(NOTICE_MAX).substringBeforeLast(' ') + ", and more"
        voice.say("$title. $short")
    }

    /** Goes through what is new in the inbox. */
    fun handle(inbox: Inbox) {
        if (!inbox.handsFree(now())) return
        for (item in inbox.waiting) {
            if (item.key in done) continue
            if ((item.expiresAtMs ?: Long.MAX_VALUE) < now()) continue
            val say = item.say
            val ask = say != null && canListen() && mayAsk()
            val spoken = when {
                !ask -> voice.say("${when (item.kind) { ItemKind.QUESTION -> "A question"; ItemKind.MESSAGE -> "A message"; else -> "A request" }} from ${item.title} waits until you are parked.")
                item.kind == ItemKind.QUESTION -> question(item, say)
                else -> permission(item, say)
            }
            // Not spoken, such as during a call: it comes up again with the next look at the inbox.
            if (!spoken) return
            done += item.key
        }
    }

    private fun mayAsk(): Boolean {
        while (asked.isNotEmpty() && now() - asked.first() >= WINDOW_MS) asked.removeFirst()
        return asked.size < MOST_IN_WINDOW
    }

    private fun permission(item: InboxItem, say: String): Boolean {
        if (!voice.say("$say Say yes, no, or later.")) return false
        asked += now()
        when (yesNoLater("Say yes, no, or later.")) {
            Spoken.YES -> finish(Answers.decision(item, true, Via.VOICE, now()))
            Spoken.NO -> finish(Answers.decision(item, false, Via.VOICE, now()))
            else -> voice.say("Saved for later.")
        }
        return true
    }

    private fun question(item: InboxItem, say: String): Boolean {
        if (!voice.say("${item.title} asks: $say Say your answer, or later.")) return false
        asked += now()
        repeat(2) { round ->
            val heard = voice.hear(ANSWER_MS)?.trim().orEmpty()
            when {
                heard.isEmpty() || Spoken.parse(heard) == Spoken.LATER -> {
                    voice.say("Saved for later.")
                    return true
                }
                heard.length > SAY_MAX -> {
                    voice.say("That answer is too long to read back. It waits until you are parked.")
                    return true
                }
            }
            // Without the read-back there is no answer. A bare "yes" says nothing about what it allows, so the question comes with it.
            if (!voice.say("${item.title} asked: $say Your answer: $heard. Send it?")) return true
            when (yesNoLater("Send it? Yes, no, or later.")) {
                Spoken.YES -> {
                    finish(Answers.reply(item, heard, Via.VOICE, now()))
                    return true
                }
                Spoken.NO -> if (round == 0 && !voice.say("Then say it again, or later.")) return true
                else -> {
                    voice.say("Saved for later.")
                    return true
                }
            }
        }
        voice.say("Saved for later.")
        return true
    }

    /** Asks once more after something unclear; silence is "later" at once. */
    private fun yesNoLater(again: String): Spoken {
        val first = voice.hear(LISTEN_MS) ?: return Spoken.LATER
        val answer = Spoken.parse(first)
        if (answer != Spoken.UNCLEAR) return answer
        if (!voice.say("I did not get that. $again")) return Spoken.LATER
        return Spoken.parse(voice.hear(LISTEN_MS)).let { if (it == Spoken.UNCLEAR) Spoken.LATER else it }
    }

    private fun finish(payload: String) {
        voice.say(runCatching { send(payload) }.getOrElse { "That did not reach the hub. It still waits for you." })
    }

    private fun things(n: Int) = if (n == 1) "One thing is" else "$n things are"

    companion object {
        const val LISTEN_MS = 8_000L
        const val ANSWER_MS = 15_000L
        const val MOST_IN_WINDOW = 5
        const val WINDOW_MS = 10 * 60_000L
        const val NOTICE_MAX = 200
        /** The hub takes no longer spoken answer. */
        const val SAY_MAX = 150
    }
}
