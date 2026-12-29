plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.kite.proxy"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kite.proxy"
        minSdk = 29
        targetSdk = 35
        versionCode = 3
        versionName = "0.1.3-probe"
        // 优先 arm64（华为 P70 Pro 等现代设备）；需要模拟器时再加 x86_64
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // CI 里通过 Secrets 注入 keystore；没有就退回 debug 签名，保证"没电脑也能出包"
    val ksFile = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        if (!ksFile.isNullOrBlank()) {
            create("release") {
                storeFile = file(ksFile)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // 阶段 0 关闭混淆：避免 gomobile 生成的类被裁掉，阶段 7 再开
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (!ksFile.isNullOrBlank()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.snakeyaml)
    // 内核：由 native/core 经 gomobile bind 生成（CI 或本地脚本产出，不入库）
    implementation(files("libs/libclash.aar"))
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
