package ai.hub.phone.core

/**
 * What the user does when the app with the rights, AI Hub Test Host or AI Hub Admin, gives nothing: a [title] that says
 * it in one line, the [steps], and the [button] that opens what they need. [message] is the original reason; it is there
 * whenever the reason is not one of the known ones, so that none is hidden.
 */
data class WayOn(
    val title: String,
    val steps: List<String>,
    val go: Go,
    val button: String,
    val notes: List<String> = emptyList(),
    val message: String? = null,
) {
    enum class Go { HELPER, DOWNLOAD, OWN_UPDATE, AGAIN }

    /** What the user wants to do on the screen. */
    enum class Goal(val words: String) { STOP("to stop apps"), LOOK("to see what runs") }

    companion object {
        const val AGAIN = "Try again"
        private const val BACK = "Come back here. If this card is still the same, tap \"$AGAIN\"."
        private const val NEXT = "Come back here. If something is still missing, this card shows the next step."
        private const val DEVELOPER = "If \"About phone\" opens instead of Developer options: tap the build number seven times, then start again at step 1."

        /** What Test Host and Admin put before the state of their connection. */
        private val PREFIX = Regex("^Wireless debugging(?: in AI Hub Admin)?: ")
        private val SWITCH = Regex("""In AI Hub (?:Test Host|Admin) turn on "([^"]+)"\.$""")
        private val CONNECTION = Regex("^(?:wireless debugging did not answer|could not connect to wireless debugging)")

        /** [reason] is what the helper answered, [helper] its name on the phone. Only the start of a known reason counts: an error quoted inside another one is not it. */
        fun of(reason: String, helper: String, goal: Goal): WayOn {
            val state = reason.replace(PREFIX, "")
            val open = "Open $helper"
            fun helper(title: String, vararg steps: String, notes: List<String> = emptyList()) = WayOn(title, steps.toList(), Go.HELPER, open, notes)
            val switch = SWITCH.find(reason)?.groupValues?.get(1)
            return when {
                state.startsWith("pair with wireless debugging in ") -> helper("Pair your phone once ${goal.words}", *pairing(open), notes = pairingNotes(helper))
                state.startsWith("the phone has forgotten the pairing") -> helper("Pair your phone again ${goal.words}", *pairing(open), notes = pairingNotes(helper))
                state.startsWith("wireless debugging is off or ") -> helper(
                    "Turn on wireless debugging ${goal.words}",
                    "Connect the phone to Wi-Fi.",
                    "Tap \"$open\". At the top, tap the button that starts with \"Wireless debugging\".",
                    "In Developer options, turn on the switch \"Wireless debugging\". If Android asks about this network, tap \"Allow\".",
                    NEXT,
                    notes = listOf("Android turns it off after every restart of the phone. If you have paired before, you need not pair again.", DEVELOPER.replace("step 1", "step 2")),
                )
                switch != null -> helper("Turn on \"$switch\"", "Tap \"$open\".", switchStep(switch, helper, goal), NEXT)
                reason == "$helper is not installed on this phone." -> WayOn(
                    "Install $helper ${goal.words}",
                    listOf(
                        "Tap \"Download $helper\" and open the downloaded file.",
                        "Tap \"Install\". If Android asks, first allow your browser to install apps.",
                        "Come back here. This card then shows the next step.",
                    ),
                    Go.DOWNLOAD, "Download $helper",
                )
                reason.startsWith("Update $helper.") -> helper(
                    "Update $helper ${goal.words}",
                    "Tap \"$open\". Under \"Updates\", tap \"Check for an update\".",
                    "If Android asks, tap \"Update\".",
                    NEXT,
                )
                reason.startsWith("Update AI Hub. ") -> WayOn(
                    "Update AI Hub ${goal.words}",
                    listOf("Tap \"Open Configuration\", then \"Check for an update\".", "If Android asks, tap \"Update\".", "Open this screen again."),
                    Go.OWN_UPDATE, "Open Configuration",
                )
                else -> unknown(reason, helper, goal, CONNECTION.containsMatchIn(state) || reason == "$helper did not answer.")
            }
        }

        private fun pairing(open: String) = arrayOf(
            "Tap \"$open\". Under \"Setup\", at \"Wireless debugging\", tap \"Pair\".",
            "Developer options open. If \"Wireless debugging\" is off, turn it on. Then tap its name, not its switch.",
            "Tap \"Pair device with pairing code\". Leave the window with the 6-digit code open.",
            "Swipe down from the top of the screen and find the notification from ${open.removePrefix("Open ")}. If it shows no \"Enter code\", tap the small arrow on it.",
            "Tap \"Enter code\", type the 6 digits there and send. The code goes into this notification, not into Android's window or an app.",
            BACK,
        )

        private fun pairingNotes(helper: String) = listOf(DEVELOPER, "No notification? In $helper, under \"Setup\", allow \"Notifications\", then tap \"Pair\" again.")

        private fun switchStep(switch: String, helper: String, goal: Goal): String {
            val group = if (helper == "AI Hub Admin") "AI Hub may" else "System tab of AI Hub"
            // Admin has a switch of its own for looking, which the list of apps to stop needs first.
            val also = if (goal == Goal.STOP && switch == "See what runs") " Also turn on \"Stop and restrict apps\"." else ""
            return "Under \"$group\", turn on \"$switch\".$also"
        }

        private fun unknown(reason: String, helper: String, goal: Goal, connection: Boolean) = WayOn(
            "Try again ${goal.words}",
            if (connection) listOf(
                "Tap \"$AGAIN\" below.",
                "If it fails again, check that the phone is on Wi-Fi and that \"Wireless debugging\" is on in Developer options.",
                "Tap \"Open $helper\". If \"Wireless debugging\" under \"Setup\" has a button, tap it. Then come back here.",
            ) else listOf(
                "If the message above says what to do, do that first.",
                "Tap \"$AGAIN\" below.",
                "If the message stays, tap \"Open $helper\" and check \"Wireless debugging\" under \"Setup\".",
            ),
            // The reason itself starts with the same words as what stands before it.
            Go.AGAIN, "Open $helper", message = if (connection) reason.replace(PREFIX, "").replaceFirstChar(Char::uppercase) else reason,
        )
    }
}
