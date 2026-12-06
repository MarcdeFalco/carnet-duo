plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.carnetduo"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.carnetduo"
        minSdk = 29
        targetSdk = 36
        // Minutes écoulées depuis le 1er janvier 2026 : toujours croissant, que l'APK
        // soit compilé par GitHub ou sur l'ordinateur (une mise à jour ne peut pas « redescendre »).
        versionCode = ((System.currentTimeMillis() / 60000L) - 29_453_760L).toInt()
        versionName = "0.1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "local")
    }

    // Clé de signature stable (fournie par la CI) pour pouvoir mettre l'appli à jour sans la désinstaller.
    val ksPath = System.getenv("CARNET_KEYSTORE")
    signingConfigs {
        if (ksPath != null) {
            create("stable") {
                storeFile = file(ksPath)
                storePassword = System.getenv("CARNET_KEYSTORE_PASSWORD")
                keyAlias = "carnet"
                keyPassword = System.getenv("CARNET_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (ksPath != null) signingConfigs.getByName("stable") else signingConfigs.getByName("debug")
        }
        debug {
            if (ksPath != null) signingConfig = signingConfigs.getByName("stable")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    val ink = "1.0.0"
    implementation("androidx.ink:ink-authoring:$ink")
    implementation("androidx.ink:ink-brush:$ink")
    implementation("androidx.ink:ink-geometry:$ink")
    implementation("androidx.ink:ink-rendering:$ink")
    implementation("androidx.ink:ink-strokes:$ink")
    implementation("androidx.ink:ink-storage:$ink")
    implementation("androidx.input:input-motionprediction:1.0.0")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
