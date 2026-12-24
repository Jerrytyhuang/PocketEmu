pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// 私人版本：local.properties 的 eden.maven 指向本機編譯的 Eden 函式庫（app.pocketemu.local:eden）。沒設定就不會編進 App
val edenMaven: String? = file("local.properties").takeIf { it.exists() }
    ?.let { f -> java.util.Properties().apply { f.inputStream().use(::load) }.getProperty("eden.maven") }

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (edenMaven != null) maven { url = uri(edenMaven); content { includeGroup("app.pocketemu.local") } }
        google()
        mavenCentral()
    }
}

rootProject.name = "PocketEmu"

// 純 Kotlin 核心邏輯（GPU 推薦、ROM 辨識、金手指、存檔）——不需要 Android SDK 就能編譯與測試
include(":core")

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
