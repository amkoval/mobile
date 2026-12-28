package ai.hub.phone.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Interface code draws what the core says and sends what the user does, through `AppLink`, and reaches nothing else: not
 * the hub client, Paseo, keys, storage or the network. Otherwise the second interface could not take its place.
 *
 * Interface code is every file that uses Compose, and every file in the package `ai.hub.app.ui`, where all of it belongs.
 */
class ArchitectureTest {
    /** The files that open a window and join it to the host: they connect it and ask for an answer, and hold no screens. */
    private val exceptions = setOf("android/preview/src/main/kotlin/ai/hub/preview/MainActivity.kt", "desktop/app/src/main/kotlin/ai/hub/desktop/Main.kt", "compose/host/src/main/kotlin/ai/hub/app/host/PreviewWindow.kt")

    private val root = File("../..").canonicalFile
    private val files = listOf("android", "compose", "desktop").map { File(root, it) }
        .flatMap { folder -> folder.walk().onEnter { it.name != "build" }.filter { it.extension == "kt" && "test" !in it.relativeTo(root).invariantSeparatorsPath.split('/') } }
        .associate { it.relativeTo(root).invariantSeparatorsPath to it.readText() }

    @Test
    fun interfaceCodeReachesOnlyTheLink() {
        assertTrue("android/core/src/main/kotlin/ai/hub/phone/core/HubClient.kt" in files, "the sources were not found")
        assertEquals(emptyMap(), (files - exceptions).mapValues { problems(it.value) }.filterValues { it.isNotEmpty() })
        // An exception that is not needed any more has to go.
        assertEquals(exceptions, exceptions.filter { problems(files[it].orEmpty()).isNotEmpty() }.toSet())
    }

    @Test
    fun findsEachWayAround() {
        val good = """
            package ai.hub.app.ui
            import ai.hub.phone.link.AppLink
            import androidx.compose.runtime.Composable
            import kotlinx.serialization.json.Json
            /** Not java.io.File. */
            @Composable fun Screen(link: AppLink) { link.say("java.io") }
        """.trimIndent()
        assertEquals(emptyList(), problems(good))
        for (reach in listOf(
            "ai.hub.phone.core.HubClient", "ai.hub.phone.sessions.Sessions", "ai.hub.phone.app.AppHost", "ai.hub.phone.KeystoreVault", "ai.hub.desktop.DpapiVault",
            "java.io.File", "java.net.http.HttpClient", "java.security.KeyStore", "javax.crypto.Cipher", "android.content.SharedPreferences", "android.webkit.WebView", "kotlin.io.path.Path",
        )) {
            assertEquals(1, problems(good.replace("import kotlinx", "import $reach\nimport kotlinx")).size, "import of $reach")
            assertEquals(1, problems(good + "\nval x = $reach()").size, "use of $reach")
        }
        // Compose itself hands out the system, by a name that needs no more than an import of the whole package.
        for (name in listOf(
            "LocalContext", "LocalView", "LocalActivity", "LocalUriHandler", "LocalClipboard", "LocalClipboardManager", "LocalLifecycleOwner", "LocalWindow", "AndroidView", "AndroidUriHandler",
            "SwingPanel", "ComposeWindow", "LinkAnnotation.Url",
        )) {
            assertEquals(listOf(name), problems(good + "\nval x = $name"), name)
            assertEquals(1, problems(good.replace("import kotlinx", "import androidx.compose.ui.platform.$name as It\nimport kotlinx")).size, "import of $name")
        }
        for (name in listOf("java.util.prefs.Preferences", "java.util.ServiceLoader", "java.util.Scanner")) assertEquals(1, problems(good + "\nval x = $name").size, name)
        assertEquals(listOf("java.util"), problems(good.replace("import kotlinx", "import java.util.*\nimport kotlinx")))
        // These need no import at all.
        for (name in listOf("System", "Runtime", "ProcessBuilder", "Class")) assertEquals(listOf(name), problems("$good\nval x = $name.y()"), name)
        assertEquals(1, problems("$good\nval x = link::class.java.classLoader").size)
        assertEquals(emptyList(), problems("$good\nval x = java.util.UUID.randomUUID(); val y = LocalContentColor.current; val z = LocalDateTime.now()"))
        // Its neighbours in the package would need no import.
        assertEquals(1, problems(good.replace("package ai.hub.app.ui", "package ai.hub.desktop")).size)
        // The package counts without Compose too.
        assertEquals(1, problems("package ai.hub.app.ui.sessions\nimport java.io.File").size)
        assertEquals(emptyList(), problems("package ai.hub.phone\nimport java.io.File"))
    }

    private fun problems(text: String): List<String> {
        val code = text.replace(NO_CODE, " ")
        val inside = Regex("(?m)^package ([\\w.]+)").find(code)?.groupValues?.get(1).orEmpty()
        val ours = "$inside.".startsWith("$UI.")
        if (!ours && "androidx.compose" !in code) return emptyList()
        val reached = NAME.findAll(code.replace(Regex("(?m)^package .*"), "")).map { it.value }.toSet().filterNot { name -> ALLOWED.any { "$name.".startsWith("$it.") } }
        val handed = HANDED.findAll(code).map { it.value }.toSet().filterNot { it in LOCALS }.filterNot { name -> reached.any { it.endsWith(name) } }
        return reached + handed + if (ours) emptyList() else listOf("belongs in the package $UI")
    }

    private companion object {
        const val UI = "ai.hub.app.ui"
        val ALLOWED = listOf(
            UI, "ai.hub.phone.link", "androidx.compose", "kotlin.math", "kotlin.time", "kotlin.collections", "kotlinx.coroutines", "kotlinx.serialization", "java.time", "java.util.UUID", "java.util.Locale",
        )

        /**
         * Names that reach the system without an import that shows it: what Compose hands out (`Local…`, the views of the
         * system, a link that opens by itself) and what Java always has. Texts can be copied with SelectionContainer, so
         * no screen needs the clipboard.
         */
        val HANDED = Regex("::class\\.java|(?<!\\w)(?:Local[A-Z]\\w*|Android[A-Z]\\w*|Swing\\w+|ComposeWindow|ComposePanel|LinkAnnotation\\.Url|UrlAnnotation|(?:System|Runtime|ProcessBuilder|Class|ClassLoader)(?=[.(])|javaClass)(?!\\w)")

        /** The ones that only say how to draw or what an Enter is for, and the times of java.time. */
        val LOCALS = setOf("LocalContentColor", "LocalTextStyle", "LocalDensity", "LocalLayoutDirection", "LocalFocusManager", "LocalEnter", "LocalDate", "LocalDateTime", "LocalTime")

        /** Comments and texts. */
        val NO_CODE = Regex("/\\*.*?\\*/|//[^\\n]*|\"\"\".*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"", RegexOption.DOT_MATCHES_ALL)

        /** Names from the root of a library or of our own code. */
        val NAME = Regex("(?<![\\w.])(?:ai\\.hub|java|javax|jdk|sun|android|androidx|kotlin|kotlinx|okhttp3|com|org|io)(?:\\.\\w+)+")
    }
}
