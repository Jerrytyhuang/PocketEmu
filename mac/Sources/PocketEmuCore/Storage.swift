import Foundation

public struct StorageEntry: Sendable {
    public let name: String
    public let isDirectory: Bool
    public let size: Int64
    public let lastModified: Date
}

public enum StorageError: Error, LocalizedError {
    case outsideRoot(String)
    case notFound(String)

    public var errorDescription: String? {
        switch self {
        case .outsideRoot(let p): "路徑超出根目錄：\(p)"
        case .notFound(let p): "找不到檔案：\(p)"
        }
    }
}

/// 以「/」分隔相對路徑操作的檔案樹（Mac 上就是一般資料夾，預設 ~/Documents/PocketEmu）。
/// 介面與 Android 版的 StorageTree 對應，所以資料夾結構、存檔可以兩邊互相複製使用。
public final class StorageTree: @unchecked Sendable {
    public let root: URL
    private let fm = FileManager.default

    public init(root: URL) {
        self.root = root.standardizedFileURL.resolvingSymlinksInPath()
    }

    public func url(_ path: String) throws -> URL {
        let u = (path.isEmpty ? root : root.appendingPathComponent(path)).standardizedFileURL
        let rootPath = root.path.hasSuffix("/") ? root.path : root.path + "/"
        guard u.path == root.path || u.path.hasPrefix(rootPath) else { throw StorageError.outsideRoot(path) }
        return u
    }

    public func exists(_ path: String) -> Bool {
        (try? url(path)).map { fm.fileExists(atPath: $0.path) } ?? false
    }

    public func isFile(_ path: String) -> Bool {
        var dir: ObjCBool = false
        guard let u = try? url(path), fm.fileExists(atPath: u.path, isDirectory: &dir) else { return false }
        return !dir.boolValue
    }

    public func list(_ path: String) -> [StorageEntry] {
        guard let u = try? url(path),
              let items = try? fm.contentsOfDirectory(at: u, includingPropertiesForKeys: [.isDirectoryKey, .fileSizeKey, .contentModificationDateKey])
        else { return [] }
        return items.map { item in
            let v = try? item.resourceValues(forKeys: [.isDirectoryKey, .fileSizeKey, .contentModificationDateKey])
            return StorageEntry(
                name: item.lastPathComponent,
                isDirectory: v?.isDirectory ?? false,
                size: Int64(v?.fileSize ?? 0),
                lastModified: v?.contentModificationDate ?? .distantPast
            )
        }
    }

    public func readBytes(_ path: String) throws -> [UInt8] {
        let u = try url(path)
        guard isFile(path) else { throw StorageError.notFound(path) }
        return [UInt8](try Data(contentsOf: u))
    }

    public func readText(_ path: String) throws -> String {
        String(decoding: try readBytes(path), as: UTF8.self)
    }

    /// 會自動建立上層資料夾，並覆寫既有檔案
    public func writeBytes(_ path: String, _ data: [UInt8]) throws {
        let u = try url(path)
        try fm.createDirectory(at: u.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(data).write(to: u)
    }

    public func writeText(_ path: String, _ text: String) throws {
        try writeBytes(path, Array(text.utf8))
    }

    @discardableResult
    public func delete(_ path: String) -> Bool {
        guard let u = try? url(path) else { return false }
        return (try? fm.removeItem(at: u)) != nil
    }

    /// 同一資料夾內改名（目標存在時先刪除）
    @discardableResult
    public func renameInPlace(_ path: String, _ newName: String) -> Bool {
        precondition(!newName.contains("/"))
        guard let src = try? url(path) else { return false }
        let dst = src.deletingLastPathComponent().appendingPathComponent(newName)
        if fm.fileExists(atPath: dst.path) { try? fm.removeItem(at: dst) }
        return (try? fm.moveItem(at: src, to: dst)) != nil
    }

    public func mkdirs(_ path: String) {
        if let u = try? url(path) { try? fm.createDirectory(at: u, withIntermediateDirectories: true) }
    }

    /// 遞迴列出所有檔案的相對路徑
    public func walkFiles(_ path: String) -> [String] {
        guard exists(path) else { return [] }
        return list(path).flatMap { e -> [String] in
            let p = path.isEmpty ? e.name : "\(path)/\(e.name)"
            return e.isDirectory ? walkFiles(p) : [p]
        }
    }
}

/// 使用者資料夾的結構（與 Android 版相同，全部是一般檔案，方便手動備份或在兩邊複製）：
/// ```
/// <根目錄>/
/// ├── saves/<系統>/<遊戲鍵>.sav            遊戲內存檔（電池存檔）
/// ├── saves/<系統>/<遊戲鍵>.sav.bak1..3    自動輪替的舊版本
/// ├── states/<系統>/<遊戲鍵>/slot<N>.state  即時存檔（.png 截圖、.json 中繼資料）
/// ├── cheats/<系統>/<遊戲鍵>.cht            GB/GBC/GBA/NDS（libretro 格式）
/// ├── 3ds/cheats/<TitleID>.txt             3DS 金手指（Gateway 格式，Azahar 讀取）
/// └── backups/                             ZIP 備份
/// ```
public enum StorageLayout {
    public static let saves = "saves"
    public static let states = "states"
    public static let cheats = "cheats"
    public static let drivers = "drivers"
    public static let backups = "backups"
    public static let azaharUser = "3ds"
    public static let cheats3ds = "\(azaharUser)/cheats"
    public static let builtin3ds = "\(azaharUser)/builtin"
    public static let readme = "README.txt"

    public static let topLevel = [saves, states, cheats, backups, azaharUser]

    /// 自動快照槽：關閉遊戲時自動寫入，不覆寫手動槽
    public static let autoSlot = 0
    public static let maxSlot = 9

    public static func batterySave(_ id: GameIdentity) -> String { "\(saves)/\(id.system.folderName)/\(id.storageKey).sav" }
    public static func stateDir(_ id: GameIdentity) -> String { "\(states)/\(id.system.folderName)/\(id.storageKey)" }
    public static func stateFile(_ id: GameIdentity, _ slot: Int) -> String { "\(stateDir(id))/slot\(slot).state" }
    public static func stateThumb(_ id: GameIdentity, _ slot: Int) -> String { "\(stateDir(id))/slot\(slot).png" }
    public static func stateMeta(_ id: GameIdentity, _ slot: Int) -> String { "\(stateDir(id))/slot\(slot).json" }

    public static func cheatFile(_ id: GameIdentity) -> String {
        id.system == .n3ds
            ? "\(cheats3ds)/\(id.storageKey).txt"
            : "\(cheats)/\(id.system.folderName)/\(id.storageKey).cht"
    }

    public static func initialize(_ tree: StorageTree) {
        topLevel.forEach(tree.mkdirs)
        for s in GameSystem.allCases {
            tree.mkdirs("\(saves)/\(s.folderName)")
            tree.mkdirs("\(states)/\(s.folderName)")
            if s != .n3ds { tree.mkdirs("\(cheats)/\(s.folderName)") }
        }
        tree.mkdirs(cheats3ds)
        if !tree.exists(readme) {
            try? tree.writeText(readme, """
            PocketEmu 資料夾
            ================
            saves/   遊戲內存檔（.sav），可直接複製到其他模擬器使用。.bak1~3 是自動保留的舊版本。
            states/  即時存檔。換模擬器核心版本後可能無法讀取，重要進度請以遊戲內存檔為準。
            cheats/  金手指（libretro .cht 格式）。
            3ds/     3ds/cheats/ 是 3DS 金手指（Gateway 格式），開啟遊戲時會同步到 Azahar。
            backups/ App 產生的 ZIP 備份。
            這個資料夾的結構與 Android 版 PocketEmu 相同，可以用 iCloud、Syncthing 或直接複製在兩邊同步。

            """)
        }
    }
}
