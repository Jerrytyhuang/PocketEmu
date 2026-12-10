import Foundation
import PocketEmuCore

/// 無畫面的自我測試：`PocketEmu --smoke <ROM> [幀數]`
/// 辨識 ROM → 載入對應核心 → 跑 N 幀 → 檢查影像、音訊、即時存檔來回。用來驗證核心與主機端整合。
enum SmokeTest {
    static func run(_ args: [String]) -> Int32 {
        guard let path = args.first else {
            print("用法：PocketEmu --smoke <ROM> [幀數]")
            return 2
        }
        let frames = args.count > 1 ? Int(args[1]) ?? 300 : 300
        let url = URL(fileURLWithPath: path)
        do {
            let rom = try FileRomSource(url: url)
            guard let id = GameIdentifier.identify(rom) else { print("✘ 無法辨識 ROM"); return 1 }
            print("遊戲：\(id.system.displayName)「\(id.internalTitle)」key=\(id.storageKey) header=\(id.headerValid)")
            let desc = id.system == .n3ds ? CoreDescriptor.azaharBuiltin : CoreDescriptor.core(for: id.system)
            guard let lib = desc.libraryURL else { print("✘ 找不到核心 \(desc.libraryName ?? desc.displayName)"); return 1 }

            let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("pocketemu-smoke-\(UUID().uuidString)")
            defer { try? FileManager.default.removeItem(at: tmp) }
            let core = try LibretroCore(url: lib, systemDirectory: tmp.appendingPathComponent("system"), saveDirectory: tmp.appendingPathComponent("saves"), options: GameSession.coreOptions(for: id.system))
            var videoFrames = 0, samples = 0, size = (0, 0), nonBlack = 0
            core.onVideo = { f in
                videoFrames += 1
                size = (f.width, f.height)
                nonBlack = f.pixels.reduce(0) { $0 + ($1 & 0xFFFFFF != 0 ? 1 : 0) }
            }
            core.onAudio = { samples += $0.count / 2 }
            try core.loadGame(at: url)
            let start = Date()
            for _ in 0..<frames { core.runFrame() }
            let elapsed = Date().timeIntervalSince(start)
            let speed = Double(frames) / core.avInfo.timing.fps / elapsed

            print("核心：\(core.coreName) \(core.coreVersion)")
            print("影像：\(videoFrames) 幀，\(size.0)×\(size.1)，非黑像素 \(nonBlack)")
            print("音訊：\(samples) frames @ \(Int(core.avInfo.timing.sample_rate)) Hz")
            print(String(format: "速度：%.1f× 實機（%.2f 秒）", speed, elapsed))

            // 3DS 自製軟體不一定有聲音
            var ok = videoFrames == frames && (samples > 0 || id.system == .n3ds)
            if let state = core.serialize() {
                core.runFrame()
                let restored = core.unserialize(state)
                print("即時存檔：\(state.count) bytes，讀回\(restored ? "成功" : "失敗")")
                ok = ok && restored
            } else {
                print("即時存檔：不支援")
            }
            print("SRAM：\(core.readSaveRam()?.count ?? 0) bytes，系統記憶體：\(core.systemRam()?.count ?? 0) bytes")
            core.shutdown()
            print(ok ? "✔ 通過" : "✘ 失敗")
            return ok ? 0 : 1
        } catch {
            print("✘ \(error.localizedDescription)")
            return 1
        }
    }
}
