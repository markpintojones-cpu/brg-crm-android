plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ae.bathtubrepair.calls"
    compileSdk = 35
    defaultConfig {
        applicationId = "ae.bathtubrepair.calls"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("BRG_VERSION_CODE") ?: "1").toInt()
        versionName = "0.1." + (System.getenv("BRG_VERSION_CODE") ?: "1")
    }
    signingConfigs {
        // The same fixed test key as the CRM test app, so a new test build installs over the last one.
        getByName("debug") {
            storeFile = file("../../app/test-signing.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
