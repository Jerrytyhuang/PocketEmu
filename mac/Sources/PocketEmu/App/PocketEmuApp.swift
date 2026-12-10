import AppKit
import PocketEmuCore
import SwiftUI

@main
struct Main {
    static func main() {
        // 無畫面的自我測試：PocketEmu --smoke <ROM> [幀數]
        if let i = CommandLine.arguments.firstIndex(of: "--smoke") {
            exit(SmokeTest.run(Array(CommandLine.arguments[(i + 1)...])))
        }
        PocketEmuApp.main()
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    var model: AppModel? { didSet { openPending() } }
    private var launched = false
    /// 從 Finder 開檔冷啟動時，open 事件會比 App 啟動完成（與 SwiftUI 設定 model）更早到
    private var pendingURLs: [URL] = []

    func applicationDidFinishLaunching(_ notification: Notification) {
        launched = true
        defer { openPending() }
        // swift run 啟動時不是 .app，要手動變成一般 App 才有選單列與 Dock 圖示
        NSApp.setActivationPolicy(.regular)
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }

    func applicationWillTerminate(_ notification: Notification) {
        // 結束 App 時也要寫入存檔
        MainActor.assumeIsolated { model?.closeSession() }
    }

    func application(_ application: NSApplication, open urls: [URL]) {
        pendingURLs.append(contentsOf: urls)
        openPending()
    }

    /// 等 App 啟動完成、model 就緒後才開始遊戲；在啟動途中初始化 AVAudioEngine 會卡住主執行緒
    private func openPending() {
        guard launched, let model, let u = pendingURLs.first else { return }
        pendingURLs.removeAll()
        DispatchQueue.main.async {
            MainActor.assumeIsolated {
                if model.play(url: u) { NotificationCenter.default.post(name: .openGameWindow, object: nil) }
            }
        }
    }
}

extension Notification.Name {
    static let openGameWindow = Notification.Name("PocketEmu.openGameWindow")
}

struct PocketEmuApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @StateObject private var model = AppModel()

    var body: some Scene {
        Window("PocketEmu", id: "library") {
            LibraryView()
                .environmentObject(model)
                .onAppear { delegate.model = model }
        }
        .defaultSize(width: 960, height: 640)
        .commands { AppCommands(model: model) }

        Window("遊戲", id: "game") {
            GameWindow()
                .environmentObject(model)
        }
        .defaultSize(width: 720, height: 540)
        .commands { GameCommands(model: model) }

        Settings {
            SettingsView()
                .environmentObject(model)
        }
    }
}

struct AppCommands: Commands {
    @ObservedObject var model: AppModel
    @Environment(\.openWindow) private var openWindow

    var body: some Commands {
        CommandGroup(replacing: .newItem) {
            Button("開啟 ROM…") {
                model.openFile()
                if model.session != nil { openWindow(id: "game") }
            }
            .keyboardShortcut("o")
            Button("加入遊戲資料夾…") { model.addFolder() }
                .keyboardShortcut("o", modifiers: [.command, .shift])
            Button("重新掃描遊戲庫") { model.rescan() }
                .keyboardShortcut("r", modifiers: [.command, .shift])
            Divider()
            Button("在 Finder 中顯示存檔資料夾") { NSWorkspace.shared.open(model.storageRoot) }
            Button("備份存檔…") { model.backup(includeStates: false) }
            Button("完整備份（含即時存檔）…") { model.backup(includeStates: true) }
            Button("從備份還原…") { model.restore() }
        }
    }
}

struct GameCommands: Commands {
    @ObservedObject var model: AppModel

    var body: some Commands {
        CommandMenu("遊戲") {
            let s = model.session
            Button(s?.paused == true ? "繼續" : "暫停") { s?.paused.toggle() }
                .keyboardShortcut("p")
                .disabled(s == nil)
            Button("重新開始") { s?.reset() }
                .keyboardShortcut("r", modifiers: [.command, .option])
                .disabled(s == nil)
            Button("截圖") { s?.saveScreenshot() }
                .keyboardShortcut("s", modifiers: [.command, .shift])
                .disabled(s == nil)
            Divider()
            Menu("即時存檔") {
                ForEach(1...9, id: \.self) { slot in
                    Button("存到槽 \(slot)") { s?.saveState(slot: slot) }
                        .keyboardShortcut(KeyEquivalent(Character("\(slot)")), modifiers: [.command, .shift])
                }
            }
            .disabled(s == nil)
            Menu("讀取即時存檔") {
                Button("自動存檔（上次結束時）") { s?.loadState(slot: StorageLayout.autoSlot) }
                ForEach(1...9, id: \.self) { slot in
                    Button("讀取槽 \(slot)") { s?.loadState(slot: slot) }
                        .keyboardShortcut(KeyEquivalent(Character("\(slot)")), modifiers: .command)
                }
            }
            .disabled(s == nil)
            Divider()
            Menu("速度") {
                ForEach([1, 2, 4, 8], id: \.self) { x in
                    Button("\(x)×") { s?.speed = x }
                }
            }
            .disabled(s == nil)
            if s?.identity.system == .nds {
                Menu("NDS 畫面版面") {
                    ForEach(NdsLayout.allCases) { l in
                        Button(l.label) { s?.ndsLayout = l }
                    }
                }
            }
        }
    }
}
