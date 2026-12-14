plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing comes from environment variables set by the release workflow
// (GitHub secrets). No signing key lives in this repository.
val releaseStore = System.getenv("STEALTHPDF_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }

// The one place to change the version. Google Play also needs a whole number that grows with
// every upload; it is worked out from this (1.2.3 becomes 10203).
val appVersion = "0.1.0"
val appVersionCode = appVersion.split(".").map { it.toInt() }.let { (major, minor, patch) ->
    require(minor < 100 && patch < 100) { "Keep minor and patch below 100" }
    major * 10000 + minor * 100 + patch
}

android {
    namespace = "com.stealthpdf.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.stealthpdf.android"
        minSdk = 24
        // Google Play asks new apps and updates to target Android 16 (API 36).
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
    }

    signingConfigs {
        // Test builds use the build machine's own throwaway debug key. The published test build
        // is then signed again in CI with a fixed test key kept only as repository secrets
        // (see .github/workflows/ci.yml), so it updates in place. That key signs only the
        // separate "StealthPDF Test" app (.test package), never a release.
        if (releaseStore != null) {
            create("release") {
                storeFile = releaseStore
                storePassword = System.getenv("STEALTHPDF_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("STEALTHPDF_KEY_ALIAS")
                keyPassword = System.getenv("STEALTHPDF_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseStore != null) signingConfig = signingConfigs.getByName("release")
        }
        getByName("debug") {
            // Test builds install beside the real app and never share its data.
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
        }
    }

    sourceSets {
        getByName("main") {
            // Built-in OCR languages (English and Nepali), from tools/ocr/build.sh.
            assets.srcDir(rootProject.file("third_party/out/assets"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module"
            )
        }
    }

    dependenciesInfo {
        // F-Droid asks apps not to embed Google's dependency metadata block.
        includeInApk = false
        includeInBundle = false
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":ocr"))
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    constraints {
        // PdfBox-Android 2.0.27.0 asks for Bouncy Castle 1.72, which has known security fixes
        // missing. Its encryption code works unchanged with current releases.
        for (bc in listOf("bcprov", "bcpkix", "bcutil")) {
            implementation("org.bouncycastle:$bc-jdk15to18:1.87") { because("security fixes since 1.72") }
        }
    }
}
