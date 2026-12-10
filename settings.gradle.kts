pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "PocketEmu"

// 純 Kotlin 核心邏輯（GPU 推薦、ROM 辨識、金手指、存檔）——不需要 Android SDK 就能編譯與測試
include(":core")

// PC 版（Windows / Linux，也能在 macOS 上開發測試）：Compose Desktop + JNA 載入 libretro 核心
include(":pc")

// Android App 需要 Android SDK；沒有 SDK 時只建置 :core，方便在 CI / 一般 Linux 上跑測試
val localProps = file("local.properties")
val hasAndroidSdk = System.getenv("ANDROID_HOME") != null ||
    System.getenv("ANDROID_SDK_ROOT") != null ||
    (localProps.exists() && localProps.readText().contains("sdk.dir"))
if (hasAndroidSdk) {
    include(":app", ":libretrodroid")
} else {
    logger.warn("找不到 Android SDK（ANDROID_HOME 或 local.properties 的 sdk.dir），略過 :app 模組。")
}
