import java.util.Properties

plugins {
    id("com.android.application")
}

val firebase = Properties().apply { rootProject.file("firebase.properties").inputStream().use(::load) }
val adminCertificate: String = Properties().apply { rootProject.file("admin.properties").inputStream().use(::load) }.getProperty("certificateSha256").orEmpty()
fun certificate(value: String): String {
    require(value.isEmpty() || Regex("[0-9a-fA-F]{64}").matches(value)) { "The certificate of AI Hub Admin is a SHA-256 of 64 hex digits." }
    return "\"${value.lowercase()}\""
}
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
        buildConfigField("String", "UPDATE_SOURCE", "\"https://github.com/amkoval/mobile/releases/download/android-latest/ai-hub-phone.apk.json\"")
        // The wake-word engine's native code: the phone is 64-bit ARM; the other ABIs would add ~30 MB.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Model files of the wake-word engine, fetched by scripts/fetch-wake-word.sh (not in Git).
    sourceSets["main"].assets.srcDir("build/kws-assets")
    // ONNX models are already compact; storing them uncompressed lets the engine read them directly.
    androidResources { noCompress += listOf("onnx") }

    buildFeatures { buildConfig = true }

    // The screen tests draw the real views, so they need the resources.
    testOptions { unitTests { isIncludeAndroidResources = true } }

    // One shared test key (the well-known "android" password, the same key as the akm test builds), so every
    // build installs over the last one on the phone. It is not in this repository: CI decodes the secret
    // ANDROID_TEST_KEYSTORE_BASE64 into the file that ANDROID_TEST_KEYSTORE names; locally it is
    // ~/.android/akm-test.keystore. Without either, the SDK's own debug key signs, and the APK does not install
    // over the published builds.
    val testKeyStore = file(
        System.getenv("ANDROID_TEST_KEYSTORE")?.takeIf { it.isNotEmpty() }
            ?: "${System.getProperty("user.home")}/.android/akm-test.keystore"
    )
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
    buildTypes {
        debug {
            buildConfigField("String", "ADMIN_CERTIFICATE", certificate(System.getenv("ADMIN_TEST_CERTIFICATE")?.takeIf { it.isNotEmpty() } ?: adminCertificate))
        }
        release {
            buildConfigField("String", "ADMIN_CERTIFICATE", certificate(adminCertificate))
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

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
