package app.pocketemu.core.model

/**
 * 支援的主機。[datName] 對應 libretro-database 裡 No-Intro DAT 與 cht 目錄的名稱。
 */
enum class GameSystem(
    val displayName: String,
    val extensions: Set<String>,
    val datName: String,
) {
    GB("Game Boy", setOf("gb"), "Nintendo - Game Boy"),
    GBC("Game Boy Color", setOf("gbc"), "Nintendo - Game Boy Color"),
    GBA("Game Boy Advance", setOf("gba"), "Nintendo - Game Boy Advance"),
    NDS("Nintendo DS", setOf("nds"), "Nintendo - Nintendo DS"),
    N3DS("Nintendo 3DS", setOf("3ds", "cci", "cxi", "app", "3dsx"), "Nintendo - Nintendo 3DS");

    /** 存檔資料夾名稱，例如 saves/gba/ */
    val folderName: String get() = name.lowercase()

    /** 是否為 3D 主機（需要 GPU 驅動決策） */
    val needsGpuDecision: Boolean get() = this == N3DS || this == NDS

    companion object {
        fun fromExtension(ext: String): GameSystem? {
            val e = ext.lowercase().removePrefix(".")
            return entries.firstOrNull { e in it.extensions }
        }

        fun fromFileName(name: String): GameSystem? =
            name.substringAfterLast('.', "").takeIf { it.isNotEmpty() }?.let(::fromExtension)
    }
}
