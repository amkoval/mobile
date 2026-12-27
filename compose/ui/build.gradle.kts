import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    kotlin("plugin.compose")
}

// The Android app compiles the same files with its own Compose (../../android/preview), so they are for Java 17 too.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    // Of it the screens use only AppLink, which ArchitectureTest checks.
    api(project(":core"))
    api("org.jetbrains.compose.material3:material3-desktop:1.13.0")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.compose.desktop:desktop-jvm-windows-x64:1.13.0")
    testImplementation("org.jetbrains.compose.ui:ui-test-desktop:1.13.0")
}

tasks.test {
    useJUnitPlatform()
    // Drawn without a graphics card or a screen.
    environment("SKIKO_RENDER_API", "SOFTWARE")
    systemProperty("pictures", layout.buildDirectory.dir("pictures").get().asFile.path)
    inputs.files(fileTree(rootDir.resolve("../session-core/contract/app"))).withPropertyName("contract").withPathSensitivity(PathSensitivity.RELATIVE)
}
