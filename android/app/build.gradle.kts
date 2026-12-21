plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val ytdlAndroid = "0.18.1"

android {
    namespace = "com.personal.ytdownloader"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.personal.ytdownloader"
        // Android 10+ (every Samsung Galaxy from 2019 on): files go to Download/ through MediaStore
        minSdk = 29
        targetSdk = 35
        // GitHub builds pass VERSION_CODE (always rising), so every build can update the one before it
        val ciCode = System.getenv("VERSION_CODE")?.toIntOrNull()
        versionCode = ciCode ?: 3
        // Shown as 2.1, 2.2, ... (GitHub build number) so newer always looks bigger than the hand-built 1.x
        versionName = if (ciCode != null) "2.${ciCode - 10}" else "1.2"
        // Where the in-app updater looks for new versions ("owner/repo"); empty = no update button
        val repo = System.getenv("GITHUB_REPOSITORY") ?: (project.findProperty("ytdlRepo") as String?) ?: ""
        buildConfigField("String", "GITHUB_REPO", "\"$repo\"")
    }

    // One APK per processor type keeps the file small; Samsung phones use arm64-v8a.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    signingConfigs {
        create("release") {
            // A personal signing key made by build_apk.ps1 (kept next to the project, never shared)
            // Keep the keystore folder: Android only installs an update signed with the same key.
            val ks = rootProject.file("keystore/release.jks")
            val pw = rootProject.file("keystore/password.txt")
            if (ks.exists() && pw.exists()) {
                storeFile = ks
                storePassword = pw.readText().trim()
                keyAlias = "ytdl"
                keyPassword = pw.readText().trim()
            }
        }
    }

    buildTypes {
        release {
            // yt-dlp runs as bundled Python, so shrinking the Kotlin side saves little and risks breakage
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
                ?: signingConfigs.getByName("debug")
        }
    }

    packaging {
        // youtubedl-android unpacks Python/ffmpeg from its .so files, which must stay extractable
        jniLibs.useLegacyPackaging = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation("io.github.junkfood02.youtubedl-android:library:$ytdlAndroid")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ytdlAndroid")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    // Built-in player for downloaded videos and MP3s
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
}
