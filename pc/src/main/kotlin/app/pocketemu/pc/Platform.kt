package app.pocketemu.pc

import app.pocketemu.core.emulation.CoreBackend
import app.pocketemu.core.emulation.CoreDescriptor
import app.pocketemu.core.emulation.CoreRegistry
import app.pocketemu.core.model.GameSystem
import java.io.File

enum class Os { WINDOWS, MAC, LINUX }

object Platform {
    val os: Os = System.getProperty("os.name").lowercase().let {
        when {
            it.contains("win") -> Os.WINDOWS
            it.contains("mac") -> Os.MAC
            else -> Os.LINUX
        }
    }
    val arm64: Boolean = System.getProperty("os.arch").lowercase().let { it == "aarch64" || it == "arm64" }

    /** Compose 資源資料夾名稱（與 build.gradle.kts 的 fetchCores 相同） */
    val resourcePlatform: String = when (os) {
        Os.WINDOWS -> "windows"
        Os.MAC -> "macos"
        Os.LINUX -> "linux"
    } + if (arm64) "-arm64" else "-x64"

    val libExtension: String = when (os) { Os.WINDOWS -> "dll"; Os.MAC -> "dylib"; Os.LINUX -> "so" }

    private val home = File(System.getProperty("user.home"))

    /** App 自己的資料（設定快取、核心的 BIOS / SD 卡映像） */
    val appData: File = when (os) {
        Os.WINDOWS -> File(System.getenv("APPDATA") ?: "$home/AppData/Roaming", "PocketEmu")
        Os.MAC -> File(home, "Library/Application Support/PocketEmu PC")
        Os.LINUX -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "pocketemu")
    }.apply { mkdirs() }

    val cacheDir: File = when (os) {
        Os.WINDOWS -> File(System.getenv("LOCALAPPDATA") ?: "$home/AppData/Local", "PocketEmu/Cache")
        Os.MAC -> File(home, "Library/Caches/PocketEmu PC")
        Os.LINUX -> File(System.getenv("XDG_CACHE_HOME") ?: "$home/.cache", "pocketemu")
    }.apply { mkdirs() }

    /** 預設的使用者資料夾（存檔、即時存檔、金手指），與 Android / Mac 版結構相同 */
    val defaultStorageRoot: File get() = File(documentsDir(), "PocketEmu")

    private fun documentsDir(): File {
        if (os == Os.WINDOWS) {
            // 文件資料夾可能被移到 OneDrive；用 Swing 的 FileSystemView 取得實際位置
            runCatching { javax.swing.filechooser.FileSystemView.getFileSystemView().defaultDirectory }.getOrNull()
                ?.takeIf { it.isDirectory }?.let { return it }
        }
        return File(home, "Documents").takeIf { it.isDirectory } ?: home
    }

    fun coreDataDir(system: GameSystem) = File(appData, "cores/${system.folderName}")
}

/** 找出內建 libretro 核心的檔案 */
object CoreLocator {
    /** 3DS 內建：Azahar 官方 libretro 核心（軟體渲染，實驗性） */
    val AZAHAR_BUILTIN = CoreDescriptor(
        "azahar-libretro", "Azahar（內建）", CoreBackend.LIBRETRO, setOf(GameSystem.N3DS),
        "azahar_libretro", "GPL-2.0-or-later", "https://github.com/azahar-emu/azahar",
    )

    fun fileName(desc: CoreDescriptor): String? = when (desc.id) {
        CoreRegistry.MGBA.id -> "mgba_libretro.${Platform.libExtension}"
        CoreRegistry.MELONDS_DS.id -> "melondsds_libretro.${Platform.libExtension}"
        AZAHAR_BUILTIN.id -> "azahar_libretro.${Platform.libExtension}"
        else -> null
    }

    /** 搜尋順序：打包後的資源資料夾 → POCKETEMU_CORES 環境變數 → 開發時的 pc/resources/<平台>/cores */
    fun searchDirs(): List<File> = buildList {
        System.getProperty("compose.application.resources.dir")?.let { add(File(it, "cores")) }
        System.getenv("POCKETEMU_CORES")?.let { add(File(it)) }
        var dir: File? = File("").absoluteFile
        repeat(4) {
            val d = dir ?: return@repeat
            add(File(d, "resources/${Platform.resourcePlatform}/cores"))
            add(File(d, "pc/resources/${Platform.resourcePlatform}/cores"))
            dir = d.parentFile
        }
    }

    fun find(desc: CoreDescriptor): File? {
        val name = fileName(desc) ?: return null
        return searchDirs().map { File(it, name) }.firstOrNull { it.isFile }
    }

    /** 給 PC 版用的核心：GB/GBA 用 mGBA、NDS 用 melonDS DS、3DS 交給外部的 Azahar */
    fun coreFor(system: GameSystem): CoreDescriptor = when (system) {
        GameSystem.GB, GameSystem.GBC, GameSystem.GBA -> CoreRegistry.MGBA
        GameSystem.NDS -> CoreRegistry.MELONDS_DS
        GameSystem.N3DS -> if (N3dsMode.current == N3dsMode.BUILTIN && find(AZAHAR_BUILTIN) != null) AZAHAR_BUILTIN else CoreRegistry.AZAHAR
    }
}

/** 3DS 的執行方式：App 內建（軟體渲染，很慢）或外部 Azahar（建議） */
enum class N3dsMode(val label: String) {
    EXTERNAL("外部 Azahar（建議）"),
    BUILTIN("App 內建（實驗性：軟體渲染，很慢）");

    companion object {
        private val prefs = java.util.prefs.Preferences.userRoot().node("app/pocketemu/pc")
        var current: N3dsMode
            get() = runCatching { valueOf(prefs.get("n3dsMode", EXTERNAL.name)) }.getOrDefault(EXTERNAL)
            set(v) { prefs.put("n3dsMode", v.name) }
    }
}
