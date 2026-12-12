plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing comes from environment variables set by the release workflow
// (GitHub secrets). No signing key lives in this repository.
val releaseStore = System.getenv("STEALTHPDF_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "com.stealthpdf.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.stealthpdf.android"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        // Test builds use the build machine's own throwaway debug key (made fresh on each
        // CI run), so nobody can sign an "update" for an installed test build.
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
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    constraints {
        // PdfBox-Android 2.0.27.0 asks for Bouncy Castle 1.72, which has known security fixes
        // missing. Its encryption code works unchanged with current releases.
        for (bc in listOf("bcprov", "bcpkix", "bcutil")) {
            implementation("org.bouncycastle:$bc-jdk15to18:1.87") { because("security fixes since 1.72") }
        }
    }
}
