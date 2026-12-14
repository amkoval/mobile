// KGP sits in the root class loader, so the core module and the Android app's built-in Kotlin
// use the same version. AGP is applied in app/ only, so the core builds without Google's Maven.
plugins {
    kotlin("jvm") version "2.5.0" apply false
}
