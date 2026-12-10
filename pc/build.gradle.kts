import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI
import java.time.LocalDate
import java.util.zip.ZipInputStream

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jna)
    implementation(libs.jamepad)
    testImplementation(libs.kotlin.test.junit)
}

val appVersion = "0.1.0"

compose.desktop {
    application {
        mainClass = "app.pocketemu.pc.MainKt"
        jvmArgs += listOf("-Xss4m", "-Dfile.encoding=UTF-8")
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb, TargetFormat.Dmg)
            packageName = "PocketEmu"
            packageVersion = appVersion
            description = "GB / GBC / GBA / NDS / 3DS emulator frontend"
            vendor = "PocketEmu"
            licenseFile.set(rootProject.file("LICENSE"))
            // resources/<平台>/cores/ 由 fetchCores 下載，打包時放進 App 的資源資料夾
            appResourcesRootDir.set(layout.projectDirectory.dir("resources"))
            modules("java.desktop", "java.prefs", "java.logging", "java.net.http", "jdk.crypto.ec", "jdk.unsupported", "jdk.accessibility")
            windows {
                menuGroup = "PocketEmu"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "6F1B8C3E-2C55-4F7A-9B0B-5A7E3D9C1F42"
            }
            macOS {
                bundleID = "app.pocketemu.pc"
                // macOS 的版本號主版號必須 > 0
                packageVersion = "1.0.0"
                dmgPackageVersion = "1.0.0"
            }
        }
    }
}

/** 目前建置平台在 Compose 資源資料夾的名稱（windows-x64、macos-arm64…）與 libretro buildbot 的路徑 */
fun hostPlatform(): Triple<String, String, String> {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase().let { if (it == "aarch64" || it == "arm64") "arm64" else "x64" }
    return when {
        os.contains("win") -> Triple("windows-$arch", "https://buildbot.libretro.com/nightly/windows/x86_64/latest", "dll")
        os.contains("mac") -> Triple(
            "macos-$arch",
            "https://buildbot.libretro.com/nightly/apple/osx/${if (arch == "arm64") "arm64" else "x86_64"}/latest",
            "dylib",
        )
        else -> Triple("linux-$arch", "https://buildbot.libretro.com/nightly/linux/x86_64/latest", "so")
    }
}

val fetchCores by tasks.registering {
    group = "pocketemu"
    description = "從 libretro buildbot 下載本機平台的 mGBA 與 melonDS DS 核心到 resources/<平台>/cores/"
    val (platform, base, ext) = hostPlatform()
    val dest = layout.projectDirectory.dir("resources/$platform/cores").asFile
    outputs.dir(dest)
    onlyIf { !File(dest, "mgba_libretro.$ext").exists() || !File(dest, "azahar_libretro.$ext").exists() || project.hasProperty("refreshCores") }
    doLast {
        dest.mkdirs()
        for (core in listOf("mgba", "melondsds")) {
            val url = "$base/${core}_libretro.$ext.zip"
            logger.lifecycle("下載 $url")
            ZipInputStream(URI(url).toURL().openStream()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name.substringAfterLast('/')
                    if (!e.isDirectory && name.endsWith(".$ext")) File(dest, name).outputStream().use { zip.copyTo(it) }
                }
            }
        }
        // 3DS：Azahar 官方 libretro 核心（GitHub Releases）
        val azPlatform = when {
            ext == "dll" -> "windows-x86_64"
            ext == "dylib" -> if (platform.endsWith("arm64")) "macos-arm64" else "macos-x86_64"
            else -> "linux-x86_64"
        }
        val release = URI("https://api.github.com/repos/azahar-emu/azahar/releases/latest").toURL().openConnection().apply {
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "PocketEmu-build")
        }.getInputStream().bufferedReader().readText()
        val azUrl = Regex(""""browser_download_url"\s*:\s*"([^"]*azahar-libretro-$azPlatform-[^"]*\.zip)"""").find(release)?.groupValues?.get(1)
        if (azUrl == null) logger.warn("找不到 Azahar libretro（$azPlatform），略過內建 3DS")
        else {
            logger.lifecycle("下載 $azUrl")
            ZipInputStream(URI(azUrl).toURL().openStream()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name.substringAfterLast('/')
                    if (!e.isDirectory && name == "azahar_libretro.$ext") File(dest, name).outputStream().use { zip.copyTo(it) }
                }
            }
        }
        File(dest, "FETCHED").writeText(LocalDate.now().toString() + "\n")
    }
}

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(fetchCores) }
tasks.withType<JavaExec>().configureEach { dependsOn(fetchCores) }
