import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// ---------------------------------------------------------------------------
// Native TTS libraries
//
// sherpa-onnx (neural TTS runtime, Apache-2.0) and piper-phonemize (espeak-ng
// based grapheme-to-phoneme, GPL-3.0) are published as prebuilt AARs on GitHub
// Releases, not on Maven Central. `fetchNativeLibs` downloads them into app/libs
// and verifies their SHA-256 so the build is reproducible and tamper-evident.
// It runs automatically before every build; you can also run it by hand.
// ---------------------------------------------------------------------------
val sherpaOnnxVersion = "2.0.3"
val piperPhonemizeVersion = "1.6.1"

data class NativeAar(val fileName: String, val url: String, val sha256: String)

val nativeAars = listOf(
    NativeAar(
        fileName = "sherpa-onnx-$sherpaOnnxVersion.aar",
        url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/" +
            "v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar",
        sha256 = "4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50",
    ),
    NativeAar(
        fileName = "piper-phonemize-$piperPhonemizeVersion.aar",
        url = "https://github.com/csukuangfj/piper-phonemize/releases/download/" +
            "v$piperPhonemizeVersion/piper-phonemize-$piperPhonemizeVersion.aar",
        sha256 = "e8cf1b31c85a199f3258144bc5c4c23b1ce942c3e5ed7fea7dd0d4227980e285",
    ),
)
val libsDir = layout.projectDirectory.dir("libs")

fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val fetchNativeLibs by tasks.registering {
    group = "setup"
    description = "Downloads and verifies the sherpa-onnx and piper-phonemize AARs into app/libs."
    outputs.files(nativeAars.map { libsDir.file(it.fileName) })
    doLast {
        nativeAars.forEach { aar ->
            val target = libsDir.file(aar.fileName).asFile
            if (target.exists() && sha256Of(target) == aar.sha256) return@forEach
            logger.lifecycle("Downloading ${aar.url}")
            target.parentFile.mkdirs()
            val tmp = File(target.parentFile, "${aar.fileName}.part")
            val connection = URI(aar.url).toURL().openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            try {
                if (connection.responseCode != 200) {
                    throw GradleException("HTTP ${connection.responseCode} while downloading ${aar.url}")
                }
                connection.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            } finally {
                connection.disconnect()
            }
            val actual = sha256Of(tmp)
            if (actual != aar.sha256) {
                tmp.delete()
                throw GradleException(
                    "Checksum mismatch for ${aar.fileName}: expected ${aar.sha256}, got $actual. " +
                        "If you deliberately upgraded the version, update the sha256 in app/build.gradle.kts.",
                )
            }
            if (!tmp.renameTo(target)) throw GradleException("Could not move $tmp to $target")
        }
    }
}

// espeak-ng ships ~110 language dictionaries (~19 MB). We only speak English, so
// all `*_dict` files are dropped from the APK via `ignoreAssetsPattern` below,
// and the English dictionary is re-added under a name the pattern doesn't match.
// EspeakDataInstaller renames it back when it unpacks the data on first launch.
val generatedAssetsDir = layout.buildDirectory.dir("generated/espeakAssets")
val extractEnglishEspeakDict by tasks.registering(Copy::class) {
    group = "setup"
    description = "Copies espeak-ng's English dictionary out of the piper-phonemize AAR."
    dependsOn(fetchNativeLibs)
    from(zipTree(libsDir.file("piper-phonemize-$piperPhonemizeVersion.aar"))) {
        include("assets/espeak-ng-data/en_dict")
        eachFile { path = "espeak-ng-data-en/en_dict.bin" }
    }
    includeEmptyDirs = false
    into(generatedAssetsDir)
}

tasks.named("preBuild") { dependsOn(extractEnglishEspeakDict) }

android {
    namespace = "io.github.pdftts"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.pdftts"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            val abis = (findProperty("pdftts.abis") as String?)
                ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64")
            abiFilters += abis
        }
        buildConfigField("String", "SHERPA_ONNX_VERSION", "\"$sherpaOnnxVersion\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the debug key so `assembleRelease` yields an installable APK
            // out of the box. Replace with your own signingConfig before publishing.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets["main"].assets.srcDir(generatedAssetsDir)

    androidResources {
        // AGP's default pattern plus `!*_dict` (drops non-English espeak dictionaries).
        ignoreAssetsPattern =
            "!.svn:!.git:!.ds_store:!*.scc:.*:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~:!*_dict"
    }

    packaging {
        jniLibs {
            // The JNI bridge only needs libonnxruntime.so + libsherpa-onnx-jni.so.
            // The C / C++ API libraries are for other language bindings.
            excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
            // Compress native libraries inside the APK: the APK is ~50% smaller to
            // download/sideload at the cost of a one-time extraction on install.
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Prebuilt native TTS stack (see fetchNativeLibs above).
    implementation(files(nativeAars.map { libsDir.file(it.fileName) }))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)

    // PDF text extraction (Apache PDFBox port for Android, Apache-2.0).
    implementation(libs.pdfbox.android)
    // tar.bz2 extraction for voice packs (Apache-2.0).
    implementation(libs.commons.compress)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.pdfbox.desktop)
}
