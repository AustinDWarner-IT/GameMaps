import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.austin.gamemaps"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.austin.gamemaps"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.2"

        // Put `tomtom.key=YOUR_KEY` in local.properties (not committed). Blank = no traffic, OSRM routing.
        val localProps = Properties().apply {
            val f = rootProject.file("local.properties")
            if (f.exists()) f.inputStream().use { load(it) }
        }
        buildConfigField("String", "TOMTOM_KEY", "\"${localProps.getProperty("tomtom.key", "")}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Personal sideload build: sign release with the debug key.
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Android Auto (Car App Library)
    implementation("androidx.car.app:app:1.8.0")
    implementation("androidx.car.app:app-projected:1.8.0")

    // MapLibre (open-source map renderer, no API key)
    implementation("org.maplibre.gl:android-sdk:11.8.0")
    // The network client MapLibre already uses, so saved map areas can answer its requests.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for unit tests (Android's copy is a stub off-device).
    testImplementation("org.json:json:20240303")
}
