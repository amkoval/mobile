package ai.hub.desktop

import java.io.File
import java.io.RandomAccessFile

/** Where the app keeps its things: in the local, not roaming, profile of the user, which other users cannot read. */
class Places(val folder: File) {
    val computer get() = File(folder, "computer")
    val hub get() = File(folder, "hub")
    val saved get() = File(folder, "saved")

    private var lock: RandomAccessFile? = null

    /** Makes this the only app that uses [folder]; false when another one does. Windows frees it with the end of the app. */
    fun take(): Boolean {
        folder.mkdirs()
        val file = RandomAccessFile(File(folder, "lock"), "rw")
        if (file.channel.tryLock() == null) {
            file.close()
            return false
        }
        lock = file
        return true
    }

    fun release() {
        lock?.close()
        lock = null
    }

    companion object {
        fun ofUser(name: String) = Places(File(File(checkNotNull(System.getenv("LOCALAPPDATA")) { "Windows names no folder for apps." }, "AI Hub"), name))
    }
}

/** The Node of this computer, version 22 or later; null when there is none. */
fun installedNode(): File? = (listOfNotNull(System.getenv("ProgramFiles")?.let { "$it\\nodejs" }) + System.getenv("PATH").orEmpty().split(File.pathSeparator))
    .filter { it.isNotBlank() }.map { File(it, "node.exe") }.firstOrNull { it.isFile }
