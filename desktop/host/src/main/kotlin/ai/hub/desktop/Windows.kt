package ai.hub.desktop

import java.io.IOException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle

// Windows itself, called from Java without a library of our own, which Smart App Control could block.
// In Java 21 this needs --enable-preview.

private val linker = Linker.nativeLinker()
internal val kernel32 = SymbolLookup.libraryLookup("kernel32", Arena.global())

internal fun SymbolLookup.function(name: String, result: MemoryLayout, vararg parameters: MemoryLayout): MethodHandle =
    linker.downcallHandle(find(name).orElseThrow(), FunctionDescriptor.of(result, *parameters))

/** Texts only this Windows user can read again (DPAPI). Any program of the user can: it protects a copy of the file, not more. */
internal object UserProtection {
    private val crypt32 = SymbolLookup.libraryLookup("crypt32", Arena.global())
    private val protect = crypt32.function("CryptProtectData", JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
    private val unprotect = crypt32.function("CryptUnprotectData", JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
    private val localFree = kernel32.function("LocalFree", ADDRESS, ADDRESS)

    fun protect(plain: ByteArray): ByteArray = convert(protect, plain)
    fun unprotect(sealed: ByteArray): ByteArray = convert(unprotect, sealed)

    private fun convert(function: MethodHandle, bytes: ByteArray): ByteArray = Arena.ofConfined().use { arena ->
        val content = arena.allocate(bytes.size.toLong().coerceAtLeast(1))
        MemorySegment.copy(bytes, 0, content, JAVA_BYTE, 0, bytes.size)
        // DATA_BLOB: a length, and at 8 the address.
        val input = arena.allocate(BLOB, 8)
        input.set(JAVA_INT, 0, bytes.size)
        input.set(ADDRESS, 8, content)
        val output = arena.allocate(BLOB, 8)
        val done = function.invokeWithArguments(input, NULL, NULL, NULL, NULL, NO_WINDOW, output) as Int
        content.fill(0)
        check(done != 0) { "Windows could not protect or read the text for this user." }
        val length = output.get(JAVA_INT, 0).toLong()
        val result = output.get(ADDRESS, 8).reinterpret(length)
        try {
            result.toArray(JAVA_BYTE)
        } finally {
            result.fill(0)
            localFree.invokeWithArguments(result)
        }
    }

    private const val BLOB = 16L

    /** CRYPTPROTECT_UI_FORBIDDEN */
    private const val NO_WINDOW = 1
}

/**
 * Processes that Windows ends together with this one, however this one ends: a job object with
 * JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE, whose only handle is held here and never closed.
 */
internal object Together {
    private val openProcess = kernel32.function("OpenProcess", ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT)
    private val closeHandle = kernel32.function("CloseHandle", JAVA_INT, ADDRESS)
    private val assign = kernel32.function("AssignProcessToJobObject", JAVA_INT, ADDRESS, ADDRESS)

    private val job: MemorySegment = run {
        val create = kernel32.function("CreateJobObjectW", ADDRESS, ADDRESS, ADDRESS)
        val set = kernel32.function("SetInformationJobObject", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT)
        val made = create.invokeWithArguments(NULL, NULL) as MemorySegment
        check(made != NULL) { "Windows gave no job object." }
        Arena.ofConfined().use { arena ->
            val limits = arena.allocate(LIMITS_SIZE, 8)
            limits.set(JAVA_INT, LIMIT_FLAGS, KILL_ON_JOB_CLOSE)
            check(set.invokeWithArguments(made, EXTENDED_LIMITS, limits, LIMITS_SIZE.toInt()) as Int != 0) { "Windows refused the limits of the job object." }
        }
        made
    }

    /** The job is there before the process is, so only an instant remains in which the process would stay alone. */
    fun start(builder: ProcessBuilder): Process = builder.start().also {
        try {
            add(it)
        } catch (e: IllegalStateException) {
            it.destroyForcibly()
            throw IOException(e)
        }
    }

    private fun add(process: Process) {
        val handle = openProcess.invokeWithArguments(TERMINATE or SET_QUOTA, 0, process.pid().toInt()) as MemorySegment
        // It has ended already.
        if (handle == NULL) return
        try {
            check(assign.invokeWithArguments(job, handle) as Int != 0 || !process.isAlive) { "Windows did not tie the process to this one." }
        } finally {
            closeHandle.invokeWithArguments(handle)
        }
    }

    // JOBOBJECT_EXTENDED_LIMIT_INFORMATION on 64-bit Windows, and LimitFlags in it.
    private const val EXTENDED_LIMITS = 9
    private const val LIMITS_SIZE = 144L
    private const val LIMIT_FLAGS = 16L
    private const val KILL_ON_JOB_CLOSE = 0x2000

    private const val TERMINATE = 0x0001
    private const val SET_QUOTA = 0x0100
}

internal fun Arena.wide(value: String): MemorySegment = (value + "\u0000").toByteArray(Charsets.UTF_16LE).let { allocate(it.size.toLong(), 2).copyFrom(MemorySegment.ofArray(it)) }

/** The taskbar takes the windows of this process for those of the shortcut with the same AppUserModelID, not for Java's. */
fun nameForTaskbar(id: String): Boolean = Arena.ofConfined().use { arena ->
    val name = SymbolLookup.libraryLookup("shell32", Arena.global()).function("SetCurrentProcessExplicitAppUserModelID", JAVA_INT, ADDRESS)
    name.invokeWithArguments(arena.wide(id)) as Int == 0
}

/** The text size the user set in Windows (Accessibility, Text size), 1 to 2.25. Compose does not follow it by itself. */
fun systemTextScale(): Float = Arena.ofConfined().use { arena ->
    val read = SymbolLookup.libraryLookup("advapi32", Arena.global()).function("RegGetValueW", JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
    val value = arena.allocate(4, 4)
    val size = arena.allocate(4, 4).also { it.set(JAVA_INT, 0, 4) }
    val failed = read.invokeWithArguments(MemorySegment.ofAddress(CURRENT_USER), arena.wide("Software\\Microsoft\\Accessibility"), arena.wide("TextScaleFactor"), ONLY_NUMBERS, NULL, value, size) as Int
    if (failed != 0) 1f else (value.get(JAVA_INT, 0) / 100f).coerceIn(1f, 2.25f)
}

/** HKEY_CURRENT_USER and RRF_RT_REG_DWORD. */
private const val CURRENT_USER = 0xFFFFFFFF80000001uL.toLong()
private const val ONLY_NUMBERS = 0x10
