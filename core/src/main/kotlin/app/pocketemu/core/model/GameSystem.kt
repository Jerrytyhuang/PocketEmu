package app.pocketemu.core.model

/**
 * 支援的主機。[datName] 對應 libretro-database 的 DAT / cht 目錄與 libretro-thumbnails 的名稱。
 * [externalOnly]：沒有 libretro 核心，由 Eden 執行，存檔也由它自己管理。
 * [discBased]：GameCube / Wii，由內建 Dolphin 執行；存檔是記憶卡 / 主機內部空間，不是單一 .sav。
 */
enum class GameSystem(
    val displayName: String,
    val extensions: Set<String>,
    val datName: String,
    val shortName: String,
    val externalOnly: Boolean = false,
    val discBased: Boolean = false,
) {
    NES("紅白機 FC / NES", setOf("nes", "fds", "unf", "unif"), "Nintendo - Nintendo Entertainment System", "FC"),
    SNES("超級任天堂 SFC / SNES", setOf("sfc", "smc", "swc", "fig"), "Nintendo - Super Nintendo Entertainment System", "SFC"),
    GB("Game Boy", setOf("gb"), "Nintendo - Game Boy", "GB"),
    GBC("Game Boy Color", setOf("gbc"), "Nintendo - Game Boy Color", "GBC"),
    GBA("Game Boy Advance", setOf("gba"), "Nintendo - Game Boy Advance", "GBA"),
    NDS("Nintendo DS", setOf("nds"), "Nintendo - Nintendo DS", "NDS"),
    N3DS("Nintendo 3DS", setOf("3ds", "cci", "cxi", "app", "3dsx"), "Nintendo - Nintendo 3DS", "3DS"),
    GC("GameCube", setOf("gcm", "iso", "rvz", "wia", "ciso", "gcz", "dol"), "Nintendo - GameCube", "GC", discBased = true),
    WII("Wii", setOf("wbfs", "wad", "iso", "rvz", "wia", "ciso", "gcz"), "Nintendo - Wii", "Wii", discBased = true),
    SWITCH("Nintendo Switch", setOf("nsp", "xci", "nro"), "Nintendo - Nintendo Switch", "Switch", externalOnly = true);

    /** 存檔資料夾名稱，例如 saves/gba/ */
    val folderName: String get() = name.lowercase()

    /** 是否為 3D 主機（需要 GPU 驅動決策） */
    val needsGpuDecision: Boolean get() = this == N3DS || this == NDS || externalOnly || discBased

    /** 金手指資料庫與記憶體搜尋（Switch 由 Eden 處理，只能匯入） */
    val hasCheatTools: Boolean get() = !externalOnly

    /** 主機的數值是 big-endian（PowerPC） */
    val bigEndian: Boolean get() = discBased

    companion object {
        /** GameCube 與 Wii 共用的光碟格式（.iso 也可能是其他主機），必須讀檔頭才能分辨 */
        val ambiguousDiscExtensions: Set<String> = GC.extensions intersect WII.extensions

        fun fromExtension(ext: String): GameSystem? {
            val e = ext.lowercase().removePrefix(".")
            return entries.firstOrNull { e in it.extensions }
        }

        fun fromFileName(name: String): GameSystem? =
            name.substringAfterLast('.', "").takeIf { it.isNotEmpty() }?.let(::fromExtension)

        fun isAmbiguousDisc(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in ambiguousDiscExtensions
    }
}
