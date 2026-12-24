import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    // AGP 9 compiles Kotlin itself; only the Compose compiler plugin is separate.
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.liveratti.digausted"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.liveratti.digausted"
        // 31: the BLUETOOTH_SCAN/CONNECT runtime permissions and foreground-service types.
        minSdk = 31
        targetSdk = 37
        versionCode = 14
        versionName = "0.12.0"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
    }

    // libopus for the speech gate (ADR 0007); CMake downloads its source, pinned by hash.
    ndkVersion = "29.0.14206865"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    signingConfigs {
        // Every published APK carries this machine's default key; a different one would not
        // install over them, and the Drive OAuth client is tied to it (ADR 0001).
        create("published") {
            storeFile = file(System.getProperty("user.home") + "/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        // ⚠️ What users install is `assembleRelease` (0.12.0). Up to 0.11.0 it was the debug APK:
        // `adb run-as` could read the recordings of a phone with USB debugging on, and Android
        // does not optimize a debuggable app. No shrinking: sherpa-onnx is reached by JNI.
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("published")
        }
    }

    buildFeatures { compose = true }

    // The speech model (ADR 0004) rides in the APK's assets when `fetch-model.sh` has put it in
    // `model-assets/`; stored uncompressed so the one-time copy to private storage is a plain read.
    sourceSets.getByName("main").assets.srcDir("../model-assets")
    androidResources { noCompress += listOf("onnx", "txt") }

    packaging {
        // Only the JNI library and onnxruntime are used; the C and C++ API libraries are not.
        jniLibs.excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    // Only AuthorizationClient, for the optional copy to the user's own Drive; uploads are plain HTTPS.
    implementation(libs.play.services.auth)
    // sherpa-onnx v2.0.3 release AAR (Parakeet + Silero VAD); not in git, see android/README.md.
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
