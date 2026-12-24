plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.localagent"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.localagent"
        minSdk = 26
        targetSdk = 34
        versionCode = 18
        versionName = "0.6.2"
        // arm64 only: the language model needs a 64-bit phone anyway.
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild { cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release") } }
    }
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    // 0.6.0 release-signing prep: set FRIDAY_KEYSTORE (and FRIDAY_KEYSTORE_PASSWORD / FRIDAY_KEY_ALIAS /
    // FRIDAY_KEY_PASSWORD), or keystorePath etc. in a gitignored keystore.properties, and release builds
    // sign with your key. Without them the debug key is used, so CI/local APKs install exactly as before.
    val releaseKeystorePath = System.getenv("FRIDAY_KEYSTORE") ?: project.findProperty("keystorePath")?.toString() ?: ""
    val hasReleaseKeystore = releaseKeystorePath.isNotBlank() && file(releaseKeystorePath).exists()
    signingConfigs {
        create("release") {
            if (hasReleaseKeystore) {
                storeFile = file(releaseKeystorePath)
                storePassword = System.getenv("FRIDAY_KEYSTORE_PASSWORD") ?: project.findProperty("keystorePassword")?.toString()
                keyAlias = System.getenv("FRIDAY_KEY_ALIAS") ?: project.findProperty("keyAlias")?.toString() ?: "friday"
                keyPassword = System.getenv("FRIDAY_KEY_PASSWORD") ?: project.findProperty("keyPassword")?.toString()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (hasReleaseKeystore) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    androidResources { noCompress += listOf("onnx") }
    packaging { jniLibs { useLegacyPackaging = false } }
    lint { checkReleaseBuilds = false; abortOnError = false }
    testOptions { unitTests.isReturnDefaultValues = true }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Module 1: Keystore-backed vault and SQLCipher database encryption.
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("net.zetetic:sqlcipher-android:4.6.1@aar")
    implementation("androidx.sqlite:sqlite:2.4.0")
    // 0.5: background jobs (memory consolidation, backups).
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // sherpa-onnx (Piper TTS; the legacy on-device VAD/ASR classes also compile against it). Downloaded by CI; see README for local builds.
    implementation(files("libs/sherpa-onnx.aar"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
