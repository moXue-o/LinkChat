plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.roamkeep"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.roamkeep"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "0.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { viewBinding = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // Shizuku: advanced keep-alive mode needs shell-level permissions (optional).
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // 二维码生成与扫码（纯本地，不联网）
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    // 有 Google Play 服务时优先用它扫码界面（没有就自动退回上面的 ZXing）
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
}