package app.pocketemu.core.storage

import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.GameIdentity

/**
 * 使用者資料夾的結構（全部是一般檔案，方便手動備份）：
 * ```
 * <根目錄>/
 * ├── saves/<系統>/<遊戲鍵>.sav            遊戲內存檔（電池存檔，與 PC 版模擬器格式相容）
 * ├── saves/<系統>/<遊戲鍵>.sav.bak1..3    自動輪替的舊版本
 * ├── states/<系統>/<遊戲鍵>/slot<N>.state  即時存檔
 * ├── states/<系統>/<遊戲鍵>/slot<N>.png    即時存檔截圖
 * ├── states/<系統>/<遊戲鍵>/slot<N>.json   中繼資料（核心版本、時間）
 * ├── cheats/<系統>/<遊戲鍵>.cht            GB/GBC/GBA/NDS（libretro 格式）
 * ├── cheats/<gc|wii>/<遊戲鍵>.ini         GameCube / Wii（Dolphin 遊戲設定檔格式）
 * ├── 3ds/                                 建議設為 Azahar 的「使用者資料夾」
 * │   ├── cheats/<TitleID>.txt             Azahar 直接讀取的金手指（Gateway 格式）
 * │   └── builtin/                         內建 citra 核心的資料鏡像（含 3DS 存檔）
 * ├── dolphin/                             內建 Dolphin 的存檔鏡像（GC 記憶卡、Wii 內部空間）
 * ├── drivers/                             下載的 Turnip 驅動（可在 Azahar 中匯入）
 * └── backups/                             ZIP 備份
 * ```
 */
object StorageLayout {
    const val SAVES = "saves"
    const val STATES = "states"
    const val CHEATS = "cheats"
    const val DRIVERS = "drivers"
    const val BACKUPS = "backups"
    const val AZAHAR_USER = "3ds"
    const val CHEATS_3DS = "$AZAHAR_USER/cheats"
    const val BUILTIN_3DS = "$AZAHAR_USER/builtin"
    const val BUILTIN_DOLPHIN = "dolphin"
    const val README = "README.txt"

    val topLevel = listOf(SAVES, STATES, CHEATS, DRIVERS, BACKUPS, AZAHAR_USER, BUILTIN_DOLPHIN)

    /** 自動快照槽：關閉遊戲時自動寫入，不覆寫手動槽 */
    const val AUTO_SLOT = 0
    /** 手把快捷鍵 / 下螢幕「快速存檔」專用槽，不會蓋掉手動存的 1～9 */
    const val QUICK_SLOT = 10
    const val MAX_SLOT = 10

    fun batterySave(id: GameIdentity) = "$SAVES/${id.system.folderName}/${id.storageKey}.sav"
    fun stateDir(id: GameIdentity) = "$STATES/${id.system.folderName}/${id.storageKey}"
    fun stateFile(id: GameIdentity, slot: Int) = "${stateDir(id)}/slot$slot.state"
    fun stateThumb(id: GameIdentity, slot: Int) = "${stateDir(id)}/slot$slot.png"
    fun stateMeta(id: GameIdentity, slot: Int) = "${stateDir(id)}/slot$slot.json"

    fun cheatFile(id: GameIdentity) = when (id.system) {
        // Azahar 讀取 <使用者資料夾>/cheats/<TitleID>.txt（Gateway 格式）
        GameSystem.N3DS -> "$CHEATS_3DS/${id.storageKey}.txt"
        GameSystem.GC, GameSystem.WII -> "$CHEATS/${id.system.folderName}/${id.storageKey}.ini"
        else -> "$CHEATS/${id.system.folderName}/${id.storageKey}.cht"
    }

    fun initialize(tree: StorageTree) {
        topLevel.forEach(tree::mkdirs)
        GameSystem.entries.filterNot { it.externalOnly }.forEach { s ->
            tree.mkdirs("$STATES/${s.folderName}")
            if (s != GameSystem.N3DS) tree.mkdirs("$CHEATS/${s.folderName}")
            if (!s.discBased) tree.mkdirs("$SAVES/${s.folderName}")
        }
        tree.mkdirs(CHEATS_3DS)
        tree.mkdirs(BUILTIN_3DS)
        if (!tree.exists(README)) {
            tree.writeText(
                README,
                """
                PocketEmu 資料夾
                ================
                saves/   遊戲內存檔（.sav），可直接複製到其他模擬器使用。.bak1~3 是自動保留的舊版本。
                states/  即時存檔。換模擬器核心版本後可能無法讀取，重要進度請以遊戲內存檔為準。
                cheats/  金手指（libretro .cht 格式）。
                3ds/     建議在 Azahar 設定中把「使用者資料夾」設為這裡，3ds/cheats/ 的金手指就會被 Azahar 讀取。
                         3ds/builtin/ 是內建 3DS 核心的資料鏡像（含存檔），每次結束遊戲時更新。
                dolphin/ 內建 GameCube / Wii 核心的存檔鏡像，每次結束遊戲時更新。
                drivers/ Turnip 驅動，可在 Azahar 的「GPU 驅動管理」中安裝。
                backups/ App 產生的 ZIP 備份。
                整個資料夾可用 Google Drive、Syncthing 或電腦直接備份。
                """.trimIndent() + "\n",
            )
        }
    }
}
