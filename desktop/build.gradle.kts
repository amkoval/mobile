// The core names its plugins without a version, so they come from here, in the versions of ../android/build.gradle.kts.
buildscript {
    repositories { mavenCentral() }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
        classpath("org.jetbrains.kotlin:kotlin-serialization:2.5.0")
        classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.5.0")
    }
}
