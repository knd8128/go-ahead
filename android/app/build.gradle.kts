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
        versionCode = 12
        versionName = "0.10.0"
        ndk { abiFilters += "arm64-v8a" }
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
