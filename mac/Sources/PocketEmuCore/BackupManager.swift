import Foundation

public struct BackupManifest: Codable, Sendable {
    public var app = "PocketEmu"
    public var formatVersion = 1
    public var createdAtEpochMs: Int64
    public var includesStates: Bool
    public var files: [String]
}

public struct RestoreReport: Sendable {
    public var restored: [String] = []
    public var skipped: [String] = []
}

/// ZIP 備份 / 還原（格式與 Android 版相同，兩邊的備份可以互相還原）。
/// 壓縮與解壓縮交給系統內建的 /usr/bin/ditto。
public final class BackupManager {
    private let tree: StorageTree
    private let clock: () -> Int64

    public init(tree: StorageTree, clock: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }) {
        self.tree = tree
        self.clock = clock
    }

    private static let allowed = [StorageLayout.saves, StorageLayout.cheats, StorageLayout.states, StorageLayout.cheats3ds, StorageLayout.builtin3ds]

    public func collect(includeStates: Bool) -> [String] {
        var dirs = [StorageLayout.saves, StorageLayout.cheats, StorageLayout.cheats3ds]
        if includeStates { dirs += [StorageLayout.states, StorageLayout.builtin3ds] }
        return dirs.flatMap(tree.walkFiles)
            .filter { !$0.hasSuffix(".tmp") && $0.range(of: #"\.bak\d+$"#, options: .regularExpression) == nil && !$0.hasSuffix(".DS_Store") }
            .sorted()
    }

    /// 備份檔名，例如 backups/2026-11-28_143000_full.zip
    public func defaultBackupPath(includeStates: Bool) -> String {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd_HHmmss"
        f.locale = Locale(identifier: "en_US_POSIX")
        let stamp = f.string(from: Date(timeIntervalSince1970: Double(clock()) / 1000))
        return "\(StorageLayout.backups)/\(stamp)_\(includeStates ? "full" : "saves").zip"
    }

    @discardableResult
    public func createBackup(to zip: URL, includeStates: Bool) throws -> BackupManifest {
        let files = collect(includeStates: includeStates)
        let manifest = BackupManifest(createdAtEpochMs: clock(), includesStates: includeStates, files: files)
        let staging = FileManager.default.temporaryDirectory.appendingPathComponent("pocketemu-backup-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: staging) }
        let staged = StorageTree(root: staging)
        let enc = JSONEncoder()
        enc.outputFormatting = [.prettyPrinted, .sortedKeys]
        try staged.writeBytes("manifest.json", [UInt8](try enc.encode(manifest)))
        for f in files { try staged.writeBytes(f, try tree.readBytes(f)) }
        try FileManager.default.createDirectory(at: zip.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? FileManager.default.removeItem(at: zip)
        try Self.ditto(["-c", "-k", "--norsrc", "--noextattr", staging.path, zip.path])
        return manifest
    }

    /// 還原。既有的遊戲內存檔不會被直接蓋掉，而是透過 writeWithRotation 保留成 .bak1。
    /// 只接受 saves/、cheats/、states/、3ds/ 下的路徑，避免惡意 ZIP 寫到其他地方（zip slip）。
    public func restore(from zip: URL, overwriteStates: Bool = false) throws -> RestoreReport {
        let staging = FileManager.default.temporaryDirectory.appendingPathComponent("pocketemu-restore-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: staging) }
        // 先列出 ZIP 內容再判斷，不信任解壓縮後的路徑（"../" 在解壓時可能被改寫成看似合法的路徑）
        let entries = try Self.run("/usr/bin/zipinfo", ["-1", zip.path])
            .split(separator: "\n").map(String.init).filter { !$0.isEmpty && !$0.hasSuffix("/") }
        try FileManager.default.createDirectory(at: staging, withIntermediateDirectories: true)
        // Info-ZIP unzip 預設會去掉開頭的 "/" 與 "../"，檔案一定落在 staging 內
        _ = try Self.run("/usr/bin/unzip", ["-qq", "-o", zip.path, "-d", staging.path])
        let staged = StorageTree(root: staging)
        let saver = SaveManager(tree: tree)
        var report = RestoreReport()

        for name in entries.sorted() {
            if name == "manifest.json" || name.hasPrefix("__MACOSX/") { continue }
            let safe = !name.hasPrefix("/") && !name.contains("\\") &&
                !name.split(separator: "/", omittingEmptySubsequences: false).contains { $0 == ".." || $0 == "." || $0.isEmpty } &&
                Self.allowed.contains { name.hasPrefix("\($0)/") }
            guard safe, staged.isFile(name) else { report.skipped.append(name); continue }

            let data = try staged.readBytes(name)
            let exists = tree.exists(name)
            if exists, (try? tree.readBytes(name)) == data {
                report.skipped.append(name)
            } else if name.hasPrefix("\(StorageLayout.states)/") && exists && !overwriteStates {
                report.skipped.append(name)
            } else if name.hasPrefix("\(StorageLayout.saves)/") || name.hasPrefix("\(StorageLayout.builtin3ds)/") {
                try saver.writeWithRotation(name, data)
                report.restored.append(name)
            } else {
                try tree.writeBytes(name, data)
                report.restored.append(name)
            }
        }
        return report
    }

    private static func ditto(_ args: [String]) throws {
        _ = try run("/usr/bin/ditto", args)
    }

    /// 執行系統工具並回傳 stdout
    private static func run(_ tool: String, _ args: [String]) throws -> String {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: tool)
        p.arguments = args
        let out = Pipe(), err = Pipe()
        p.standardOutput = out
        p.standardError = err
        try p.run()
        let data = out.fileHandleForReading.readDataToEndOfFile()
        p.waitUntilExit()
        // unzip 對被清理的路徑會回傳 1（警告），仍視為成功
        let ok = p.terminationStatus == 0 || (tool.hasSuffix("unzip") && p.terminationStatus == 1)
        guard ok else {
            let msg = String(decoding: err.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
            throw NSError(domain: "PocketEmu.Backup", code: Int(p.terminationStatus),
                          userInfo: [NSLocalizedDescriptionKey: "\((tool as NSString).lastPathComponent) 失敗：\(msg)"])
        }
        return String(decoding: data, as: UTF8.self)
    }
}
