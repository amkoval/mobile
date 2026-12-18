import java.util.Properties

plugins {
    id("com.android.application")
}

val firebase = Properties().apply { rootProject.file("firebase.properties").inputStream().use(::load) }
fun quoted(key: String) = "\"" + (firebase.getProperty(key) ?: "") + "\""

android {
    namespace = "ai.hub.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.hub.phone"
        minSdk = 26
        targetSdk = 36
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        buildConfigField("String", "FIREBASE_PROJECT_ID", quoted("projectId"))
        buildConfigField("String", "FIREBASE_APP_ID", quoted("appId"))
        buildConfigField("String", "FIREBASE_API_KEY", quoted("apiKey"))
        buildConfigField("String", "FIREBASE_SENDER_ID", quoted("senderId"))
        // The wake-word engine's native code: the phone is 64-bit ARM; the other ABIs would add ~30 MB.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Model files of the wake-word engine, fetched by scripts/fetch-wake-word.sh (not in Git).
    sourceSets["main"].assets.srcDir("build/kws-assets")
    // ONNX models are already compact; storing them uncompressed lets the engine read them directly.
    androidResources { noCompress += listOf("onnx") }

    buildFeatures { buildConfig = true }

    // One fixed, committed debug key (the well-known "android" password), so every CI build
    // installs over the last one on the phone. The repository is private; nothing is published.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-messaging")
    // sherpa-onnx keyword spotting (Apache 2.0), fetched by scripts/fetch-wake-word.sh.
    implementation(files("libs/sherpa-onnx.aar"))
}
