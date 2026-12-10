# PocketEmu

Android 用的 GB / GBC / GBA / NDS / 3DS 模擬器前端（GPLv3）。

### 其他平台

| 平台 | 下載 | 原始碼 |
|---|---|---|
| Android | [Releases](https://github.com/Jerrytyhuang/PocketEmu/releases/latest)（APK） | 本分支（`main`） |
| macOS（Swift / SwiftUI，Universal） | [PocketEmu for Mac 0.1.0](https://github.com/Jerrytyhuang/PocketEmu/releases/tag/mac-v0.1.0) | [`mac` 分支](https://github.com/Jerrytyhuang/PocketEmu/tree/mac/mac)，說明見 [mac/README.md](https://github.com/Jerrytyhuang/PocketEmu/blob/mac/mac/README.md) |
| Windows / Linux（Kotlin / Compose Desktop） | 開發中（[GitHub Actions](https://github.com/Jerrytyhuang/PocketEmu/actions/workflows/pc.yml) 產出安裝檔） | [`pc` 分支](https://github.com/Jerrytyhuang/PocketEmu/tree/pc/pc)，說明見 [pc/README.md](https://github.com/Jerrytyhuang/PocketEmu/blob/pc/pc/README.md) |

Mac 版內建 mGBA 與 melonDS DS，3DS 交給 macOS 版 Azahar；存檔資料夾結構與 Android 版相同，可以互相複製或同步。

| 主機 | 核心 | 整合方式 |
|---|---|---|
| GB / GBC / GBA | [mGBA](https://github.com/libretro/mgba)（MPL-2.0） | 內建（libretro，打包在 APK） |
| NDS | [melonDS DS](https://github.com/JesseTG/melonds-ds)（GPLv3，內建開源 BIOS） | 內建（libretro，打包在 APK） |
| 3DS | [Citra libretro](https://github.com/libretro/citra)（GPLv2+，OpenGL ES） | 內建（libretro，打包在 APK） |
| 3DS（建議） | [Azahar](https://github.com/azahar-emu/azahar)（GPLv2+，Vulkan + Turnip） | 外部 App：App 內一鍵下載安裝，遊戲庫直接帶 ROM 開啟 |

Azahar 沒有 Android 版 libretro 核心，而把它的原生程式碼整個嵌入等於重寫它的前端，
所以 3DS 採雙軌：內建 citra 隨裝即玩，Azahar 負責效能。

## 專案結構

```
core/   純 Kotlin，不依賴 Android，可在任何 JVM 上測試
  gpu/        GPU 家族解析、驅動推薦規則、Turnip 驅動目錄（GitHub Releases）
  rom/        ROM header 辨識（GB/GBA/NDS 校驗、3DS NCSD/NCCH Title ID）
  cheats/     .cht 與 Gateway 格式、No-Intro DAT 對照、自動搜尋、記憶體搜尋、金手指碼產生
  storage/    資料夾結構、存檔輪替備份、即時存檔中繼資料、ZIP 備份與還原
  emulation/  EmulatorCore 介面與核心清單
app/    Android（Compose）
  game/       GameActivity（遊戲畫面）、GameSession（ROM/存檔/即時存檔/金手指）、
              VirtualGamepad（多指觸控手把、3DS 類比搖桿）、GameMenu（遊戲內選單）
  library/    遊戲資料夾掃描（DocumentsContract）、ROM 辨識快取
  external/   AzaharLauncher：偵測、下載官方 APK、帶 ROM 開啟
  device/     AndroidGpuProbe：EGL 取 GL_RENDERER、Vulkan 版本、SoC、RAM
  storage/    SafStorageTree（Storage Access Framework）、資料夾權限保存
  rom/        UriRomSource（content:// 隨機讀取，不複製大檔）
  ui/         遊戲庫／裝置與驅動／存檔／金手指 四個分頁
  jniLibs/    libretro 核心（來源與授權見 app/CORES.txt）
libretrodroid/  內嵌的 LibretroDroid 0.14.0（GPLv3），PocketEmu 修改：
              記憶體讀寫、每幀記憶體鎖定、模擬暫停（搜尋 "PocketEmu"）；版本見 UPSTREAM.txt
tools/      make_test_gb.py：產生自製的 GB 測試 ROM
```

## 建置

```bash
# 只測核心邏輯（不需要 Android SDK）
./gradlew :core:test

# 連線 GitHub 的整合測試（金手指資料庫、驅動目錄）
POCKETEMU_LIVE=1 ./gradlew :core:test --tests '*LiveNetworkTest*'

# 建置 APK（需要 Android SDK 35、NDK 27.0.12077973、CMake 3.22.1）
./gradlew :app:assembleDebug

# 簽章的 release 版（明顯比 debug 版流暢）
./gradlew :app:assembleRelease
```

release 簽章金鑰不放在 repo 裡：預設讀取 `~/.android/pocketemu-signing.properties`
（`storeFile`、`storePassword`、`keyAlias`、`keyPassword`），也可用環境變數 `POCKETEMU_SIGNING` 指定。
**之後的更新必須用同一把金鑰簽章**，否則無法覆蓋安裝（要先解除安裝，會清掉 App 內部資料）。

```bash
```

沒有 Android SDK 時，`settings.gradle.kts` 會自動略過 `:app`。

## 主要設計

**驅動推薦**（`core/gpu/DriverRecommender.kt`）
- 2D 主機一律 OpenGL ES + 系統驅動
- 3DS：Adreno 6xx/7xx 主流型號用 Vulkan + Turnip；Adreno 8xx 預設系統驅動，Turnip 列為實驗選項；
  Mali Valhall 以後用系統 Vulkan，Bifrost 以前用 GLES；Xclipse 用 Vulkan；PowerVR 用 GLES
- 驅動目錄會排除 Linux/Wayland 桌面版、Qualcomm 原廠封裝（不可重新散布）；
  指定型號的包（如 `710-720`）只給該型號；`8G2-OneUI` 只給三星 Adreno 740

**金手指**（`core/cheats/`）
- GB/GBA/NDS：ROM CRC32 → No-Intro DAT 標準名稱 → libretro-database `cht/` 模糊比對；
  CRC 對不到時改用遊戲代碼
- 3DS：Title ID → CTRPF-AR-CHEAT-CODES，存成 Azahar 可讀的 `cheats/<TitleID>.txt`
- 用 git trees API 取得檔案清單（contents API 每個目錄上限 1000 筆）

**存檔**（`core/storage/`）——使用者自選資料夾：
```
saves/<系統>/<遊戲鍵>.sav (+ .bak1~3)   states/<系統>/<遊戲鍵>/slotN.state|png|json
cheats/<系統>/   drivers/   backups/   3ds/（Azahar user dir）
```
寫入流程是「先寫 .tmp → 輪替舊檔 → 改名」，中途閃退不會毀掉存檔；還原 ZIP 時也會先保留被覆蓋的檔案，並防止 zip slip。

## Galaxy Z Flip 最佳化

| 情境 | 行為 |
|---|---|
| Flex 模式（半摺疊） | 用 Jetpack WindowManager 偵測摺痕：遊戲畫面在摺痕上方、手把在下方，像掌機一樣 |
| 完全攤開（22:9） | 手把區高度封頂 420dp，多出的空間給遊戲畫面；遊戲畫面避開頂端前鏡頭挖孔 |
| 封面螢幕 | 遊戲全畫面，手把縮小 72% 疊在上面，Select/Start/選單移到角落 |
| 封面 ↔ 主螢幕切換 | Activity 不重建，遊戲畫面（GL surface）不會中斷 |
| 120Hz 螢幕 | 遊戲時切到 60Hz 模式，讓 LibretroDroid 走垂直同步（120Hz 下會改用軟體計時，畫面易抖、較耗電） |
| 效能 | ADPF 效能提示：每幀回報模擬耗時給系統排程器，維持穩定時脈 |
| GPU | Flip5（Adreno 740 + One UI）→ One UI 專用 Turnip；Flip6（Adreno 750）→ Turnip；Flip7（Xclipse 950）→ 系統 Vulkan |

版面計算在 `core/layout/GameLayout.kt`（純 Kotlin，有單元測試）。

## 遊戲內功能

- **即時存檔**：10 個槽（槽 0 = 離開時自動存檔，下次開啟會詢問是否繼續），附縮圖與時間；
  核心版本不同時會提示
- **遊戲內存檔**：每 30 秒與切到背景時同步；`.bak1～.bak3` 是最近 3 次「開始遊玩前」的版本
- **金手指**：遊戲內一鍵自動搜尋資料庫並套用（mGBA：GameShark/AR/CodeBreaker；melonDS DS：Action Replay）
- **記憶體搜尋**：新搜尋 → 等於 / 變大 / 變小 / 沒變 / 變了；結果可「鎖定」（原生層每幀寫回）或「存成金手指」
- 快轉 1x/2x/4x、重新開機、實體手把（LibretroDroid 內建支援）

## 實機測試（Android 14 模擬器，arm64 轉譯）

`tools/` 裡有自製的測試 ROM 產生器（不含任何商業遊戲內容）：

```bash
python3 tools/make_test_gb.py test.gb     # MBC1+SRAM，主迴圈遞增 WRAM 0xC000 並寫入 SRAM
python3 tools/make_test_nds.py test.nds   # ARM9 遞增 0x02100000；ARM7 開 VBlank 中斷（tools/nds/arm7.s）
```

已驗證：SAF 選資料夾、遊戲庫掃描、mGBA / melonDS DS 啟動、遊戲內存檔每 30 秒同步到 SAF 資料夾、
即時存檔（含縮圖、離開時自動存檔、重開詢問繼續）、記憶體搜尋與每幀鎖定、存成金手指（GB GameShark、
NDS Action Replay）、ZIP 完整備份與還原、直向／橫向切換不重建畫面、citra 核心載入與錯誤訊息。

## 已知限制

- **NDS 金手指需要關閉 JIT**：melonDS 在 JIT 模式下不會執行 Action Replay，所以有啟用金手指的遊戲會自動
  改用直譯器（較吃 CPU）；遊戲中途才開啟金手指時，要重新開啟遊戲才會生效
- **ROM 讀取方式**：有「所有檔案存取權」（Android 11+，選用）時直接讀原檔；沒有的話先複製到快取
  （最多保留 2 個）。3DS 大檔第一次開啟會比較慢
- 內建 citra 只讀「已解密」的 3DS 檔案；加密檔請改用 Azahar
- 內建 3DS 核心尚未在實體手機上測試（模擬器只驗證到核心載入）；Azahar 的下載與開啟流程也未在模擬器上實測

- 內建 citra 核心不支援金手指與記憶體搜尋 → 3DS 金手指請用 Azahar（把 Azahar 的使用者資料夾設為 `3ds/`）
- 驅動推薦與 Turnip 下載適用於 Azahar；內建核心都走 OpenGL ES 系統驅動
- NDS 的 R4 `usrcheat.dat`、CIA 檔的 Title ID 尚未支援
- 虛擬手把的位置與大小還不能自訂

## 法律注意事項

- 本 App 不附帶任何 BIOS、韌體、金鑰或遊戲，使用者必須自行提供合法擁有的檔案
  （melonDS DS 內建的是開源的替代 BIOS；mGBA 使用 HLE BIOS）
- 整合的核心皆為 GPL 相容授權，因此整個 App 以 GPLv3 釋出
- 名稱與圖示避免使用任天堂商標
