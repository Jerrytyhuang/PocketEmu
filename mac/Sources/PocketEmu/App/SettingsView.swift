import AppKit
import PocketEmuCore
import SwiftUI

struct SettingsView: View {
    var body: some View {
        TabView {
            StorageSettings().tabItem { Label("存檔", systemImage: "externaldrive") }
            ControlSettings().tabItem { Label("控制", systemImage: "keyboard") }
            CoreSettings().tabItem { Label("核心", systemImage: "cpu") }
        }
        .frame(width: 560, height: 460)
    }
}

private struct StorageSettings: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        Form {
            Section("存檔資料夾") {
                LabeledContent("位置") {
                    Text(model.storageRoot.path).textSelection(.enabled).lineLimit(2).truncationMode(.middle)
                }
                HStack {
                    Button("變更…") { model.chooseStorageRoot() }
                    Button("在 Finder 中顯示") { NSWorkspace.shared.open(model.storageRoot) }
                }
                Text("資料夾結構與 Android 版 PocketEmu 相同（saves/、states/、cheats/、3ds/）。放在 iCloud Drive 或 Syncthing 資料夾，就能和手機共用遊戲內存檔。")
                    .font(.callout).foregroundStyle(.secondary)
            }
            Section("備份") {
                HStack {
                    Button("備份存檔") { model.backup(includeStates: false) }
                    Button("完整備份") { model.backup(includeStates: true) }
                    Button("從備份還原…") { model.restore() }
                }
            }
        }
        .formStyle(.grouped)
    }
}

private struct ControlSettings: View {
    @State private var map = KeyMap.current
    @State private var listening: RetroButton?
    @State private var monitor: Any?

    var body: some View {
        Form {
            Section("鍵盤") {
                ForEach(RetroButton.configurable, id: \.self) { b in
                    LabeledContent(b.label) {
                        Button(listening == b ? "請按下按鍵…" : keys(for: b)) { listen(b) }
                            .frame(minWidth: 140)
                    }
                }
                LabeledContent("快轉（按住）") { Text(KeyMap.name(KeyMap.fastForward)).foregroundStyle(.secondary) }
                Button("恢復預設") { KeyMap.reset(); map = KeyMap.current }
            }
            Section("遊戲手把") {
                Text("支援 Xbox、PlayStation、Switch Pro 與 MFi 手把（藍牙或 USB）。按鍵依位置對應：下 = B、右 = A、左 = Y、上 = X；按下右類比搖桿快轉，Home 鍵暫停。")
                    .font(.callout).foregroundStyle(.secondary)
            }
            Section("NDS 觸控") {
                Text("在下螢幕用滑鼠或觸控板點按、拖曳，就等於觸控筆。").font(.callout).foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .onDisappear(perform: stopListening)
    }

    private func keys(for b: RetroButton) -> String {
        let k = map.filter { $0.value == b }.keys.sorted().map(KeyMap.name)
        return k.isEmpty ? "（未設定）" : k.joined(separator: "、")
    }

    private func listen(_ b: RetroButton) {
        stopListening()
        listening = b
        monitor = NSEvent.addLocalMonitorForEvents(matching: [.keyDown, .flagsChanged]) { e in
            if e.type == .flagsChanged && e.modifierFlags.intersection([.shift, .control, .option]).isEmpty { return nil }
            if e.keyCode != KeyMap.fastForward {
                map = map.filter { $0.value != b && $0.key != e.keyCode }
                map[e.keyCode] = b
                KeyMap.current = map
            }
            stopListening()
            return nil
        }
    }

    private func stopListening() {
        if let m = monitor { NSEvent.removeMonitor(m) }
        monitor = nil
        listening = nil
    }
}

private struct CoreSettings: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        Form {
            Section("內建核心（libretro）") {
                ForEach(CoreDescriptor.all.filter { $0.backend == .libretro }, id: \.id) { c in
                    LabeledContent(c.displayName) {
                        VStack(alignment: .trailing) {
                            Text(c.systems.map(\.displayName).sorted().joined(separator: "、")).font(.caption)
                            Text(c.libraryURL == nil ? "找不到核心檔案" : c.license)
                                .font(.caption).foregroundStyle(c.libraryURL == nil ? .red : .secondary)
                        }
                    }
                }
            }
            Section("3DS 執行方式") {
                Picker("3DS 遊戲", selection: Binding(get: { N3dsMode.current }, set: { N3dsMode.current = $0; model.objectWillChange.send() })) {
                    ForEach(N3dsMode.allCases) { Text($0.label).tag($0) }
                }
                Text("內建：直接在 PocketEmu 視窗裡玩，存檔放在存檔資料夾的 3ds/builtin/（可同步、備份）。macOS 的 OpenGL 版本不夠新（Azahar 需要 4.3），目前只能用軟體渲染，速度很慢，僅供嘗試。\n外部：交給 Azahar App（Metal / MoltenVK），速度快很多。加密的遊戲需要把 aes_keys.txt 放到 3ds/builtin/Azahar/sysdata/。")
                    .font(.callout).foregroundStyle(.secondary)
                if CoreDescriptor.azaharBuiltin.libraryURL == nil {
                    Text("找不到內建 3DS 核心（azahar_libretro.dylib），會改用外部 Azahar。").font(.callout).foregroundStyle(.red)
                }
            }
            Section("3DS：Azahar（外部 App）") {
                LabeledContent("狀態") {
                    Text(model.azahar.installedURL?.path ?? "未安裝").foregroundStyle(.secondary)
                }
                HStack {
                    Button(model.azahar.isInstalled ? "更新到最新版" : "下載並安裝") {
                        Task {
                            do { _ = try await model.azahar.install() } catch { model.alert = error.localizedDescription }
                        }
                    }
                    .disabled(model.azahar.downloading)
                    if model.azahar.downloading { ProgressView().controlSize(.small); Text(model.azahar.progress).font(.caption) }
                }
                Text("3DS 遊戲交給 Azahar 執行（macOS 原生版，效能最好）。PocketEmu 會帶 ROM 開啟它，並把 3ds/cheats/ 的金手指同步過去。")
                    .font(.callout).foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
    }
}
