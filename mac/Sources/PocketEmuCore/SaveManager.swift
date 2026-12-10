import Foundation

public struct SaveStateMeta: Codable, Sendable, Equatable {
    public var slot: Int
    public var system: String
    public var storageKey: String
    public var gameTitle: String
    public var coreId: String
    public var coreVersion: String
    public var createdAtEpochMs: Int64
    public var sizeBytes: Int64

    public var createdAt: Date { Date(timeIntervalSince1970: Double(createdAtEpochMs) / 1000) }
}

public final class SaveManager: @unchecked Sendable {
    private let tree: StorageTree
    private let keepBackups: Int
    private let clock: () -> Int64

    public init(tree: StorageTree, keepBackups: Int = 3, clock: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }) {
        self.tree = tree
        self.keepBackups = keepBackups
        self.clock = clock
    }

    // MARK: 遊戲內存檔

    public func readBatterySave(_ id: GameIdentity) -> [UInt8]? {
        let p = StorageLayout.batterySave(id)
        return tree.exists(p) ? try? tree.readBytes(p) : nil
    }

    /// 開始遊戲時呼叫一次：把「這次遊玩前」的存檔輪替成 .bak1（.bak1→.bak2…）。
    /// 遊玩中的定期寫入不會輪替，所以 .bak1～.bak3 永遠是最近 3 次開始遊玩前的版本。
    public func beginSession(_ id: GameIdentity) throws {
        let p = StorageLayout.batterySave(id)
        guard tree.exists(p) else { return }
        let current = try tree.readBytes(p)
        let bak1 = "\(p).bak1"
        if tree.exists(bak1), (try? tree.readBytes(bak1)) == current { return }
        try writeWithRotation(p, current)
    }

    /// 遊玩中寫入：內容沒變就不寫；有變則安全寫入（.tmp → 改名），不輪替備份
    @discardableResult
    public func writeBatterySave(_ id: GameIdentity, _ data: [UInt8]) throws -> Bool {
        guard !data.isEmpty else { return false }
        let p = StorageLayout.batterySave(id)
        if tree.exists(p), (try? tree.readBytes(p)) == data { return false }
        try SaveManager(tree: tree, keepBackups: 0, clock: clock).writeWithRotation(p, data)
        return true
    }

    /// 安全寫入：先寫 .tmp，成功後才輪替，中途閃退也不會毀掉原本的存檔。
    /// name.sav.bak2 → .bak3，.bak1 → .bak2，name.sav → .bak1，.tmp → name.sav
    public func writeWithRotation(_ path: String, _ data: [UInt8]) throws {
        let name = (path as NSString).lastPathComponent
        let dir = path.contains("/") ? String(path[..<path.lastIndex(of: "/")!]) : ""
        func sib(_ n: String) -> String { dir.isEmpty ? n : "\(dir)/\(n)" }

        let tmp = sib("\(name).tmp")
        try tree.writeBytes(tmp, data)

        if tree.exists(path) && keepBackups > 0 {
            if tree.exists(sib("\(name).bak\(keepBackups)")) { tree.delete(sib("\(name).bak\(keepBackups)")) }
            var i = keepBackups - 1
            while i >= 1 {
                let from = sib("\(name).bak\(i)")
                if tree.exists(from) { tree.renameInPlace(from, "\(name).bak\(i + 1)") }
                i -= 1
            }
            tree.renameInPlace(path, "\(name).bak1")
        } else if tree.exists(path) {
            tree.delete(path)
        }
        tree.renameInPlace(tmp, name)
    }

    public func listBackups(_ id: GameIdentity) -> [String] {
        let p = StorageLayout.batterySave(id)
        return (0..<keepBackups).map { "\(p).bak\($0 + 1)" }.filter(tree.exists)
    }

    public func restoreBackup(_ id: GameIdentity, index: Int) throws {
        let p = StorageLayout.batterySave(id)
        try writeWithRotation(p, try tree.readBytes("\(p).bak\(index)")) // 還原本身也會保留目前的版本
    }

    // MARK: 即時存檔

    @discardableResult
    public func writeState(_ id: GameIdentity, slot: Int, state: [UInt8], thumbnailPng: [UInt8]?, coreId: String, coreVersion: String) throws -> SaveStateMeta {
        precondition((0...StorageLayout.maxSlot).contains(slot), "slot 需介於 0..\(StorageLayout.maxSlot)")
        let p = StorageLayout.stateFile(id, slot)
        // 手動槽直接覆寫（使用者自己選的），自動槽保留 1 份上一次的結果以防誤存
        if slot == StorageLayout.autoSlot {
            try SaveManager(tree: tree, keepBackups: 1, clock: clock).writeWithRotation(p, state)
        } else {
            try tree.writeBytes(p, state)
        }
        if let png = thumbnailPng { try tree.writeBytes(StorageLayout.stateThumb(id, slot), png) }
        let meta = SaveStateMeta(
            slot: slot, system: id.system.rawValue, storageKey: id.storageKey, gameTitle: id.internalTitle,
            coreId: coreId, coreVersion: coreVersion, createdAtEpochMs: clock(), sizeBytes: Int64(state.count)
        )
        let enc = JSONEncoder()
        enc.outputFormatting = [.prettyPrinted, .sortedKeys]
        try tree.writeBytes(StorageLayout.stateMeta(id, slot), [UInt8](try enc.encode(meta)))
        return meta
    }

    public func readState(_ id: GameIdentity, slot: Int) -> [UInt8]? {
        let p = StorageLayout.stateFile(id, slot)
        return tree.exists(p) ? try? tree.readBytes(p) : nil
    }

    public func listStates(_ id: GameIdentity) -> [SaveStateMeta] {
        (0...StorageLayout.maxSlot).compactMap { slot in
            let m = StorageLayout.stateMeta(id, slot)
            guard tree.exists(m), tree.exists(StorageLayout.stateFile(id, slot)),
                  let bytes = try? tree.readBytes(m) else { return nil }
            return try? JSONDecoder().decode(SaveStateMeta.self, from: Data(bytes))
        }
    }

    /// 讀取前檢查：核心版本不同時提醒使用者（即時存檔通常不跨版本相容）
    public func isStateCompatible(_ meta: SaveStateMeta, coreId: String, coreVersion: String) -> Bool {
        meta.coreId == coreId && meta.coreVersion == coreVersion
    }
}
