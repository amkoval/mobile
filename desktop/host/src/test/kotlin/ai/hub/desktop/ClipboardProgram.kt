package ai.hub.desktop

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT

/**
 * Tries [WindowsClipboard] in a window station beside that of the user, whose clipboard stays as it is. Windows has one
 * such station for each sign-in, so a program before this one may have left something there.
 */
fun main() {
    val user32 = SymbolLookup.libraryLookup("user32", Arena.global())
    Arena.ofConfined().use { arena ->
        val station = user32.function("CreateWindowStationW", ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS).invokeWithArguments(NULL, 0, 0x37F, NULL) as MemorySegment
        check(station != NULL && user32.function("SetProcessWindowStation", JAVA_INT, ADDRESS).invokeWithArguments(station) as Int != 0) { "no window station" }
        val desktop = user32.function("CreateDesktopW", ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS).invokeWithArguments(arena.wide("test"), NULL, NULL, 0, 0x10000000, NULL) as MemorySegment
        check(desktop != NULL && user32.function("SetThreadDesktop", JAVA_INT, ADDRESS).invokeWithArguments(desktop) as Int != 0) { "no desktop" }
        val name = arena.allocate(512)
        val named = user32.function("GetUserObjectInformationW", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS)
            .invokeWithArguments(user32.function("GetProcessWindowStation", ADDRESS).invokeWithArguments(), 2, name, 512, NULL) as Int != 0
        check(named && !name.toArray(JAVA_BYTE).toString(Charsets.UTF_16LE).startsWith("WinSta0", ignoreCase = true)) { "this is the clipboard of the user" }
    }
    fun text() = WindowsClipboard.opened { WindowsClipboard.read(WindowsClipboard.TEXT) }?.toString(Charsets.UTF_16LE)?.substringBefore('\u0000')
    val (one, two) = WindowsClipboard() to WindowsClipboard()
    println("put ${one.put("link-ї")} ${text()}")
    for (name in WindowsClipboard.OUT_OF_HISTORY) println("$name ${WindowsClipboard.opened { WindowsClipboard.read(WindowsClipboard.format(name)) }?.take(4)}")
    println("clear ${one.clear()} ${text()}")
    one.put("link")
    two.put("of the user")
    println("other ${one.clear()} ${text()}")
    two.clear()
}
