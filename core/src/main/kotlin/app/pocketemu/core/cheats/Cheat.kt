package app.pocketemu.core.cheats

enum class CheatFormat {
    /** libretro .cht（GB/GBC/GBA/NDS），code 以 '+' 分隔多行 */
    LIBRETRO_CHT,
    /** 3DS Gateway / Action Replay（Azahar 讀取 cheats/<TitleID>.txt） */
    GATEWAY_AR,
    /** GameCube / Wii，Dolphin 遊戲設定檔的 [ActionReplay] / [Gecko] */
    ACTION_REPLAY,
    GECKO,
    /** 本 App 記憶體搜尋產生的直接寫入，由前端每幀套用 */
    MEMORY_PATCH,
}

data class Cheat(
    val description: String,
    /** 多行代碼以 '\n' 分隔（統一格式，輸出時再轉換） */
    val code: String,
    val enabled: Boolean = false,
    val format: CheatFormat,
)
