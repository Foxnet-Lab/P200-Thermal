import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
}

// Load signing config from keystore.properties (gitignored) if present.
// Falls back to env vars for CI builds. If neither is set, release builds fall
// back to the debug key so the APK still installs.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        FileInputStream(keystorePropsFile).use { load(it) }
    }
}

fun thermalSigningValue(propKey: String, envKey: String): String? =
    keystoreProps.getProperty(propKey) ?: System.getenv(envKey)

android {
    namespace = "io.github.libuvc.example"
    compileSdk = 36
    // Pin the NDK so that every machine, and CI, builds the native code with
    // the same compiler.
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "live.foxnet.thermal"
        // Android 11, for AImageDecoder, which decodes MJPEG.
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        create("release") {
            val storeFilePath = thermalSigningValue("storeFile", "SIGNING_STORE_FILE")
            val storePass     = thermalSigningValue("storePassword", "SIGNING_STORE_PASSWORD")
            val alias         = thermalSigningValue("keyAlias", "SIGNING_KEY_ALIAS")
            val keyPass       = thermalSigningValue("keyPassword", "SIGNING_KEY_PASSWORD")

            if (storeFilePath != null && storePass != null && alias != null && keyPass != null) {
                storeFile = rootProject.file(storeFilePath)
                storePassword = storePass
                keyAlias = alias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            // Debug builds compile the native code without optimisation. Sign
            // release builds with the configured release key when present;
            // otherwise the debug key, so that they install as they are.
            val cfg = signingConfigs.getByName("release")
            signingConfig = if (cfg.storeFile != null) cfg else signingConfigs.getByName("debug")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }
}
