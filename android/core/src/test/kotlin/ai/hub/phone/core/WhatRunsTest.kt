package ai.hub.phone.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WhatRunsTest {
    private fun app(name: String, activity: String, more: String = "", ongoing: String = "") =
        """{"package":"$name","label":"$name","activity":"$activity"$more,"processes":[{"name":"$name","pid":1,"activity":"idle"},{"name":"$name:voice","pid":2,"activity":"$activity"$ongoing}]}"""

    @Test
    fun everyAppIsInExactlyOneGroup() {
        val now = WhatRuns.parse(
            """{"apps":[${app("part.quiet", "idle", ""","system":true""")},${app("part.call", "service", ""","system":true""", ""","ongoing":["Phone call"]""")},${app("notes", "idle")},${app("odd", "brand-new")},
            ${app("music", "service", ""","other_profile":true""", ""","ongoing":["Plays media","Microphone in use"]""")},${app("home", "screen")}],"system":[{"name":"vold"},{"name":"init"}],"kernel_threads":7,"gaps":["Gap."]}""",
        )
        assertEquals(listOf("music", "part.call"), now.ongoing.map { it.label })
        assertEquals(listOf("home", "odd"), now.working.map { it.label })
        assertEquals(listOf("notes"), now.idle.map { it.label })
        assertEquals(listOf("part.quiet"), now.android.map { it.label })
        assertEquals(listOf("init", "vold"), now.system.map { it.name })
        assertEquals(14, now.processes)
        assertEquals(listOf("Main process" to emptyList(), "voice" to listOf("Plays media", "Microphone in use")), now.ongoing.first().processes.map { it.within("music") to it.ongoing })
        assertEquals(listOf("Gap."), now.gaps)
    }

    @Test
    fun saysWhenAnAnswerCannotBeRead() {
        for (answer in listOf("no", "{}")) assertFailsWith<IllegalArgumentException> { WhatRuns.parse(answer) }
    }
}
