pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "ai-hub-desktop"

// A build of its own, so the Android build never loads Compose for the desktop. The core is the one of the phone app.
include(":core", ":ui", ":host", ":app")
project(":core").projectDir = file("../android/core")
project(":ui").projectDir = file("../compose/ui")
