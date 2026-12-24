package app.pocketemu.core.emulation

import app.pocketemu.core.cheats.Cheat
import app.pocketemu.core.cheats.MemoryRegion
import app.pocketemu.core.model.GameSystem

/**
 * 所有模擬核心的共同介面。
 *  - LibretroCore（app 模組）：包裝 LibretroDroid + mGBA / melonDS DS
 *  - AzaharCore（app 模組）：JNI 呼叫 Azahar 原生程式碼
 */
interface EmulatorCore {
    val descriptor: CoreDescriptor

    fun loadGame(romPath: String, batterySave: ByteArray?): Boolean
    fun unload()

    fun saveState(): ByteArray
    fun loadState(data: ByteArray): Boolean

    /** 取出電池存檔，由 SaveManager 寫入使用者資料夾 */
    fun batterySave(): ByteArray?

    fun memoryRegions(): List<MemoryRegion>
    fun readMemory(region: MemoryRegion): ByteArray
    fun writeMemory(region: MemoryRegion, offset: Int, data: ByteArray)

    /** 原生格式金手指交給核心處理；MEMORY_PATCH 由前端每幀寫入 */
    fun setCheats(cheats: List<Cheat>)
}

enum class CoreBackend { LIBRETRO, EXTERNAL_APP }

data class CoreDescriptor(
    val id: String,
    val displayName: String,
    val backend: CoreBackend,
    val systems: Set<GameSystem>,
    /** libretro 核心的 .so 名稱（打包在 jniLibs/arm64-v8a） */
    val libraryName: String?,
    val license: String,
    val upstream: String,
    /** 外部 App 的套件名稱 */
    val packageName: String? = null,
)

object CoreRegistry {
    val MGBA = CoreDescriptor(
        "mgba", "mGBA", CoreBackend.LIBRETRO, setOf(GameSystem.GB, GameSystem.GBC, GameSystem.GBA),
        "libmgba_libretro_android.so", "MPL-2.0", "https://github.com/libretro/mgba",
    )
    val MELONDS_DS = CoreDescriptor(
        "melondsds", "melonDS DS", CoreBackend.LIBRETRO, setOf(GameSystem.NDS),
        "libmelondsds_libretro_android.so", "GPL-3.0", "https://github.com/JesseTG/melonds-ds",
    )
    /** 內建 3DS：libretro citra（OpenGL ES），App 內直接遊玩 */
    val CITRA = CoreDescriptor(
        "citra", "Citra（內建）", CoreBackend.LIBRETRO, setOf(GameSystem.N3DS),
        "libcitra_libretro_android.so", "GPL-2.0-or-later", "https://github.com/libretro/citra",
    )
    /** 外部 3DS：Azahar（Vulkan + Turnip，效能最佳） */
    val AZAHAR = CoreDescriptor(
        "azahar", "Azahar（外部）", CoreBackend.EXTERNAL_APP, setOf(GameSystem.N3DS),
        null, "GPL-2.0-or-later", "https://github.com/azahar-emu/azahar",
        packageName = "org.azahar_emu.azahar",
    )

    val FCEUMM = CoreDescriptor(
        "fceumm", "FCEUmm", CoreBackend.LIBRETRO, setOf(GameSystem.NES),
        "libfceumm_libretro_android.so", "GPL-2.0-or-later", "https://github.com/libretro/libretro-fceumm",
    )
    /** SFC 不用 snes9x：它的授權限「非商業」，與 GPLv3 不相容。bsnes 主線核心不開放 SRAM / WRAM，所以用 mercury 分支 */
    val BSNES = CoreDescriptor(
        "bsnes_mercury", "bsnes-mercury", CoreBackend.LIBRETRO, setOf(GameSystem.SNES),
        "libbsnes_mercury_libretro_android.so", "GPL-3.0", "https://github.com/libretro/bsnes-mercury",
    )
    /** 內建 GameCube / Wii（OpenGL ES）。需要 assets/dolphin-sys.zip 的 Sys 資料夾 */
    val DOLPHIN_CORE = CoreDescriptor(
        "dolphin_libretro", "Dolphin（內建）", CoreBackend.LIBRETRO, setOf(GameSystem.GC, GameSystem.WII),
        "libdolphin_libretro_android.so", "GPL-2.0-or-later", "https://github.com/libretro/dolphin",
    )
    /** 外部 GameCube / Wii（可用 Vulkan） */
    val DOLPHIN = CoreDescriptor(
        "dolphin", "Dolphin（外部）", CoreBackend.EXTERNAL_APP, setOf(GameSystem.GC, GameSystem.WII),
        null, "GPL-2.0-or-later", "https://github.com/dolphin-emu/dolphin",
        packageName = "org.dolphinemu.dolphinemu",
    )
    /** 外部 Nintendo Switch */
    val EDEN = CoreDescriptor(
        "eden", "Eden（外部）", CoreBackend.EXTERNAL_APP, setOf(GameSystem.SWITCH),
        null, "GPL-3.0-or-later", "https://git.eden-emu.dev/eden-emu/eden",
        packageName = "dev.eden.eden_emulator",
    )

    val all = listOf(FCEUMM, BSNES, MGBA, MELONDS_DS, CITRA, DOLPHIN_CORE, AZAHAR, DOLPHIN, EDEN)

    /** 預設的內建核心；Switch 沒有 libretro 核心 */
    fun builtinFor(system: GameSystem): CoreDescriptor =
        all.firstOrNull { system in it.systems && it.backend == CoreBackend.LIBRETRO }
            ?: error("${system.displayName} 沒有內建核心，請用 ${externalFor(system)?.displayName} 開啟")

    fun externalFor(system: GameSystem): CoreDescriptor? =
        all.firstOrNull { system in it.systems && it.backend == CoreBackend.EXTERNAL_APP }
}
