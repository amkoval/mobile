import java.awt.Color
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.RenderingHints
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import javax.imageio.ImageIO

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
}

kotlin {
    jvmToolchain(21)
    // The window of the host, shared with the preview for Android.
    sourceSets.main { kotlin.srcDir(rootDir.resolve("../compose/host/src/main/kotlin")) }
}

dependencies {
    implementation(project(":host"))
    implementation(project(":ui"))
    implementation("org.jetbrains.compose.desktop:desktop-jvm-windows-x64:1.13.0")
    implementation("io.nayuki:qrcodegen:1.8.0")
    implementation("org.jetbrains.androidx.navigationevent:navigationevent-compose:1.1.0")
    testImplementation("com.google.zxing:core:3.6.0")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.compose.ui:ui-test-desktop:1.13.0")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--enable-preview", "--enable-native-access=ALL-UNNAMED")
    // Drawn without a graphics card or a screen, into pictures to look at.
    environment("SKIKO_RENDER_API", "SOFTWARE")
    // The window shows them.
    dependsOn("licences")
    systemProperty("pictures", layout.buildDirectory.dir("pictures").get().asFile.path)
    inputs.files(rootDir.resolve("sample/computer.ts"), fileTree(rootDir.resolve("../session-core")) { include("dist/app-core.cjs", "test/fake-daemon.ts") })
        .withPropertyName("sessionCore").withPathSensitivity(PathSensitivity.RELATIVE)
}

/**
 * The icon of the Android app as an .ico, and one picture for each size for the window. An Android icon shows the middle
 * 72 of its 108 units, and the system rounds it.
 */
val icon by tasks.registering {
    val drawables = rootDir.resolve("../android/preview/src/main/res/drawable")
    inputs.dir(drawables).withPathSensitivity(PathSensitivity.RELATIVE)
    val made = layout.buildDirectory.dir("icon")
    outputs.dir(made)
    doLast {
        fun find(file: String, what: String) = Regex(what).findAll(drawables.resolve(file).readText()).map { it.groupValues.drop(1) }.toList()
        val ground = Color.decode(find("ic_launcher_background.xml", "android:color=\"(#\\w{6})\"").single()[0])
        val tiles = find("ic_launcher_foreground.xml", "M(\\d+),(\\d+)h(\\d+)v(\\d+)h-\\d+z").map { it.map(String::toDouble) }
        check(tiles.size == 4) { "The icon of the Android app has other shapes now: draw them here too." }
        val sizes = listOf(16, 20, 24, 32, 40, 48, 64, 256)
        val pictures = sizes.map { size ->
            BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB).also { image ->
                val pen = image.createGraphics()
                pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val unit = size / 72.0
                pen.color = ground
                pen.fill(RoundRectangle2D.Double(0.0, 0.0, size.toDouble(), size.toDouble(), 28 * unit, 28 * unit))
                pen.color = Color.WHITE
                // On whole pixels, or the small ones are blurred.
                fun at(place: Double) = Math.round((place - 18) * unit).toDouble()
                for ((x, y, width, height) in tiles) pen.fill(Rectangle2D.Double(at(x), at(y), at(x + width) - at(x), at(y + height) - at(y)))
                pen.dispose()
            }
        }
        val folder = made.get().asFile
        fun png(image: BufferedImage) = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        // The small ones as bitmaps, which every part of Windows reads: colours from the bottom up, and an empty mask.
        fun bitmap(image: BufferedImage): ByteArray {
            val size = image.width
            val mask = (size + 31) / 32 * 4 * size
            val bytes = buffer(40 + 4 * size * size + mask).putInt(40).putInt(size).putInt(2 * size).putShort(1).putShort(32).putInt(0).putInt(4 * size * size + mask).putInt(0).putInt(0).putInt(0).putInt(0)
            for (y in size - 1 downTo 0) for (x in 0 until size) bytes.putInt(image.getRGB(x, y))
            return bytes.array()
        }
        val images = pictures.map { if (it.width < 256) bitmap(it) else png(it) }
        val head = buffer(6 + 16 * images.size).putShort(0).putShort(1).putShort(images.size.toShort())
        var place = head.capacity()
        for ((size, bytes) in sizes.zip(images)) {
            head.put(size.toByte()).put(size.toByte()).put(0).put(0).putShort(1).putShort(32).putInt(bytes.size).putInt(place)
            place += bytes.size
        }
        folder.resolve("ai-hub-preview.ico").writeBytes(images.fold(head.array()) { all, next -> all + next })
        for (picture in pictures) folder.resolve("icon-${picture.width}.png").writeBytes(png(picture))
    }
}

tasks.processResources { from(icon) { include("*.png") } }

extra["licencesOf"] = "runtimeClasspath"
apply(from = "../../compose/licences/licences.gradle.kts")

// `dist` puts the app into a folder: our jars, a Java runtime of Microsoft's signed files, the app core, and a
// sample computer to try it with. No program of ours is in it, since Smart App Control can block unsigned ones.
// Node is not in it either: the app takes the installed one. -Pto=<folder> chooses the place; the class archive is
// made for that place, so the folder cannot be moved.
val target = file(providers.gradleProperty("to").getOrElse(layout.buildDirectory.dir("dist").get().asFile.path))
val sessionCore = rootDir.resolve("../session-core")
val jdk = javaToolchains.launcherFor(java.toolchain).map { it.metadata.installationPath.asFile }

val libraries by tasks.registering(Sync::class) {
    into(target.resolve("lib"))
    // Different libraries come under the same file name.
    var number = 0
    from(tasks.jar, configurations.runtimeClasspath)
    rename { "%02d-%s".format(number++, it) }
}

val core by tasks.registering(Copy::class) {
    into(target.resolve("core"))
    from(sessionCore.resolve("dist")) { include("app-core.cjs", "NOTICES.txt") }
    from(tasks.named("licences"))
    doFirst { check(sessionCore.resolve("dist/app-core.cjs").exists()) { "Run `pnpm install` and `pnpm run bundle` in session-core first." } }
}

/** For the entry in the Start menu. */
val shortcutIcon by tasks.registering(Copy::class) {
    from(icon) { include("*.ico") }
    into(target)
}

// -Pbezier=<program>: the Bézier interface, a .NET program built elsewhere, given as its .dll with all it needs beside
// it. Without it the app has only Compose.
val bezier = providers.gradleProperty("bezier").orNull?.let(::file)

val outside by tasks.registering(Copy::class) {
    onlyIf { bezier != null }
    if (bezier != null) from(bezier.parentFile)
    into(target.resolve("bezier"))
    doFirst { check(bezier!!.isFile) { "$bezier is missing." } }
}

val sample by tasks.registering(Exec::class) {
    val source = rootDir.resolve("sample/computer.ts")
    val made = target.resolve("core/sample-computer.cjs")
    inputs.files(source, sessionCore.resolve("test/fake-daemon.ts"))
    outputs.file(made)
    commandLine("node", sessionCore.resolve("node_modules/esbuild/bin/esbuild"), source, "--bundle", "--platform=node", "--format=cjs", "--target=node22", "--log-level=warning", "--outfile=$made")
}

val runtime by tasks.registering(Exec::class) {
    val made = target.resolve("runtime")
    outputs.dir(made)
    doFirst { made.deleteRecursively() }
    // java.logging, java.net.http and jdk.accessibility are for Compose. jdk.management tells the free memory.
    commandLine(
        jdk.get().resolve("bin/jlink"), "--add-modules", "java.desktop,java.logging,java.management,java.net.http,jdk.accessibility,jdk.management,jdk.unsupported",
        "--no-header-files", "--no-man-pages", "--generate-cds-archive", "--output", made,
    )
}

val startFiles by tasks.registering {
    dependsOn(libraries)
    val files = listOf("start.args", "start-sample.cmd").map(target::resolve)
    // The day and the commit it is built from; "changed" when the files are not those of the commit.
    val version = runCatching { providers.exec { commandLine("git", "log", "-1", "--format=%cs, %h") }.standardOutput.asText.get().trim() +
        if (providers.exec { commandLine("git", "status", "--porcelain") }.standardOutput.asText.get().isBlank()) "" else ", changed" }.getOrDefault("unknown")
    outputs.files(files)
    outputs.upToDateWhen { false }
    doLast {
        fun quoted(file: File) = "\"${file.path.replace("\\", "\\\\")}\""
        val jars = target.resolve("lib").listFiles()!!.sorted().joinToString(File.pathSeparator) { it.path.replace("\\", "\\\\") }
        files[0].writeText(
            """
            -Xmx256m -XX:+UseSerialGC
            --enable-preview --enable-native-access=ALL-UNNAMED
            -Dai.hub.files=${quoted(target.resolve("core"))}
            "-Dai.hub.version=$version"
            ${if (bezier == null) "# no other interface" else "-Dai.hub.bezier=${quoted(target.resolve("bezier/${bezier.name}"))}"}
            -Dskiko.data.path=${quoted(target.resolve("skiko"))}
            -cp "$jars"
            """.trimIndent() + "\n",
        )
        files[1].writeText("@start \"\" \"%~dp0runtime\\bin\\javaw.exe\" \"-XX:SharedArchiveFile=%~dp0app.jsa\" \"@%~dp0start.args\" ai.hub.desktop.MainKt --sample\r\n")
    }
}

/** The classes one start needs, ready to be loaded: makes the start about twice as fast. */
val classArchive by tasks.registering(Exec::class) {
    dependsOn(libraries, core, outside, sample, runtime, startFiles, shortcutIcon)
    val made = target.resolve("app.jsa")
    val home = temporaryDir.resolve("home")
    inputs.dir(target.resolve("lib"))
    outputs.file(made)
    // A start that fails leaves an empty window open, which would hold the build.
    timeout.set(Duration.ofMinutes(2))
    doFirst { made.delete() }
    // Drawn without the graphics card, so it also works where there is no screen.
    commandLine(
        target.resolve("runtime/bin/java"), "@${target.resolve("start.args")}", "-XX:ArchiveClassesAtExit=$made", "-Dskiko.renderApi=SOFTWARE", "-Dai.hub.home=$home",
        "ai.hub.desktop.MainKt", "--sample", "--once",
    )
}

tasks.register("dist") { dependsOn(classArchive) }
