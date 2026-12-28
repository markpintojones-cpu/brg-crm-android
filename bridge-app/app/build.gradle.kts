plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ae.bathtubrepair.merge"
    compileSdk = 35
    defaultConfig {
        applicationId = "ae.bathtubrepair.merge"
        minSdk = 29
        targetSdk = 35
        versionCode = (System.getenv("BRG_VERSION_CODE") ?: "1").toInt()
        versionName = "0.1." + (System.getenv("BRG_VERSION_CODE") ?: "1")
        buildConfigField("String", "HOST", "\"https://bathtubrepair.ae\"")
        manifestPlaceholders["clear"] = "false"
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
        // Only for the automatic test on the virtual phone: talks to a pretend CRM on the build machine. Never released.
        create("smoke") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".smoke"
            buildConfigField("String", "HOST", "\"http://10.0.2.2:8099\"")
            manifestPlaceholders["clear"] = "true"
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
