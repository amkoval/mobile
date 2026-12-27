import java.time.Duration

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
    implementation("org.jetbrains.androidx.navigationevent:navigationevent-compose:1.1.0")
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
    // java.logging, java.net.http and jdk.accessibility are for Compose.
    commandLine(
        jdk.get().resolve("bin/jlink"), "--add-modules", "java.desktop,java.logging,java.management,java.net.http,jdk.accessibility,jdk.unsupported",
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
            -Dskiko.data.path=${quoted(target.resolve("skiko"))}
            -cp "$jars"
            """.trimIndent() + "\n",
        )
        files[1].writeText("@start \"\" \"%~dp0runtime\\bin\\javaw.exe\" \"-XX:SharedArchiveFile=%~dp0app.jsa\" \"@%~dp0start.args\" ai.hub.desktop.MainKt --sample\r\n")
    }
}

/** The classes one start needs, ready to be loaded: makes the start about twice as fast. */
val classArchive by tasks.registering(Exec::class) {
    dependsOn(libraries, core, sample, runtime, startFiles)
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
