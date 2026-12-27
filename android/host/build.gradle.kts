plugins {
    id("com.android.library")
}

// What the preview's host needs of Android: the hidden web view of a core, and the Keystore.
android {
    namespace = "ai.hub.phone.host"
    compileSdk = 36
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // The apps bring the core they need; the tests need both.
    sourceSets["androidTest"].assets.srcDir("build/session-core-assets")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

extra["sessionCore"] = "session-core.html session-core.js app-core.html app-core.js NOTICES.txt"
apply(from = "session-core.gradle.kts")

dependencies {
    api(project(":core"))
    implementation("androidx.webkit:webkit:1.18.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
