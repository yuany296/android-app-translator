plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.manga.translator.overlay"
    compileSdk = 34

    defaultConfig { minSdk = 29 }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":core-translate"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.opencv:opencv:4.10.0")
    // AOT 漫画擦字模型推理（2026-11-20）。与 core-translate 的 Paddle OCR 同一版本，
    // 避免同一进程里出现两份 ORT 原生库。
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.29.0")

    testImplementation("junit:junit:4.13.2")
}

