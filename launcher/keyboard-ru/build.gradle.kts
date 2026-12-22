import java.util.Properties

// Russian ЙЦУКЕН for the R1's keyboard (AnySoftKeyboard, «RabbitIme»): an add-on it finds by itself, enabled by
// default — the R1 has no keyboard settings screen to switch a layout on. Layout after the AnySoftKeyboard
// Russian pack (Apache-2.0), without its dictionary.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.sirruf.ember.keyboard.ru"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.sirruf.ember.keyboard.ru"
        minSdk = 33
        targetSdk = 33
        versionCode = 2
        versionName = "1.1"
    }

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
            isMinifyEnabled = true // only the receiver and the XML are needed
            // Without the release key (a fresh clone) the debug key: the pack must be signed to install at all,
            // and the launcher picks up keyboard-ru-release.apk by that name.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
}
