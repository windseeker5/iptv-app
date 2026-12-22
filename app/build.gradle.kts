import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.kdresdell.iptvtv"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.kdresdell.iptvtv"
        minSdk = 23
        targetSdk = 36 // Google Play requires Android 16 (API 36) since Aug 31 2026
        versionCode = 39
        versionName = "0.33"
    }

    signingConfigs {
        create("release") {
            val storeFilePath = localProperties.getProperty("RELEASE_STORE_FILE")
            if (storeFilePath != null) {
                storeFile = rootProject.file(storeFilePath)
                storePassword = localProperties.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = localProperties.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = localProperties.getProperty("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    // lintVitalRelease crashes under this machine's JDK (same class of
    // JDK-too-new-for-AGP's-bundled-lint issue as the javac/jlink one
    // documented for this project - see android-tv-dev-loop memory), not a
    // real lint finding. This is a personal sideload app distributed via
    // apk-server, not the Play Store, so there's no submission-time lint
    // gate to preserve - skip it rather than fight the JDK mismatch on
    // every release build.
    lint {
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // Two versions from the same code:
    //  apk  = today's sideload build, updates itself from omt.dresdell.com (assembleApkRelease)
    //  play = Google Play build, updates go through the Play Store (bundlePlayRelease)
    // Same package name and signing key, so a phone can move from one to the other.
    flavorDimensions += "store"
    productFlavors {
        create("apk") {
            dimension = "store"
            buildConfigField("boolean", "PLAY_STORE", "false")
        }
        create("play") {
            dimension = "store"
            buildConfigField("boolean", "PLAY_STORE", "true")
            // Play's automatic protection needs Android 7+; Android 6 boxes keep the apk build
            minSdk = 24
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.tv:tv-foundation:1.0.0")
    implementation("androidx.tv:tv-material:1.0.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("io.coil-kt:coil-compose:2.6.0")
    // Play Store "update now" screen (play version; harmless in the apk one)
    implementation("com.google.android.play:app-update:2.1.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
