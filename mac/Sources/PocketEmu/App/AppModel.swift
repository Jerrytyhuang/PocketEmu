import AppKit
import Combine
import os
import PocketEmuCore

private let log = Logger(subsystem: "app.pocketemu.mac", category: "library")

enum AppPaths {
    static let appSupport: URL = {
        let u = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("PocketEmu")
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }()

    static let caches: URL = {
        let u = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("PocketEmu")
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }()

    /// 核心自己的資料（BIOS、韌體、melonDS 的 SD 卡映像）
    static func coreData(_ system: GameSystem) -> URL {
        appSupport.appendingPathComponent("cores/\(system.folderName)")
    }

    /// 預設的使用者資料夾（存檔、即時存檔、金手指）
    static var defaultStorageRoot: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("PocketEmu")
    }
}

struct GameEntry: Identifiable, Hashable {
    var id: URL { url }
    let url: URL
    let identity: GameIdentity
    var title: String { url.deletingPathExtension().lastPathComponent }
}

/// ROM 辨識結果快取：以「路徑 + 大小 + 修改時間」為鍵，避免每次啟動都重算 CRC
final class IdentityCache {
    private struct Entry: Codable { let size: Int64; let mtime: Double; let identity: GameIdentity }
    private var entries: [String: Entry]
    private let file = AppPaths.caches.appendingPathComponent("identities.json")
    private let lock = NSLock()

    init() {
        entries = (try? JSONDecoder().decode([String: Entry].self, from: Data(contentsOf: file))) ?? [:]
    }

    func identify(_ url: URL) -> GameIdentity? {
        let attrs = try? FileManager.default.attributesOfItem(atPath: url.path)
        let size = (attrs?[.size] as? NSNumber)?.int64Value ?? -1
        let mtime = (attrs?[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0
        if let e = lock.withLock({ entries[url.path] }), e.size == size, e.mtime == mtime { return e.identity }
        guard let rom = try? FileRomSource(url: url) else { return nil }
        let system = GameSystem.fromFileName(url.lastPathComponent)
        guard let id = GameIdentifier.identify(rom, computeCrc: system != .n3ds) else { return nil }
        lock.withLock { entries[url.path] = Entry(size: size, mtime: mtime, identity: id) }
        return id
    }

    func save() {
        let snapshot = lock.withLock { entries }
        try? JSONEncoder().encode(snapshot).write(to: file)
    }
}

@MainActor
final class AppModel: ObservableObject {
    @Published var romFolders: [URL] { didSet { saveFolders() } }
    @Published var storageRoot: URL { didSet { UserDefaults.standard.set(storageRoot.path, forKey: "storageRoot"); setupTree() } }
    @Published private(set) var games: [GameEntry] = []
    @Published private(set) var scanning = false
    @Published private(set) var scanProgress = ""
    @Published var session: GameSession?
    @Published var alert: String?
    @Published private(set) var tree: StorageTree

    let azahar = AzaharLauncher()
    private let identities = IdentityCache()

    init() {
        let d = UserDefaults.standard
        romFolders = (d.stringArray(forKey: "romFolders") ?? []).map { URL(fileURLWithPath: $0) }
        // 開發測試用：POCKETEMU_STORAGE 環境變數可以暫時指定存檔資料夾
        let root = ProcessInfo.processInfo.environment["POCKETEMU_STORAGE"].map { URL(fileURLWithPath: $0) }
            ?? d.string(forKey: "storageRoot").map { URL(fileURLWithPath: $0) } ?? AppPaths.defaultStorageRoot
        storageRoot = root
        tree = StorageTree(root: root)
        setupTree()
    }

    private func setupTree() {
        try? FileManager.default.createDirectory(at: storageRoot, withIntermediateDirectories: true)
        tree = StorageTree(root: storageRoot)
        StorageLayout.initialize(tree)
    }

    private func saveFolders() {
        UserDefaults.standard.set(romFolders.map(\.path), forKey: "romFolders")
    }

    // MARK: 遊戲庫

    func addFolder() {
        let panel = NSOpenPanel()
        panel.canChooseDirectories = true
        panel.canChooseFiles = false
        panel.allowsMultipleSelection = true
        panel.message = "選擇放遊戲 ROM 的資料夾（會包含子資料夾）"
        panel.prompt = "加入"
        guard panel.runModal() == .OK else { return }
        for u in panel.urls where !romFolders.contains(u) { romFolders.append(u) }
        rescan()
    }

    func removeFolder(_ url: URL) {
        romFolders.removeAll { $0 == url }
        rescan()
    }

    func rescan() {
        guard !scanning else { return }
        scanning = true
        scanProgress = "掃描中…"
        let folders = romFolders
        let identities = self.identities
        Task.detached(priority: .userInitiated) {
            let files = Self.romFiles(in: folders)
            var found: [GameEntry] = []
            for (i, u) in files.enumerated() {
                if i % 5 == 0 {
                    let msg = "辨識遊戲 \(i + 1)/\(files.count)…"
                    await MainActor.run { self.scanProgress = msg }
                }
                if let id = identities.identify(u) { found.append(GameEntry(url: u, identity: id)) }
            }
            identities.save()
            let sorted = found.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
            await MainActor.run {
                self.games = sorted
                self.scanning = false
                self.scanProgress = ""
                log.info("遊戲庫：\(sorted.count) 個遊戲")
            }
        }
    }

    /// 遞迴列出資料夾裡所有 ROM（同步函式，在背景 Task 呼叫）
    nonisolated private static func romFiles(in folders: [URL]) -> [URL] {
        let fm = FileManager.default
        var files: [URL] = []
        for folder in folders {
            guard let e = fm.enumerator(at: folder, includingPropertiesForKeys: [.isRegularFileKey], options: [.skipsHiddenFiles, .skipsPackageDescendants]) else { continue }
            while let u = e.nextObject() as? URL {
                if GameSystem.allExtensions.contains(u.pathExtension.lowercased()) { files.append(u) }
            }
        }
        return files
    }

    // MARK: 開始遊戲

    func openFile() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = []
        panel.allowsOtherFileTypes = true
        panel.message = "選擇遊戲 ROM（.gb .gbc .gba .nds .3ds .cci .cxi .3dsx）"
        guard panel.runModal() == .OK, let u = panel.url else { return }
        play(url: u)
    }

    /// 回傳 true 表示要開遊戲視窗
    @discardableResult
    func play(url: URL) -> Bool {
        guard let id = identities.identify(url) else {
            alert = "無法辨識這個檔案：\(url.lastPathComponent)"
            return false
        }
        identities.save()
        return play(GameEntry(url: url, identity: id))
    }

    /// 回傳 true 表示要開遊戲視窗（3DS 交給外部 App）
    @discardableResult
    func play(_ game: GameEntry) -> Bool {
        if game.identity.system == .n3ds && CoreDescriptor.core(for: .n3ds).backend == .externalApp {
            azahar.launch(rom: game.url, identity: game.identity, tree: tree) { [weak self] err in
                if let err { self?.alert = err }
            }
            return false
        }
        if let s = session {
            if s.romURL == game.url { return true }
            s.close()
        }
        let s = GameSession(romURL: game.url, identity: game.identity, tree: tree)
        s.start()
        if let err = s.errorMessage {
            alert = err
            return false
        }
        session = s
        return true
    }

    func closeSession() {
        session?.close()
        session = nil
    }

    // MARK: 備份

    func backup(includeStates: Bool) {
        let bm = BackupManager(tree: tree)
        let path = bm.defaultBackupPath(includeStates: includeStates)
        do {
            let m = try bm.createBackup(to: tree.url(path), includeStates: includeStates)
            alert = "已備份 \(m.files.count) 個檔案到\n\(path)"
            NSWorkspace.shared.activateFileViewerSelecting([try tree.url(path)])
        } catch {
            alert = "備份失敗：\(error.localizedDescription)"
        }
    }

    func restore() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.zip]
        panel.directoryURL = try? tree.url(StorageLayout.backups)
        panel.message = "選擇 PocketEmu 備份檔（Android 版的備份也可以）"
        guard panel.runModal() == .OK, let u = panel.url else { return }
        do {
            let r = try BackupManager(tree: tree).restore(from: u)
            alert = "還原 \(r.restored.count) 個檔案，略過 \(r.skipped.count) 個（相同或不允許的路徑）。\n被覆蓋的遊戲內存檔已保留為 .bak1。"
        } catch {
            alert = "還原失敗：\(error.localizedDescription)"
        }
    }

    func chooseStorageRoot() {
        let panel = NSOpenPanel()
        panel.canChooseDirectories = true
        panel.canChooseFiles = false
        panel.canCreateDirectories = true
        panel.directoryURL = storageRoot
        panel.message = "選擇存檔資料夾（可以選 iCloud Drive 或同步資料夾，也可以直接用 Android 版的資料夾）"
        guard panel.runModal() == .OK, let u = panel.url else { return }
        storageRoot = u
    }
}
