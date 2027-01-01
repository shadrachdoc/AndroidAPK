plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "uk.co.corpv3.receipts"
    compileSdk = 35

    defaultConfig {
        applicationId = "uk.co.corpv3.receipts"
        minSdk = 26          // Android 8.0+ : Pixel 2 onwards and almost every phone in use
        targetSdk = 35
        versionCode = 7
        versionName = "1.6"
        // Real phones only (all Pixels and ~all Android phones are ARM) - keeps the APK small
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // Fixed key so every new build installs as an update over the previous one.
    signingConfigs {
        create("corpv3") {
            storeFile = file("corpv3-receipts.keystore")
            storePassword = "corpv3receipts"
            keyAlias = "corpv3"
            keyPassword = "corpv3receipts"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("corpv3")
        }
        debug {
            signingConfig = signingConfigs.getByName("corpv3")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    lint { abortOnError = false; checkReleaseBuilds = false }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module"
            )
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")

    // Adobe-Scan-style capture: auto edge detection, crop, cleanup, multi-page PDF
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    // On-device text reading (date, shop, amount) - works offline
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    // Lossless PDF merging for the monthly report
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
