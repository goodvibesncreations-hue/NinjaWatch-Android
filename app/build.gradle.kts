plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Each GitHub build gets a higher version number so new APKs install over old ones.
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.ninjawatch.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ninjawatch.app"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // One fixed key, so every build installs over the last one and keeps its
    // settings. It is in the repository, which means anyone could sign an
    // update with it: before selling, move it to a GitHub secret (README).
    signingConfigs {
        getByName("debug") {
            storeFile = file("ninjawatch.keystore")
            storePassword = "ninjawatch"
            keyAlias = "ninjawatch"
            keyPassword = "ninjawatch"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    // rtl_433 ships as a native "library" (jniLibs/*/librtl433.so) that the
    // app runs as a program, so it has to be unpacked onto the device.
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
        lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
