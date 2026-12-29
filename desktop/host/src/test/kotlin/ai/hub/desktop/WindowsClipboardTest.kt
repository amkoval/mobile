package ai.hub.desktop

import kotlin.test.assertEquals
import kotlin.test.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

@EnabledOnOs(OS.WINDOWS)
class WindowsClipboardTest {
    @Test
    fun keepsASecretOutOfTheHistoryAndTakesOnlyItsOwnAway() {
        val program = ProcessBuilder(
            "${System.getProperty("java.home")}\\bin\\java", "--enable-preview", "--enable-native-access=ALL-UNNAMED", "-Dstdout.encoding=UTF-8",
            "-cp", System.getProperty("java.class.path"), "ai.hub.desktop.ClipboardProgramKt",
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val said = program.inputStream.bufferedReader().readLines()
        assertEquals(0, program.waitFor())
        assertEquals(
            listOf(
                "put true link-ї",
                "ExcludeClipboardContentFromMonitorProcessing [0, 0, 0, 0]", "CanIncludeInClipboardHistory [0, 0, 0, 0]", "CanUploadToCloudClipboard [0, 0, 0, 0]",
                "clear true null", "other true of the user",
            ),
            said,
        )
    }
}
