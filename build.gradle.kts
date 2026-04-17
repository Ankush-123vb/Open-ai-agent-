// ============================================================
// app/build.gradle (Kotlin DSL: build.gradle.kts)
// OpenClaw Agent — Android Build Configuration
// ============================================================

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.openclaw.agent"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.openclaw.agent"
        minSdk = 26          // Android 8+ required (O for NotificationChannel)
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        // Only build for ARM64 — avoids bloating APK
        // Add "x86_64" if you need emulator support
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled   = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            isDebuggable  = true
            isMinifyEnabled = false
        }
    }

    // ── Large Assets: Node binary + agent code ─────────────
    // Disable compression for the node binary (it's already compressed
    // and Android re-compressing it wastes time + breaks mmap)
    aaptOptions {
        noCompress += listOf("node", "js", "json")
    }

    // Split APKs by ABI to reduce download size in Play Store
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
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
        buildConfig = true
        viewBinding = true
    }
}

dependencies {
    // Core Android — minimal, no Jetpack Compose bloat
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    // Coroutines for async node process management
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // ── Node.js Mobile (optional — alternative to bundled binary) ──
    // Uncomment if using nodejs-mobile-android for the Node runtime:
    // implementation("org.nodejs:nodejs-mobile-android:0.3.0")

    // Security: EncryptedSharedPreferences for API key storage
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
}

// ── ProGuard rules (proguard-rules.pro) ───────────────────
// Add to proguard-rules.pro:
//   -keep class com.openclaw.agent.MainActivity$WebBridge { *; }
//   -keepclassmembers class * {
//       @android.webkit.JavascriptInterface <methods>;
//   }
