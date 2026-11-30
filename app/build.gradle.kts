plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing comes from GitHub secrets (never stored in the code). Without them only the test (debug) APK is built.
val ks = System.getenv("BRG_KEYSTORE_FILE")

android {
    namespace = "ae.bathtubrepair.crm"
    compileSdk = 35

    defaultConfig {
        applicationId = "ae.bathtubrepair.crm"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("BRG_VERSION_CODE") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("BRG_VERSION_CODE") ?: "1")
        // The address the app opens on first start. Empty = ask on first start.
        buildConfigField("String", "DEFAULT_SERVER", "\"" + (System.getenv("BRG_DEFAULT_SERVER") ?: "") + "\"")
    }

    signingConfigs {
        // Test builds: one fixed test key (Android's standard test password), so each new test build installs over
        // the last one. Not used for the Play Store, which has its own secret key.
        getByName("debug") {
            storeFile = file("test-signing.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (ks != null) {
            create("release") {
                storeFile = file(ks)
                storePassword = System.getenv("BRG_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("BRG_KEY_ALIAS")
                keyPassword = System.getenv("BRG_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (ks != null) signingConfig = signingConfigs.getByName("release")
            resValue("string", "app_name", "BRG CRM")
        }
        debug {
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
            resValue("string", "app_name", "BRG CRM Test")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")
}
