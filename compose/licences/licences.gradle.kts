import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact

// Writes build/licences/LIBRARIES.txt: every library in the configuration extra["licencesOf"], with the licence its
// POM or the parent of that names, and the texts an app has to show. It fails on what nobody has looked at yet: another licence than Apache
// 2.0, an MIT one without its text in mit-<library>.txt, or another Skiko than the one skia.txt was written for.
val of = extra["licencesOf"] as String
val texts = if (extra.has("licenceTexts")) extra["licenceTexts"] as File else rootDir.resolve("../compose/licences")
val made = layout.buildDirectory.file("licences/LIBRARIES.txt")
val query = dependencies
val chosen = configurations
val modules = provider {
    chosen.getByName(of).incoming.resolutionResult.allComponents.map { it.id }.filterIsInstance<ModuleComponentIdentifier>().filterNot { it.module.endsWith("-bom") }.sortedBy { it.displayName }
}

fun pom(group: String, name: String, version: String): File = query.createArtifactResolutionQuery().forModule(group, name, version).withArtifacts(MavenModule::class.java, MavenPomArtifact::class.java).execute()
    .resolvedComponents.flatMap { it.getArtifacts(MavenPomArtifact::class.java) }.filterIsInstance<ResolvedArtifactResult>().singleOrNull()?.file
    ?: throw GradleException("$group:$name:$version has no POM to read its licence from.")

/** The licences a POM names, or else those of its parent, as Maven inherits them. */
fun licences(group: String, name: String, version: String): List<String> {
    val project = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pom(group, name, version)).documentElement
    fun org.w3c.dom.Element.all(tag: String) = getElementsByTagName(tag).let { found -> (0 until found.length).map { found.item(it) as org.w3c.dom.Element } }
    fun org.w3c.dom.Element.text(tag: String) = all(tag).first().textContent.trim()
    val named = project.all("license").map { it.text("name") }
    val parent = project.all("parent").firstOrNull { it.parentNode == project }
    return if (named.isEmpty() && parent != null) licences(parent.text("groupId"), parent.text("artifactId"), parent.text("version")) else named
}
/** The NOTICE files in a jar, or in the jar of an AAR: Apache 2.0 wants them passed on. */
fun notices(input: java.io.InputStream): List<String> = ZipInputStream(input).let { zip ->
    generateSequence { zip.nextEntry }.flatMap { entry ->
        when {
            entry.name == "classes.jar" -> notices(zip.readBytes().inputStream())
            Regex("(META-INF/)?NOTICE(\\.\\w+)?").matches(entry.name) -> listOf(zip.readBytes().decodeToString().replace("\r", "").trim())
            else -> emptyList()
        }
    }.toList()
}

tasks.register("licences") {
    inputs.property("modules", modules.map { ids -> ids.map { it.displayName } })
    inputs.dir(texts)
    outputs.file(made)
    doLast {
        val ids = modules.get()
        fun mit(id: ModuleComponentIdentifier) = texts.resolve("mit-${id.module}.txt")
        val lines = ids.map { id ->
            val named = licences(id.group, id.module, id.version)
            if (named.isNotEmpty() && named.all { Regex("(The )?MIT( License)?").matches(it) } && mit(id).isFile) return@map "${id.displayName} (MIT)"
            if (named.isEmpty() || named.any { !Regex("(The )?Apache([- ]| Software |  ?License, Version )?.*2\\.0.*").matches(it) }) {
                throw GradleException("${id.displayName} is under $named. Look at it, and add what an app has to show to compose/licences.")
            }
            "${id.displayName} (Apache-2.0)"
        }
        val files = chosen.getByName(of).incoming.artifactView {
            isLenient = true
            componentFilter { it is ModuleComponentIdentifier }
        }.files.files
        val bar = "=".repeat(80)
        val parts = mutableListOf("The app contains these libraries, unchanged.\n\n" + lines.joinToString("\n"))
        parts += files.flatMap { file -> file.inputStream().use(::notices) }.distinct().map { "$bar\nNotice of a library\n$bar\n\n$it" }
        parts += ids.map(::mit).filter { it.isFile }.map { it.readText().trim().lines() }.map { "$bar\n${it.first()}\n$bar\n\n${it.drop(1).joinToString("\n").trim()}" }
        ids.find { it.group == "org.jetbrains.skiko" }?.let { skiko ->
            val skia = texts.resolve("skia.txt").readText().trim()
            if ("Skiko ${skiko.version}," !in skia.lines().first()) throw GradleException("compose/licences/skia.txt is not for Skiko ${skiko.version}: see what that contains, and write it anew.")
            parts += "$bar\n${skia.lines().first()}\n$bar\n\n${skia.lines().drop(1).joinToString("\n").trim()}"
            parts += "$bar\nJava\n$bar\n\nThe Java runtime is OpenJDK 21, with the parts this app uses (GPL-2.0 with the Classpath Exception). Its notices are in the folder runtime\\legal of the app."
        }
        parts += "$bar\nApache License 2.0\n$bar\n\n" + texts.resolve("apache-2.0.txt").readText().trim('\n')
        made.get().asFile.writeText(parts.joinToString("\n\n") + "\n")
    }
}
