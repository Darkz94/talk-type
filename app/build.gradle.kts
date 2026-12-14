plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// GitHub Actions passes the run number, so every build has a higher version than the last.
val ciVersionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 2

android {
    namespace = "com.darkz94.talktype"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.darkz94.talktype"
        minSdk = 26
        targetSdk = 35
        versionCode = ciVersionCode
        versionName = "0.$ciVersionCode"

        // Real phones only – keeps the download small.
        ndk {
            // 64-bit phones only (every phone from roughly 2017 on); needed for on-phone Whisper speed.
            abiFilters += listOf("arm64-v8a")
        }
    }

    // A fixed key so every build from GitHub Actions can install over the previous one
    // without uninstalling (and losing your settings). Personal sideload use only.
    signingConfigs {
        create("talktype") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            // Preview builds can be installed alongside the existing release.
            applicationIdSuffix = ".preview"
            signingConfig = signingConfigs.getByName("talktype")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("talktype")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    // On-phone Whisper (whisper.cpp), built from source.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        // Compress the native libraries inside the APK (much smaller download).
        jniLibs {
            useLegacyPackaging = true
        }
    }
    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    // Free, offline translation (language packs download once, ~30 MB each)
    implementation("com.google.mlkit:translate:17.0.3")
}

