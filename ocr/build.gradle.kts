import java.security.MessageDigest

// The offline OCR engine: Tesseract 5 through the Tesseract4Android bindings (Apache 2.0).
// Its sources and native libraries are not kept in this repository. tools/ocr/build.sh
// fetches them at a pinned commit, builds them and puts the result in third_party/out.
plugins {
    id("com.android.library")
}

val ocrOut = rootProject.file("third_party/out")

android {
    namespace = "cz.adaptech.tesseract4android"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
    }

    sourceSets {
        getByName("main") {
            java.srcDir(ocrOut.resolve("java"))
            jniLibs.srcDir(ocrOut.resolve("jniLibs"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // Upstream code. Lint still runs on the app that uses it.
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // Annotations only (no Kotlin). Same version upstream uses.
    compileOnly("androidx.annotation:annotation:1.3.0")
}

// The build script writes its own SHA-256 into .stamp, so a changed script (new engine
// commit or language files) means the build in third_party/out is out of date.
val checkOcrEngine by tasks.registering {
    val stamp = ocrOut.resolve(".stamp")
    val script = rootProject.file("tools/ocr/build.sh")
    doLast {
        if (!stamp.exists()) {
            throw GradleException("The OCR engine is not built yet. Run tools/ocr/build.sh first.")
        }
        val want = MessageDigest.getInstance("SHA-256").digest(script.readBytes())
            .joinToString("") { "%02x".format(it) }
        if (stamp.readText().trim() != want) {
            throw GradleException("The OCR engine in third_party/out is out of date. Run tools/ocr/build.sh again.")
        }
    }
}
tasks.named("preBuild") { dependsOn(checkOcrEngine) }
