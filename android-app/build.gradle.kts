import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Same release keystore as the TV app (see its build.gradle.kts), so both
// APKs come from the one stable signing key.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.kdresdell.iptvtv.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.kdresdell.iptvtv.phone"
        minSdk = 23
        targetSdk = 36 // Google Play requires Android 16 (API 36) since Aug 31 2026
        versionCode = 22
        versionName = "0.22"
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

    // Same JDK-vs-bundled-lint crash as the TV app; sideloaded, no Play
    // Store lint gate to keep.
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
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.5.0")
    implementation("androidx.media3:media3-ui:1.5.0")
    // Prebuilt FFmpeg audio decoder (Jellyfin's build of Media3's ffmpeg
    // extension) - see buildPlayer in PlayerScreen.kt. Version must match
    // the media3 version above; there is no 1.4.x build, hence media3 1.5.0.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")
    implementation("io.coil-kt:coil-compose:2.6.0")
    // Google Cast (Chromecast / Google TV) - the Cast button in the player.
    // appcompat because the Cast device picker is an AppCompat dialog.
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    implementation("com.google.android.gms:play-services-cast-framework:21.5.0")
    // Play Store "update now" screen (play version; harmless in the apk one)
    implementation("com.google.android.play:app-update:2.1.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
