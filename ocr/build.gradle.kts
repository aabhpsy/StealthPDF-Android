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

val checkOcrEngine by tasks.registering {
    val stamp = ocrOut.resolve(".stamp")
    doLast {
        if (!stamp.exists()) {
            throw GradleException("The OCR engine is not built yet. Run tools/ocr/build.sh first.")
        }
    }
}
tasks.named("preBuild") { dependsOn(checkOcrEngine) }
