package ai.hub.desktop

import ai.hub.phone.sessions.CoreHost
import ai.hub.phone.sessions.FileSaved
import ai.hub.phone.sessions.Sessions
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * An app to be killed: [folder of the app] [program of the core]. Takes the pairing link from its input, leaves a draft
 * and a message that cannot go out, and says "up" once both are saved. Without a link it only starts the program.
 * Ends in the normal way at the next line.
 */
fun main(arguments: Array<String>) {
    val places = Places(File(arguments[0]))
    check(places.take())
    val link = readln()
    if (link.isEmpty()) {
        startNode(installedNode()!!, File(arguments[1]))
    } else {
        val sessions = sessions(places, NodeHost(installedNode()!!, File(arguments[1])), Executors.newSingleThreadExecutor())
        runBlocking {
            sessions.configure(link, null)
            sessions.enter()
            sessions.list.first { it?.current == true }
            println("listed")
            readln()
            sessions.draft("b", "unfinished")
            sessions.send("a", "while away")
            while (places.saved.list().orEmpty().none { it.startsWith("draft") }) Thread.sleep(20)
        }
    }
    println("up")
    readln()
    exitProcess(0)
}

fun sessions(places: Places, host: CoreHost, worker: ExecutorService) =
    Sessions(host, DpapiVault(places.computer), FileSaved(places.saved), CoroutineScope(worker.asCoroutineDispatcher()))
