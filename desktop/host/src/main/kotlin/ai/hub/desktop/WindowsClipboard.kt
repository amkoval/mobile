package ai.hub.desktop

import ai.hub.phone.app.SecretClipboard
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG

/**
 * The clipboard of Windows, for a secret: with the formats that keep it out of the clipboard history, the cloud and
 * programs that watch the clipboard and respect them. Any program can still read it while it is there.
 */
class WindowsClipboard : SecretClipboard {
    private var mine: String? = null

    @Synchronized
    override fun put(text: String): Boolean = opened {
        if (emptyClipboard.invokeWithArguments() as Int == 0) return@opened false
        mine = null
        // The text last, so that it is never there without them.
        val done = OUT_OF_HISTORY.all { set(format(it), ByteArray(4)) } && set(TEXT, (text + "\u0000").toByteArray(Charsets.UTF_16LE))
        if (done) mine = text else emptyClipboard.invokeWithArguments()
        done
    } ?: false

    @Synchronized
    override fun clear(): Boolean {
        val text = mine ?: return true
        val done = opened {
            read(TEXT)?.toString(Charsets.UTF_16LE)?.substringBefore('\u0000') != text || emptyClipboard.invokeWithArguments() as Int != 0
        } ?: false
        if (done) mine = null
        return done
    }

    internal companion object {
        private val user32 = SymbolLookup.libraryLookup("user32", Arena.global())
        private val openClipboard = user32.function("OpenClipboard", JAVA_INT, ADDRESS)
        private val closeClipboard = user32.function("CloseClipboard", JAVA_INT)
        private val emptyClipboard = user32.function("EmptyClipboard", JAVA_INT)
        private val setData = user32.function("SetClipboardData", ADDRESS, JAVA_INT, ADDRESS)
        private val getData = user32.function("GetClipboardData", ADDRESS, JAVA_INT)
        private val register = user32.function("RegisterClipboardFormatW", JAVA_INT, ADDRESS)
        private val createWindow = user32.function(
            "CreateWindowExW", ADDRESS, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS,
        )
        private val destroyWindow = user32.function("DestroyWindow", JAVA_INT, ADDRESS)
        private val allocate = kernel32.function("GlobalAlloc", ADDRESS, JAVA_INT, JAVA_LONG)
        private val free = kernel32.function("GlobalFree", ADDRESS, ADDRESS)
        private val lock = kernel32.function("GlobalLock", ADDRESS, ADDRESS)
        private val unlock = kernel32.function("GlobalUnlock", JAVA_INT, ADDRESS)
        private val sizeOf = kernel32.function("GlobalSize", JAVA_LONG, ADDRESS)

        /** The first is there or not; the other two are the number 0. */
        val OUT_OF_HISTORY = listOf("ExcludeClipboardContentFromMonitorProcessing", "CanIncludeInClipboardHistory", "CanUploadToCloudClipboard")

        /** CF_UNICODETEXT */
        const val TEXT = 13
        private const val MOVEABLE = 0x0002
        private const val MESSAGES_ONLY = -3L

        fun format(name: String): Int = Arena.ofConfined().use { register.invokeWithArguments(it.wide(name)) as Int }

        /** Null when another program held the clipboard all the time. It needs a window as owner, or it takes no data. */
        fun <T> opened(work: () -> T): T? = Arena.ofConfined().use { arena ->
            val owner = createWindow.invokeWithArguments(0, arena.wide("STATIC"), NULL, 0, 0, 0, 0, 0, MemorySegment.ofAddress(MESSAGES_ONLY), NULL, NULL, NULL) as MemorySegment
            if (owner == NULL) return null
            try {
                repeat(10) {
                    if (openClipboard.invokeWithArguments(owner) as Int != 0) {
                        return try {
                            work()
                        } finally {
                            closeClipboard.invokeWithArguments()
                        }
                    }
                    Thread.sleep(50)
                }
                null
            } finally {
                destroyWindow.invokeWithArguments(owner)
            }
        }

        private fun set(format: Int, bytes: ByteArray): Boolean {
            if (format == 0) return false
            val memory = allocate.invokeWithArguments(MOVEABLE, bytes.size.toLong()) as MemorySegment
            if (memory == NULL) return false
            val place = lock.invokeWithArguments(memory) as MemorySegment
            if (place != NULL) {
                MemorySegment.copy(bytes, 0, place.reinterpret(bytes.size.toLong()), JAVA_BYTE, 0, bytes.size)
                unlock.invokeWithArguments(memory)
                // From here it belongs to Windows.
                if (setData.invokeWithArguments(format, memory) as MemorySegment != NULL) return true
            }
            free.invokeWithArguments(memory)
            return false
        }

        /** Within [opened]. */
        fun read(format: Int): ByteArray? {
            val memory = getData.invokeWithArguments(format) as MemorySegment
            if (memory == NULL) return null
            val place = lock.invokeWithArguments(memory) as MemorySegment
            if (place == NULL) return null
            return try {
                place.reinterpret(sizeOf.invokeWithArguments(memory) as Long).toArray(JAVA_BYTE)
            } finally {
                unlock.invokeWithArguments(memory)
            }
        }
    }
}
