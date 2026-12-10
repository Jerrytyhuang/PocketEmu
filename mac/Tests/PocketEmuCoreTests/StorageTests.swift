import Foundation
import Testing
@testable import PocketEmuCore

private func newTree() -> StorageTree {
    let dir = FileManager.default.temporaryDirectory.appendingPathComponent("pocketemu-test-\(UUID().uuidString)")
    try! FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    return StorageTree(root: dir)
}

private func tempZip() -> URL {
    FileManager.default.temporaryDirectory.appendingPathComponent("pocketemu-\(UUID().uuidString).zip")
}

private let game = GameIdentity(system: .gba, internalTitle: "POKEMON EMER", gameCode: "BPEE", titleId: nil, crc32: 0x1F1C08FB, headerValid: true)

@Suite struct StorageTests {
    @Test func layoutPaths() {
        #expect(StorageLayout.batterySave(game) == "saves/gba/BPEE_1F1C08FB.sav")
        #expect(StorageLayout.stateFile(game, 3) == "states/gba/BPEE_1F1C08FB/slot3.state")
        let ds3 = GameIdentity(system: .n3ds, internalTitle: "x", gameCode: nil, titleId: "000400000008FE00", crc32: nil, headerValid: true)
        #expect(StorageLayout.cheatFile(ds3) == "3ds/cheats/000400000008FE00.txt")
    }

    @Test func initializeCreatesFolders() {
        let t = newTree()
        StorageLayout.initialize(t)
        #expect(t.exists("saves/gba"))
        #expect(t.exists("states/n3ds"))
        #expect(t.exists("README.txt"))
    }

    @Test func rejectsPathsOutsideRoot() {
        let t = newTree()
        #expect(throws: StorageError.self) { try t.writeBytes("../evil.txt", [1]) }
        #expect(!t.exists("../"))
    }

    @Test func batterySaveSessionBackups() throws {
        let t = newTree()
        let sm = SaveManager(tree: t, keepBackups: 3)
        let p = StorageLayout.batterySave(game)
        #expect(sm.readBatterySave(game) == nil)
        try sm.beginSession(game) // 沒有存檔時不做事
        #expect(try !sm.writeBatterySave(game, []), "空的 SRAM 不寫")

        // 5 次遊玩，每次遊玩中自動存檔多次
        for session in 1...5 {
            try sm.beginSession(game)
            for tick in 1...4 { try sm.writeBatterySave(game, [UInt8(session), UInt8(tick)]) }
            #expect(try !sm.writeBatterySave(game, [UInt8(session), 4]), "內容相同不應重寫")
        }
        #expect(sm.readBatterySave(game) == [5, 4])
        // .bak1～3 = 第 5、4、3 次遊玩「開始前」的存檔，不會被遊玩中的自動存檔洗掉
        #expect(try t.readBytes("\(p).bak1") == [4, 4])
        #expect(try t.readBytes("\(p).bak2") == [3, 4])
        #expect(try t.readBytes("\(p).bak3") == [2, 4])
        #expect(!t.exists("\(p).bak4"))
        #expect(!t.exists("\(p).tmp"))

        // 再開一次 → 第 6 次遊玩前的 [5,4] 進 .bak1；沒玩就關掉、又開 → 不應重複輪替
        try sm.beginSession(game); try sm.beginSession(game); try sm.beginSession(game)
        #expect(try t.readBytes("\(p).bak1") == [5, 4])
        #expect(try t.readBytes("\(p).bak2") == [4, 4])
        #expect(try t.readBytes("\(p).bak3") == [3, 4])

        try sm.restoreBackup(game, index: 3)
        #expect(sm.readBatterySave(game) == [3, 4])
        #expect(try t.readBytes("\(p).bak1") == [5, 4], "還原前的版本應保留")
    }

    @Test func saveStatesWithMeta() throws {
        let t = newTree()
        let sm = SaveManager(tree: t, clock: { 1_000 })
        try sm.writeState(game, slot: 1, state: [1, 2, 3], thumbnailPng: [9], coreId: "mgba", coreVersion: "0.10.5")
        try sm.writeState(game, slot: 0, state: [7], thumbnailPng: nil, coreId: "mgba", coreVersion: "0.10.5")
        try sm.writeState(game, slot: 0, state: [8], thumbnailPng: nil, coreId: "mgba", coreVersion: "0.10.5")
        let states = sm.listStates(game)
        #expect(states.map(\.slot) == [0, 1])
        #expect(sm.readState(game, slot: 0) == [8])
        #expect(t.exists(StorageLayout.stateFile(game, 0) + ".bak1"), "自動槽保留上一份")
        #expect(sm.isStateCompatible(states[1], coreId: "mgba", coreVersion: "0.10.5"))
        #expect(!sm.isStateCompatible(states[1], coreId: "mgba", coreVersion: "0.11.0"))
    }

    @Test func stateMetaReadsAndroidJson() throws {
        // Android 版（kotlinx.serialization）寫出的 JSON
        let json = #"{"slot":2,"system":"GBA","storageKey":"BPEE_1F1C08FB","gameTitle":"POKEMON EMER","coreId":"mgba","coreVersion":"mgba@1.0","createdAtEpochMs":1764300000000,"sizeBytes":12}"#
        let meta = try JSONDecoder().decode(SaveStateMeta.self, from: Data(json.utf8))
        #expect(meta.slot == 2)
        #expect(meta.coreVersion == "mgba@1.0")
    }

    @Test func backupAndRestore() throws {
        let src = newTree()
        StorageLayout.initialize(src)
        let sm = SaveManager(tree: src)
        try sm.writeBatterySave(game, [1])
        try sm.beginSession(game) // 產生 .bak1，不應進備份
        try sm.writeBatterySave(game, [2])
        try sm.writeState(game, slot: 1, state: [5], thumbnailPng: nil, coreId: "mgba", coreVersion: "1")
        try src.writeText("cheats/gba/BPEE_1F1C08FB.cht", "cheats = 0\n")
        try src.writeText("3ds/cheats/000400000008FE00.txt", "[x]\n00000000 00000000\n")
        try src.writeText("3ds/builtin/sdmc/save.bin", "3ds")

        let bm = BackupManager(tree: src)
        let savesOnly = tempZip(), full = tempZip()
        try bm.createBackup(to: savesOnly, includeStates: false)
        let manifest = try bm.createBackup(to: full, includeStates: true)
        #expect(manifest.files == [
            "3ds/builtin/sdmc/save.bin", "3ds/cheats/000400000008FE00.txt",
            "cheats/gba/BPEE_1F1C08FB.cht", "saves/gba/BPEE_1F1C08FB.sav",
            "states/gba/BPEE_1F1C08FB/slot1.json", "states/gba/BPEE_1F1C08FB/slot1.state",
        ])

        let dst = newTree()
        try SaveManager(tree: dst).writeBatterySave(game, [42]) // 目的地已有不同存檔
        let report = try BackupManager(tree: dst).restore(from: full)
        #expect(report.restored.count == 6)
        #expect(SaveManager(tree: dst).readBatterySave(game) == [2])
        #expect(try dst.readBytes(StorageLayout.batterySave(game) + ".bak1") == [42], "被覆蓋的存檔要保留")

        let r2 = try BackupManager(tree: dst).restore(from: savesOnly)
        #expect(r2.restored.isEmpty, "內容相同不應重複還原")
    }

    @Test func restoreRejectsZipSlip() throws {
        let bad = tempZip()
        // 用 Python 的 zipfile 產生含惡意路徑的 ZIP（zip 指令會自動清理路徑，做不出來）
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        p.arguments = ["-I", "-c", """
        import sys, zipfile
        with zipfile.ZipFile(sys.argv[1], 'w') as z:
            for n in ['saves/../../evil.txt', '/etc/passwd', 'other/x.txt']:
                z.writestr(n, b'1')
        """, bad.path]
        try p.run()
        p.waitUntilExit()
        try #require(p.terminationStatus == 0)

        let t = newTree()
        let r = try BackupManager(tree: t).restore(from: bad)
        #expect(r.restored.isEmpty)
        #expect(r.skipped.count == 3)
        #expect(!FileManager.default.fileExists(atPath: t.root.deletingLastPathComponent().appendingPathComponent("evil.txt").path))
        #expect(t.walkFiles("").isEmpty)
    }
}
