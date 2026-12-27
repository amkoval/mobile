package ai.hub.phone.sessions

import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** One file per key in [folder], replaced as a whole, so the end of the app leaves the old text or the new one. */
class FileSaved(private val folder: File) : Saved {
    override fun all(): Map<String, String> = folder.listFiles().orEmpty()
        .filter { it.name.endsWith(END) }
        .associate { URLDecoder.decode(it.name.removeSuffix(END), "UTF-8") to it.readText() }

    override fun write(key: String, value: String?) {
        val file = File(folder, URLEncoder.encode(key, "UTF-8") + END)
        if (value == null) {
            delete(file)
            return
        }
        folder.mkdirs()
        replace(file, value.toByteArray())
    }

    override fun clear() {
        folder.listFiles()?.forEach(::delete)
        folder.delete()
    }

    companion object {
        private const val END = ".txt"
        private const val PAUSE = 20L
        private const val TRIES = 5

        /** Writes the file so that it is never half written. */
        fun replace(file: File, bytes: ByteArray) {
            val fresh = File(file.path + ".new")
            FileOutputStream(fresh).use {
                it.write(bytes)
                it.fd.sync()
            }
            patiently { Files.move(fresh.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING) }
        }

        /** Like [File.delete], it does not throw. */
        private fun delete(file: File) {
            runCatching { patiently { Files.deleteIfExists(file.toPath()) } }
        }

        /** On Windows both fail while another program, such as a virus scanner, has the file open for a moment. */
        private fun patiently(work: () -> Unit) {
            repeat(TRIES) {
                try {
                    return work()
                } catch (_: FileSystemException) {
                    Thread.sleep(PAUSE * (it + 1))
                }
            }
            work()
        }
    }
}
