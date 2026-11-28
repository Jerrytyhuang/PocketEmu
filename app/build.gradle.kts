import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.pocketemu"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.pocketemu"
        // Android 10：與 Azahar 新版的最低需求一致
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
        // 模擬器只針對 64 位元 ARM（3DS 的 JIT 需要 arm64）
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    ndkVersion = "27.0.12077973"

    // 簽章金鑰放在 repo 外（預設 ~/.android/pocketemu-signing.properties，或以 POCKETEMU_SIGNING 指定）。
    // 找不到時 release 版不簽章，只能用 debug 版測試。之後的更新必須用同一把金鑰簽章才能覆蓋安裝。
    val signingFile = file(System.getenv("POCKETEMU_SIGNING") ?: "${System.getProperty("user.home")}/.android/pocketemu-signing.properties")
    val releaseSigning = if (signingFile.exists()) {
        val p = Properties().apply { signingFile.inputStream().use(::load) }
        signingConfigs.create("release") {
            storeFile = file(p.getProperty("storeFile"))
            storePassword = p.getProperty("storePassword")
            keyAlias = p.getProperty("keyAlias")
            keyPassword = p.getProperty("keyPassword")
        }
    } else null

    buildTypes {
        release {
            // 不開 R8：LibretroDroid 的 JNI 以類別 / 方法名稱綁定，混淆會讓原生層找不到
            isMinifyEnabled = false
            signingConfig = releaseSigning
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // libretro 核心以檔名 dlopen，保持未壓縮、頁對齊即可直接從 APK 載入
        jniLibs.useLegacyPackaging = false
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":libretrodroid"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.window)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
}
