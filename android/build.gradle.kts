// AGP and KGP must sit in the same (root) class loader. AGP is only put on the classpath when
// the Android SDK is there (see settings.gradle.kts), so the core also builds without Google Maven.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
        classpath("org.jetbrains.kotlin:kotlin-serialization:2.5.0")
        if (rootProject.findProject(":app") != null || gradle.startParameter.taskNames.any { it.startsWith(":app") || it.startsWith(":preview") }) {
            classpath("com.android.tools.build:gradle:9.5.0")
            classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.5.0")
        }
    }
}
