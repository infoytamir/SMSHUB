plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.amir.otphub"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.amir.otphub"
        minSdk = 24
        targetSdk = 34
        versionCode = 34
        versionName = "1.9.5"
    }

    // Stable signing so updates install over the previous build instead of
    // failing with "App not installed" (each CI run used to generate a fresh
    // debug key). The keystore is supplied by CI as an encrypted secret.
    val stableKeystorePath = System.getenv("KEYSTORE_PATH")
    val stableKeystore = if (!stableKeystorePath.isNullOrBlank()) file(stableKeystorePath) else null
    val hasStableSigning = stableKeystore != null &&
        stableKeystore.exists() && stableKeystore.length() > 0

    signingConfigs {
        if (hasStableSigning) {
            create("stable") {
                storeFile = stableKeystore
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            if (hasStableSigning) signingConfig = signingConfigs.getByName("stable")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            if (hasStableSigning) signingConfig = signingConfigs.getByName("stable")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = false
    }

    // Keep CI from failing the release build on lint warnings.
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.emoji2:emoji2:1.5.0")
}
