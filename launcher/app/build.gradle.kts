import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.sirruf.ember"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.sirruf.ember"
        // R1: system Android 13 (SDK 33) on Rabbit vendor Android 12. GSI may be 13 or 14.
        minSdk = 33
        targetSdk = 33
        // Release numbers: ./gradlew assembleRelease -PemberCode=2 -PemberName=0.1.1 (server takes only higher codes)
        versionCode = (project.findProperty("emberCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("emberName") as String?) ?: "0.1.0"
        // R1 (MT6765) and the Apple-silicon emulator are both arm64; other ABIs would add ~70 MB.
        ndk { abiFilters += "arm64-v8a" }
        // The server a bare pairing code goes to (-Pr1Server=https://… or launcher/gradle.properties). Empty: QR or CODE@host only.
        buildConfigField("String", "R1_SERVER", "\"${project.findProperty("r1Server") ?: ""}\"")
    }

    // Models are read through AssetManager by native code: keep them uncompressed.
    androidResources { noCompress += "onnx" }

    // Release key for the system image (priv-app updates must match it): ../../keys, never in git.
    val keyProps = rootProject.file("../keys/keystore.properties")
    signingConfigs {
        if (keyProps.exists()) create("release") {
            val p = Properties().apply { keyProps.inputStream().use { load(it) } }
            storeFile = file(p.getProperty("storeFile"))
            storePassword = p.getProperty("storePassword")
            keyAlias = p.getProperty("keyAlias")
            keyPassword = p.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    // The English and Russian Piper voices (src/voices) go into the APK unless -PbundleVoices=false: public releases
    // leave them out (their training data has no clear licence to pass on) and the R1 fetches them (speech/VoicePack).
    if ((project.findProperty("bundleVoices") as String?)?.toBoolean() != false) {
        sourceSets.getByName("main").assets.srcDir("src/voices/assets")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// The Russian keyboard pack (module :keyboard-ru) rides inside the launcher as an asset; the launcher installs it.
abstract class KeyboardPackTask : DefaultTask() {
    @get:InputFile abstract val apk: RegularFileProperty
    @get:OutputDirectory abstract val out: DirectoryProperty
    @TaskAction fun copy() { apk.get().asFile.copyTo(out.get().file("keyboard-ru.apk").asFile, overwrite = true) }
}

androidComponents {
    onVariants { v ->
        val t = tasks.register<KeyboardPackTask>("${v.name}KeyboardPack") {
            dependsOn(":keyboard-ru:assembleRelease")
            apk.set(rootProject.layout.projectDirectory.file("keyboard-ru/build/outputs/apk/release/keyboard-ru-release.apk"))
        }
        v.sources.assets?.addGeneratedSourceDirectory(t, KeyboardPackTask::out)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.hls)
    // sherpa-onnx 1.13.8 (Apache-2.0): on-device streaming ASR and Piper TTS (2.x dropped the built-in espeak phonemizer): github.com/k2-fsa/sherpa-onnx/releases
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))
    // android.os.UpdateEngine (@SystemApi): signatures only, the device has the classes (stubs/build.sh)
    compileOnly(files("libs/systemapi-stubs.jar"))
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
