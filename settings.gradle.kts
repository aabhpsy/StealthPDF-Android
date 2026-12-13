pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    // Versions live here so each module only resolves the plugins it applies.
    plugins {
        id("com.android.application") version "8.10.1"
        id("com.android.library") version "8.10.1"
        id("org.jetbrains.kotlin.android") version "2.0.21"
        id("org.jetbrains.kotlin.jvm") version "2.0.21"
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "StealthPDF-Android"
include(":core")
// The Android app module needs the Android SDK. Set -PcoreOnly=true to build and test
// the plain Kotlin engine on a machine without it.
if (providers.gradleProperty("coreOnly").orNull != "true") {
    include(":app")
    include(":ocr")
}
