import java.util.Properties
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "app.omisaur.ear"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.omisaur.ear"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "0.3.0"
        // "Hey aear" (sherpa-onnx): 64-bit phones only, which keeps the APK ~20 MB smaller than shipping every ABI.
        ndk { abiFilters += listOf("arm64-v8a") }
        // Default backend: Cloud Run (Mumbai) on the gracelabsindia project. The device secret is set at runtime, never built in.
        buildConfigField("String", "DEFAULT_SERVER", "\"https://omi-ear-276030808627.asia-south1.run.app\"")
    }
    // Release signing: android/release.keystore + android/keystore.properties (both gitignored).
    // Losing the keystore means users must uninstall/reinstall to update, so back it up.
    val ksProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        create("release") {
            if (ksProps.isNotEmpty()) {
                storeFile = rootProject.file(ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { buildConfig = true; compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // On-device keyword spotting for "Hey aear": k2-fsa/sherpa-onnx v2.0.1 (Apache-2.0), from its GitHub release.
    implementation(files("libs/sherpa-onnx-2.0.1.aar"))
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.10.1")
}
