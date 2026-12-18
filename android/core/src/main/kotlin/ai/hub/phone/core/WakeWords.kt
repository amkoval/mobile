package ai.hub.phone.core

/**
 * The spoken commands of the music wake word ("Hey Hub, stop" and the rest) and what they do.
 * The keyword spotter reports the name after `@` in assets/kws/keywords.txt, such as HEY_HUB_STOP.
 */
object WakeWords {
    /** Keyword name in keywords.txt -> the media command it runs. Stop and pause both pause. */
    val COMMANDS: Map<String, MediaCommand> = linkedMapOf(
        "HEY_HUB_STOP" to MediaCommand.PAUSE,
        "HEY_HUB_PAUSE" to MediaCommand.PAUSE,
        "HEY_HUB_PLAY" to MediaCommand.PLAY,
        "HEY_HUB_NEXT" to MediaCommand.NEXT,
        "HEY_HUB_PREVIOUS" to MediaCommand.PREVIOUS,
    )

    /** What the user says, for the screen and the notification. */
    const val PHRASES = "Hey Hub, stop / pause / play / next / previous"

    /** The command for a reported keyword, or null when it is none of ours. */
    fun command(keyword: String?): MediaCommand? {
        val name = keyword?.trim()?.uppercase()?.replace(Regex("[\\s-]+"), "_") ?: return null
        return COMMANDS[name]
    }

    /** "HEY_HUB_STOP" -> "Hey Hub, stop", for the log. */
    fun spoken(keyword: String): String {
        val words = keyword.trim().lowercase().split('_', ' ').filter { it.isNotEmpty() }
        if (words.size >= 3 && words[0] == "hey" && words[1] == "hub") return "Hey Hub, ${words.drop(2).joinToString(" ")}"
        return words.joinToString(" ")
    }

    /** Only stop and pause hand the conversation back to an assistant; play, next and previous keep the music going. */
    fun handsBack(command: MediaCommand): Boolean = command == MediaCommand.PAUSE || command == MediaCommand.STOP
}

/**
 * One detection fires its command once: the spotter can report the same phrase again within a moment.
 * Each command has its own window, so "next" right after "pause" still runs.
 */
class WakeDebounce(private val windowMs: Long = 3_000L) {
    private val last = HashMap<MediaCommand, Long>()

    /** True when [command] should run at [nowMs]; records it as run. */
    @Synchronized
    fun accept(command: MediaCommand, nowMs: Long): Boolean {
        val previous = last[command]
        if (previous != null && nowMs - previous < windowMs) return false
        last[command] = nowMs
        return true
    }
}

/** Which assistant to open after "stop" or "pause", so the user can talk to it. */
enum class HandBack(val wire: String, val label: String, val packageName: String?) {
    NONE("none", "none", null),
    CHATGPT("chatgpt", "ChatGPT", "com.openai.chatgpt"),
    CLAUDE("claude", "Claude", "com.anthropic.claude"),
    DEFAULT_ASSISTANT("default_assistant", "Default assistant", null);

    /** The next choice, for a button that cycles through them. */
    fun next(): HandBack = HandBack.entries[(ordinal + 1) % HandBack.entries.size]

    companion object {
        /** The stored choice; before it existed, the old "open Claude" switch on meant Claude. */
        fun fromStored(stored: String?, oldOpenClaude: Boolean): HandBack =
            HandBack.entries.firstOrNull { it.wire == stored } ?: if (oldOpenClaude) CLAUDE else NONE
    }
}
