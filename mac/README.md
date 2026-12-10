# PocketEmu for Mac

PocketEmu 的 macOS 版：用 Swift / SwiftUI 寫的 GB / GBC / GBA / NDS / 3DS 模擬器前端（GPLv3）。

| 主機 | 核心 | 整合方式 |
|---|---|---|
| GB / GBC / GBA | [mGBA](https://github.com/libretro/mgba)（MPL-2.0） | 內建（libretro .dylib，打包在 .app） |
| NDS | [melonDS DS](https://github.com/JesseTG/melonds-ds)（GPLv3，內建開源 BIOS） | 內建（libretro .dylib，打包在 .app） |
| 3DS（建議） | [Azahar](https://github.com/azahar-emu/azahar)（GPLv2+） | 外部 App：App 內一鍵下載安裝，遊戲庫直接帶 ROM 開啟 |
| 3DS（實驗性） | Azahar libretro 核心（GPLv2+） | 內建（軟體渲染，在設定中切換；速度很慢） |

內建 3DS 只能用軟體渲染：Azahar 的 OpenGL 渲染器需要 OpenGL 4.3，macOS 只到 4.1；
要流暢執行需要實作 libretro 的 Vulkan 硬體渲染（MoltenVK），列在待辦。
內建 3DS 的資料（3DS 存檔、SD 卡、`sysdata/aes_keys.txt`、金手指）放在存檔資料夾的 `3ds/builtin/Azahar/`。

## 與 Android 版共用

- **存檔資料夾結構相同**（`saves/`、`states/`、`cheats/`、`3ds/`、`backups/`），檔名鍵也相同，
  所以遊戲內存檔（`.sav`）可以直接在手機和 Mac 之間複製；把存檔資料夾設在 iCloud Drive / Syncthing 就能同步。
- 即時存檔中繼資料（`.json`）與備份 ZIP 格式相同，Android 版的備份可以在 Mac 還原。
- 即時存檔本身依核心版本而定，跨平台不保證能讀（重要進度以遊戲內存檔為準）。

## 功能

- 遊戲庫：加入 ROM 資料夾，自動辨識主機與遊戲（header 檢查、CRC32、3DS Title ID），辨識結果快取
- 遊玩：音訊驅動同步、按住 Tab 快轉、整數倍縮放、NDS 版面切換（上下 / 左右 / 混合）、滑鼠 = NDS 觸控筆
- 控制：鍵盤（可自訂）、Xbox / PlayStation / Switch Pro / MFi 手把
- 存檔：遊戲內存檔每 30 秒同步、開始遊玩前自動輪替 `.bak1~3`、結束時自動快照（槽 0）、即時存檔槽 1–9（含截圖）
- 金手指：從 libretro-database / CTRPF 自動搜尋下載、手動新增、記憶體搜尋與鎖定、轉成原生金手指碼
- 備份：ZIP 備份與還原（防 zip slip）

### 預設按鍵

| 按鈕 | 鍵盤 | 按鈕 | 鍵盤 |
|---|---|---|---|
| 十字鍵 | 方向鍵 | L / R | Q / W |
| A / B | X / Z | Start | Return |
| X / Y | S / A | Select | 右 Shift、Delete |
| ZL / ZR（3DS） | E / R | 快轉（按住） | Tab |
| 暫停 | ⌘P | | |
| 存到槽 N | ⇧⌘N | 讀取槽 N | ⌘N |

## 專案結構

```
Package.swift
Sources/
  CLibretro/      libretro.h ＋ 變長參數 log callback 的 C 墊片
  PocketEmuCore/  純 Swift，不依賴 AppKit（對應 Android 版 core/）
                  GameIdentifier、SaveManager、Storage、Cheats、CheatFinder、MemorySearch、BackupManager
  PocketEmu/      macOS App
    Libretro/     LibretroCore（dlopen 載入核心、環境回呼、像素格式轉換）、CoreRegistry
    Game/         GameSession、EmulationThread、AudioOutput（AVAudioEngine）、GameView、
                  InputMapping（鍵盤 / GameController）、即時存檔 / 金手指 / 記憶體搜尋畫面
    External/     AzaharLauncher（3DS）
    App/          SwiftUI App、遊戲庫、設定、--smoke 自我測試
Tests/PocketEmuCoreTests/   swift-testing 單元測試（從 Android 版的測試移植）
scripts/
  fetch-cores.sh  從 libretro buildbot 下載 macOS 核心到 Cores/<arch>/（不進 git）
  build-app.sh    建置並簽章 dist/PocketEmu.app
```

## 建置

開發與單元測試只需要 Xcode Command Line Tools（Swift 6.1 以上）；建置 Universal 版（Intel + Apple Silicon）需要完整的 Xcode。需要 macOS 14 以上。

```bash
cd mac

# 單元測試
swift test

# 下載核心（本機架構；也可指定 x86_64 / arm64）
scripts/fetch-cores.sh

# 直接執行（開發用）
swift run PocketEmu

# 核心整合的自我測試（無畫面）：辨識 ROM → 載入核心 → 跑 600 幀 → 即時存檔來回
python3 ../tools/make_test_gb.py /tmp/test.gb
swift run -c release PocketEmu --smoke /tmp/test.gb 600

# 建置 Universal .app（ad-hoc 簽章，會自動下載兩種架構的核心並用 lipo 合併）
# --native 只建本機架構（沒有 Xcode 時自動退回）；--install 會複製到 /Applications
scripts/build-app.sh
```

## 待辦

- 內建 3DS 的 Vulkan 硬體渲染（libretro Vulkan 介面 + MoltenVK + CAMetalLayer），讓內建 3DS 達到可玩的速度
- NDS 的 OpenGL 渲染器（高解析度 3D）
- 公證（需要 Apple Developer ID；目前是 ad-hoc 簽章，別台 Mac 第一次開啟要右鍵 →「打開」）
- App 圖示
