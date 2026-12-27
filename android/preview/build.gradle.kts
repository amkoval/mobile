plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// AI Hub Preview: the new interface as an app of its own, beside today's app (../app) and without its phone functions.
android {
    namespace = "ai.hub.preview"
    // The newest Compose needs it. It changes nothing on the phone; targetSdk does.
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "ai.hub.preview"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
    }
    // The screens and the windows of the host, the same files as on Windows.
    sourceSets["main"].kotlin.directories += listOf("../../compose/ui/src/main/kotlin", "../../compose/host/src/main/kotlin")
    sourceSets["main"].assets.srcDir("build/session-core-assets")
    sourceSets["main"].assets.srcDir("build/licences")

    // The shared test key, as in ../app/build.gradle.kts: each published build installs over the last.
    val testKeyStore = file(System.getenv("ANDROID_TEST_KEYSTORE")?.takeIf { it.isNotEmpty() } ?: "${System.getProperty("user.home")}/.android/akm-test.keystore")
    signingConfigs {
        getByName("debug") {
            if (testKeyStore.isFile) {
                storeFile = testKeyStore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }
    buildTypes { release { signingConfig = signingConfigs.getByName("debug") } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

extra["sessionCore"] = "app-core.html app-core.js NOTICES.txt"
apply(from = "../host/session-core.gradle.kts")
extra["licencesOf"] = "releaseRuntimeClasspath"
apply(from = "../../compose/licences/licences.gradle.kts")
tasks.named("preBuild") { dependsOn("licences") }

dependencies {
    implementation(project(":core"))
    implementation(project(":host"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
