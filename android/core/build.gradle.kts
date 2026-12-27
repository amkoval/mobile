import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

// Java 17 bytecode, which the Android app can take; any JDK 17+ builds it.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}

tasks.test {
    useJUnitPlatform()
    // Some tests read the contract of the session core and run its program.
    inputs.files(fileTree(rootDir.resolve("../session-core")) { include("contract/**/*.json", "dist/*.cjs", "test/**/*.ts") })
        .withPropertyName("sessionCore").withPathSensitivity(PathSensitivity.RELATIVE)
    // ArchitectureTest reads all sources, also those of the apps.
    inputs.files(listOf("android/app", "android/core", "android/host", "android/preview", "compose/host", "compose/ui", "desktop/app", "desktop/host").map { rootDir.resolve("../$it/src/main") })
        .withPropertyName("sources").withPathSensitivity(PathSensitivity.RELATIVE)
}
