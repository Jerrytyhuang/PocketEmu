# PocketEmu for PC

PocketEmu 的 PC 版（主要支援 Windows，也能在 Linux 執行）：Kotlin + Compose Desktop 寫的 GB / GBC / GBA / NDS / 3DS 模擬器前端（GPLv3）。

和 Android 版共用 [`core/`](../core) 模組（ROM 辨識、存檔、金手指、記憶體搜尋、備份），PC 版只寫桌面專屬的部分。

| 主機 | 核心 | 整合方式 |
|---|---|---|
| GB / GBC / GBA | [mGBA](https://github.com/libretro/mgba)（MPL-2.0） | 內建（libretro .dll，用 JNA 載入） |
| NDS | [melonDS DS](https://github.com/JesseTG/melonds-ds)（GPLv3，內建開源 BIOS） | 內建（libretro .dll，用 JNA 載入） |
| 3DS（建議） | [Azahar](https://github.com/azahar-emu/azahar)（GPLv2+） | 外部程式：App 內一鍵下載可攜版，遊戲庫直接帶 ROM 開啟 |
| 3DS（實驗性） | Azahar libretro 核心（GPLv2+） | 內建（軟體渲染，在設定中切換；速度很慢） |

內建 3DS 目前只用軟體渲染（Azahar 的 OpenGL 渲染需要前端提供 OpenGL 4.3 context，列在待辦）。
資料（3DS 存檔、SD 卡、`sysdata/aes_keys.txt`、金手指）放在存檔資料夾的 `3ds/builtin/Azahar/`，與 Android / Mac 版相同。

## 與 Android / Mac 版共用

- **存檔資料夾結構相同**（`saves/`、`states/`、`cheats/`、`3ds/`、`backups/`），檔名鍵也相同，
  所以遊戲內存檔（`.sav`）可以直接在手機、Mac、PC 之間複製；把存檔資料夾設在 OneDrive / Google Drive / Syncthing 就能同步。
- 即時存檔中繼資料（`.json`）與備份 ZIP 格式相同，Android 版與 Mac 版的備份可以在 PC 還原。
- 即時存檔本身依核心版本而定，跨平台不保證能讀（重要進度以遊戲內存檔為準）。

## 功能

- 遊戲庫：加入 ROM 資料夾，自動辨識主機與遊戲（header 檢查、CRC32、3DS Title ID），辨識結果快取
- 遊玩：音訊驅動同步（48 kHz 重新取樣）、按住 Tab 快轉、整數倍縮放、平滑濾鏡、NDS 版面切換、滑鼠 = NDS 觸控筆
- 控制：鍵盤（可自訂）、Xbox / PlayStation / Switch Pro 手把（SDL GameController，依位置對應）
- 存檔：遊戲內存檔每 30 秒同步、開始遊玩前自動輪替 `.bak1~3`、結束時（含登出 / 關機）自動快照（槽 0）、即時存檔槽 1–9（含截圖）
- 金手指：從 libretro-database / CTRPF 自動搜尋下載、手動新增、記憶體搜尋與鎖定
- 備份：ZIP 備份與還原（防 zip slip）

### 預設按鍵

| 按鈕 | 鍵盤 | 按鈕 | 鍵盤 |
|---|---|---|---|
| 十字鍵 | 方向鍵 | L / R | Q / W |
| A / B | X / Z | Start | Enter |
| X / Y | S / A | Select | 右 Shift、Backspace |
| 快轉（按住） | Tab | 暫停 | Ctrl+P |
| 存到槽 N | Shift+F1–F9 | 讀取槽 N | F1–F9 |
| 截圖 | F12 | 重新開始 | Ctrl+R |
| ZL / ZR（3DS） | E / R | | |

## 專案結構

```
pc/
  build.gradle.kts   Compose Desktop 設定、fetchCores 任務、MSI / EXE 打包
  resources/<平台>/cores/   fetchCores 下載的核心（不進 git，打包時放進 App）
  src/main/kotlin/app/pocketemu/pc/
    libretro/   LibretroCore（JNA 載入核心、環境回呼、像素格式）、NativeGuards（見下方）
    game/       GameSession（模擬執行緒、存檔、即時存檔、金手指）、AudioOutput、
                InputMapping（鍵盤 / 手把）、GameWindow（畫面、選單）、即時存檔 / 金手指 / 記憶體搜尋視窗
    external/   AzaharLauncher（3DS）
    app/        遊戲庫、存檔與備份、設定
    SmokeTest   --smoke 自我測試（含 JVM 訊號壓力測試）
```

### NativeGuards：為什麼 NDS 不用 JIT

JVM 會刻意觸發 SIGSEGV（Windows 是存取違規）來做安全點、null 檢查等。melonDS 一建立 NDS 就會註冊自己的處理程式
（給 JIT fastmem 用），而那個處理程式會讀取 thread_local 的 `NDS::Current`——在 JVM 自己的執行緒上是 null，結果整個 JVM 卡死。
PC 版在 macOS / Linux 會於呼叫核心後恢復 JVM 的訊號處理程式，在 Windows 則修補核心 DLL 的匯入表，讓
`AddVectoredExceptionHandler` 不生效。代價是不能使用 JIT（fastmem 需要那個處理程式），所以 NDS 一律用直譯器執行。
Azahar 的 dynarmic 也有 fastmem 處理程式，但它會把不屬於自己的錯誤正確轉交給 JVM，所以不套用 NativeGuards
（自我測試的壓力測試會驗證這點）。

## 建置

需要 JDK 17 以上（建議 21）。

```bash
# 單元測試（core + pc）
./gradlew :core:test :pc:test

# 下載本機平台的核心到 pc/resources/<平台>/cores/
./gradlew :pc:fetchCores

# 直接執行（開發用；macOS 也能跑，但 Mac 使用者請用 Swift 版）
./gradlew :pc:run

# 核心整合的自我測試（無畫面）
python3 tools/make_test_gb.py /tmp/test.gb
./gradlew :pc:run --args="--smoke /tmp/test.gb 600"

# 打包（要在目標平台上執行）：Windows → MSI / EXE，Linux → DEB
./gradlew :pc:packageMsi :pc:packageExe
./gradlew :pc:createDistributable   # 免安裝版資料夾
```

GitHub Actions（[`.github/workflows/pc.yml`](../.github/workflows/pc.yml)）會在 Windows 上跑測試、自我測試並打包。

開發時可以用 `POCKETEMU_STORAGE=<資料夾>` 暫時指定存檔資料夾、`POCKETEMU_CORES=<資料夾>` 指定核心位置。

## 待辦

- 內建 3DS 的 OpenGL 硬體渲染（libretro HW render + OpenGL 4.3 context，例如 LWJGL），讓內建 3DS 達到可玩的速度
- 程式碼簽章（未簽章的安裝檔第一次執行時 SmartScreen 會警告）
- App 圖示
