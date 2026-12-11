plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// SemVer → versionCode（1.2.3 → 10203）
val appVersion = "0.31.0"
val appVersionCode = appVersion.split(".").map { it.toInt() }.let { (a, b, c) -> a * 10000 + b * 100 + c }

// 共用簽章 hoonsor-release.jks：由 CI 從 Secrets 解出；本機或沒有 Secrets 時退回 debug 簽章
val signingPath: String? = System.getenv("SIGNING_KEYSTORE_PATH")?.takeIf { it.isNotBlank() && file(it).exists() }

android {
    // 喚醒詞（LAB）只用 Java 介面 libsherpa-onnx-jni，C／C++ 介面用不到，不打包（省約 9 MB）
    packaging { jniLibs { excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so") } }
    namespace = "tw.hoonsor.voicehub"
    compileSdk = 35

    defaultConfig {
        applicationId = "tw.hoonsor.voicehub"
        minSdk = 30
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersion
    }

    signingConfigs {
        if (signingPath != null) {
            create("hoonsor") {
                storeFile = file(signingPath)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    flavorDimensions += "channel"
    productFlavors {
        create("prod") {
            dimension = "channel"
            resValue("string", "app_name", "語音總控")
        }
        create("lab") {
            dimension = "channel"
            applicationIdSuffix = ".lab"
            versionNameSuffix = "-lab"
            resValue("string", "app_name", "語音總控 LAB")
            // 喚醒詞引擎（sherpa-onnx）的原生函式庫只留手機（arm64）與模擬器（x86_64），APK 小一半
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (signingPath != null) signingConfigs.getByName("hoonsor") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    // 使用說明書只寫一份：repo 的 docs/manual/MANUAL.md 直接打包成 assets/MANUAL.md
    sourceSets["main"].assets.srcDirs("src/main/assets", rootProject.file("docs/manual"))

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
}

// 喚醒詞引擎與模型不進 Git（約 65 MB），由 tools/fetch-wakeword.sh 下載並核對 SHA-256；只有 LAB 版用
val wakeAar = file("libs-lab/sherpa-onnx-2.0.1.aar")
tasks.matching { it.name.startsWith("preLab") && it.name.endsWith("Build") }.configureEach {
    doFirst {
        require(wakeAar.exists() && file("src/lab/assets/kws/encoder.onnx").exists()) {
            "LAB 版缺少喚醒詞引擎：請先執行 bash tools/fetch-wakeword.sh"
        }
        require(file("src/lab/assets/asr/model.int8.onnx").exists()) {
            "LAB 版缺少離線語音辨識模型：請先執行 bash tools/fetch-wakeword.sh"
        }
    }
}

dependencies {
    "labImplementation"(files(wakeAar))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    // 按鈕面板：網路搜尋到的圖示是 SVG，用 AndroidSVG 畫成點陣圖（Apache 2.0）
    implementation(libs.androidsvg)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.json)
}
