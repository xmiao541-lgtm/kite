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
        versionCode = 32
        versionName = "1.0.14"
        // 正式包只带 arm64（华为 P70 Pro 等现代设备）；
        // 本地模拟器回归测试时设 KITE_X86_ONLY=1 编 x86_64 测试包，不改变正式产物。
        ndk {
            abiFilters += if (System.getenv("KITE_X86_ONLY") == "1") {
                listOf("x86_64")
            } else {
                listOf("arm64-v8a")
            }
        }
    }

    // release 必须用固定的签名密钥（CI 里由 Secrets 注入 KEYSTORE_FILE 等环境变量）。
    // 不允许悄悄退回 debug 签名：那样每次构建的证书都不同，用户无法覆盖安装。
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
            // 阶段 7：开启 R8 混淆与资源压缩；gomobile / ZXing / WorkManager 的保留规则见 proguard-rules.pro
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (ksFile.isNullOrBlank()) {
                // 只有真的要打 release 包时才报错，assembleDebug 不受影响
                if (gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }) {
                    throw GradleException(
                        "release 构建缺少签名配置：请设置 KEYSTORE_FILE / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD 环境变量（CI 里来自仓库 Secrets）"
                    )
                }
            } else {
                signingConfig = signingConfigs.getByName("release")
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
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // 双内核 .so 很大（libclash ~70MB + libbox ~50MB）：APK 内压缩存储，
        // 安装时解压，显著减小下载体积
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // Material Rounded 图标（核心集，随 compose BOM 版本对齐）
    implementation("androidx.compose.material:material-icons-core")
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.snakeyaml)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    // 内核：由 native/core 经 gomobile bind 生成（CI 或本地脚本产出，不入库）
    implementation(files("libs/libclash.aar"))
    // 双内核走单个 gomobile bind（kitecore + sing-box/experimental/libbox），一个 .so、一套 go.* 绑定类；
    // 两个独立 AAR 无法共存：go.Seq 的 JNI 胶水初始化（Java_go_Seq_init）只能绑定到一个库。
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
