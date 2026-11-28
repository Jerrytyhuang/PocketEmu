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

    val all = listOf(MGBA, MELONDS_DS, CITRA, AZAHAR)

    /** 預設的內建核心 */
    fun builtinFor(system: GameSystem): CoreDescriptor =
        all.first { system in it.systems && it.backend == CoreBackend.LIBRETRO }
}
