import AppKit
import Combine
import CLibretro
import ImageIO
import os
import PocketEmuCore
import UniformTypeIdentifiers

private let log = Logger(subsystem: "app.pocketemu.mac", category: "session")

/// 最新一幀，由模擬執行緒寫入、主執行緒讀取
final class FrameStore: @unchecked Sendable {
    private var lock = os_unfair_lock()
    private var frame: VideoFrame?
    private var pending = false

    /// 回傳 true 表示需要排一次主執行緒更新（避免每幀都排）
    func put(_ f: VideoFrame) -> Bool {
        os_unfair_lock_lock(&lock); defer { os_unfair_lock_unlock(&lock) }
        frame = f
        if pending { return false }
        pending = true
        return true
    }

    func take() -> VideoFrame? {
        os_unfair_lock_lock(&lock); defer { os_unfair_lock_unlock(&lock) }
        pending = false
        return frame
    }

    var latest: VideoFrame? {
        os_unfair_lock_lock(&lock); defer { os_unfair_lock_unlock(&lock) }
        return frame
    }
}

/// 記憶體鎖定（每幀寫回）
struct MemoryLock: Identifiable, Hashable {
    let id = UUID()
    var offset: Int
    var address: Int64
    var width: ValueWidth
    var value: Int64
}

/// NDS 畫面版面（melonDS DS 的 melonds_screen_layout1）
enum NdsLayout: String, CaseIterable, Identifiable {
    case topBottom = "top-bottom"
    case leftRight = "left-right"
    case hybridTop = "hybrid-top"
    case hybridBottom = "hybrid-bottom"
    case top = "top"
    case bottom = "bottom"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .topBottom: "上下"
        case .leftRight: "左右"
        case .hybridTop: "混合（上螢幕放大）"
        case .hybridBottom: "混合（下螢幕放大）"
        case .top: "只顯示上螢幕"
        case .bottom: "只顯示下螢幕"
        }
    }
}

/// 3DS 畫面版面（Azahar 的 citra_layout_option）
enum N3dsLayout: String, CaseIterable, Identifiable {
    case standard = "default"
    case sideBySide = "side_by_side"
    case largeScreen = "large_screen"
    case singleScreen = "single_screen"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .standard: "上下"
        case .sideBySide: "左右"
        case .largeScreen: "大小畫面"
        case .singleScreen: "單一畫面"
        }
    }
}

/// 一次遊玩的所有狀態：ROM、核心、存檔同步、即時存檔、金手指（對應 Android 版 GameSession）
@MainActor
final class GameSession: ObservableObject, Identifiable {
    nonisolated let id = UUID()
    let romURL: URL
    let identity: GameIdentity
    let descriptor: CoreDescriptor
    let tree: StorageTree
    private let saves: SaveManager
    private let ioQueue = DispatchQueue(label: "PocketEmu.io")

    private var core: LibretroCore?
    private var thread: EmulationThread?
    private var audio: AudioOutput?
    private var syncTimer: Timer?
    let frames = FrameStore()
    /// 有新的一幀時由 GameView 設定的重繪函式
    var onFrame: (() -> Void)?

    @Published private(set) var running = false
    @Published private(set) var errorMessage: String?
    @Published var paused = false { didSet { thread?.paused = paused; if paused { core?.input.releaseAll() } } }
    @Published var speed = 1 { didSet { thread?.speed = speed; audio?.clear() } }
    @Published var toast: String?
    @Published private(set) var aspectRatio: CGFloat = 1
    @Published var ndsLayout: NdsLayout = .topBottom { didSet { applyNdsLayout() } }
    @Published var n3dsLayout: N3dsLayout = N3dsLayout(rawValue: UserDefaults.standard.string(forKey: "n3dsLayout") ?? "") ?? .standard {
        didSet {
            UserDefaults.standard.set(n3dsLayout.rawValue, forKey: "n3dsLayout")
            let v = n3dsLayout.rawValue
            if let core { thread?.async { core.setOption("citra_layout_option", v) } }
        }
    }
    @Published var volume: Float = 1 { didSet { audio?.volume = volume } }

    @Published var cheats: [Cheat] = []
    @Published var locks: [MemoryLock] = [] { didSet { pushLocks() } }
    @Published private(set) var statesVersion = 0

    /// NDS 這次是否因為金手指而關閉 JIT
    private(set) var ndsInterpreterForCheats = false
    private var toastTask: Task<Void, Never>?

    var input: InputState? { core?.input }
    var coreVersionTag: String { "\(descriptor.id)@\(core?.coreVersion ?? "?")" }
    var title: String { romURL.deletingPathExtension().lastPathComponent }

    init(romURL: URL, identity: GameIdentity, tree: StorageTree) {
        self.romURL = romURL
        self.identity = identity
        self.descriptor = CoreDescriptor.core(for: identity.system)
        self.tree = tree
        self.saves = SaveManager(tree: tree)
    }

    // MARK: 啟動與結束

    func start() {
        guard core == nil else { return }
        do {
            guard let libURL = descriptor.libraryURL else {
                throw LibretroError.dlopen("找不到 \(descriptor.libraryName ?? "?")，請先執行 scripts/fetch-cores.sh")
            }
            let support = AppPaths.coreData(identity.system)
            try saves.beginSession(identity)
            let sram = saves.readBatterySave(identity)
            cheats = loadCheats()
            // melonDS 在 JIT 模式下不會執行 Action Replay，有啟用金手指時改用直譯器（與 Android 版相同）
            ndsInterpreterForCheats = identity.system == .nds && cheats.contains { $0.enabled && $0.format != .memoryPatch }

            // 3DS 內建核心：存檔目錄指到使用者資料夾的 3ds/builtin/（Azahar 會在裡面建立 Azahar/ 使用者資料夾，
            // 3DS 存檔、金手指、sysdata 都在那裡），和 Android 版內建 3DS 的位置相同，可一起同步與備份
            var saveDir = support.appendingPathComponent("saves")
            if identity.system == .n3ds {
                saveDir = try tree.url(StorageLayout.builtin3ds)
                syncBuiltin3dsCheats(userDir: saveDir.appendingPathComponent("Azahar"))
            }
            let core = try LibretroCore(
                url: libURL,
                systemDirectory: support.appendingPathComponent("system"),
                saveDirectory: saveDir,
                options: coreOptions()
            )
            // 鍵盤沒有類比搖桿：3DS 的十字鍵同時推動 circle pad
            core.dpadDrivesAnalog = identity.system == .n3ds
            try core.loadGame(at: romURL)
            if let sram, !sram.isEmpty { core.writeSaveRam(sram) }
            applyCheatsOnCore(core)

            let g = core.avInfo.geometry
            aspectRatio = g.aspect_ratio > 0 ? CGFloat(g.aspect_ratio) : CGFloat(g.base_width) / CGFloat(max(1, g.base_height))
            let frames = self.frames
            core.onVideo = { [weak self] f in
                if frames.put(f) {
                    DispatchQueue.main.async { self?.onFrame?() }
                }
            }
            core.onGeometryChange = { [weak self] g in
                let ratio = g.aspect_ratio > 0 ? CGFloat(g.aspect_ratio) : CGFloat(g.base_width) / CGFloat(max(1, g.base_height))
                DispatchQueue.main.async { self?.aspectRatio = ratio }
            }
            core.onMessage = { [weak self] m in DispatchQueue.main.async { self?.show(m) } }

            let rate = core.avInfo.timing.sample_rate
            let audio = rate > 0 ? AudioOutput(sampleRate: rate) : nil
            audio?.start()
            audio?.volume = volume
            core.onAudio = { samples in audio?.push(samples) }

            let thread = EmulationThread(core: core, audio: audio)
            self.core = core
            self.audio = audio
            self.thread = thread
            pushLocks()
            thread.start()
            running = true

            // 每 30 秒同步一次遊戲內存檔（與 Android 版相同）
            syncTimer = Timer.scheduledTimer(withTimeInterval: 30, repeats: true) { [weak self] _ in
                Task { @MainActor in self?.syncSaves() }
            }
            log.info("開始遊戲 \(self.identity.storageKey, privacy: .public)，核心 \(core.coreName, privacy: .public)")
        } catch {
            core?.shutdown()
            core = nil
            errorMessage = error.localizedDescription
            log.error("無法開始遊戲：\(error.localizedDescription, privacy: .public)")
        }
    }

    /// 結束遊戲：寫入遊戲內存檔與自動快照（槽 0），然後卸載核心
    func close() {
        syncTimer?.invalidate()
        syncTimer = nil
        guard let thread, let core else { return }
        let id = identity, saves = self.saves, tag = coreVersionTag, coreId = descriptor.id
        let thumb = thumbnailPNG()
        let done = DispatchSemaphore(value: 0)
        thread.stop {
            if let sram = core.readSaveRam() { _ = try? saves.writeBatterySave(id, sram) }
            if let state = core.serialize() {
                _ = try? saves.writeState(id, slot: StorageLayout.autoSlot, state: state, thumbnailPng: thumb, coreId: coreId, coreVersion: tag)
            }
            core.shutdown()
            done.signal()
        }
        if thread.paused { thread.paused = false }
        // 最多等 5 秒，避免核心卡住時 App 也跟著卡住
        _ = done.wait(timeout: .now() + 5)
        audio?.stop()
        self.thread = nil
        self.core = nil
        self.audio = nil
        running = false
    }

    // MARK: 核心選項

    private func coreOptions() -> [String: String] {
        Self.coreOptions(for: identity.system, ndsLayout: ndsLayout, n3dsLayout: n3dsLayout, ndsInterpreter: ndsInterpreterForCheats)
    }

    /// 各主機的核心選項（遊戲與 --smoke 自我測試共用）
    nonisolated static func coreOptions(for system: GameSystem, ndsLayout: NdsLayout = .topBottom, n3dsLayout: N3dsLayout = .standard, ndsInterpreter: Bool = false) -> [String: String] {
        switch system {
        case .nds:
            return [
                "melonds_touch_mode": "touch",
                "melonds_jit_enable": ndsInterpreter ? "disabled" : "enabled",
                "melonds_threaded_renderer": "enabled",
                "melonds_render_mode": "software",
                "melonds_screen_layout1": ndsLayout.rawValue,
                "melonds_number_of_screen_layouts": "1",
                "melonds_show_current_layout": "disabled",
                "melonds_mic_input": "silence",
                "melonds_show_cursor": "timeout",
            ]
        case .gb, .gbc, .gba:
            return ["mgba_skip_bios": "ON", "mgba_sgb_borders": "OFF"]
        case .n3ds:
            return [
                "citra_graphics_api": "Software",
                "citra_use_cpu_jit": "enabled",
                "citra_is_new_3ds": "New 3DS",
                "citra_layout_option": n3dsLayout.rawValue,
                "citra_swap_screen": "Top",
                "citra_enable_mouse_touchscreen": "enabled",
                "citra_enable_touch_touchscreen": "enabled",
                "citra_enable_touch_pointer_timeout": "disabled",
                "citra_use_libretro_save_path": "LibRetro Default",
                "citra_use_virtual_sd": "enabled",
                "citra_analog_function": "c_stick",
                "citra_input_type": "none",
                "citra_render_3d": "off",
            ]
        }
    }

    /// PocketEmu 的 3ds/cheats/<TitleID>.txt → 內建 Azahar 的 cheats/（Gateway 格式，啟動時讀取）
    private func syncBuiltin3dsCheats(userDir: URL) {
        guard let titleId = identity.titleId, let data = try? tree.readBytes(StorageLayout.cheatFile(identity)) else { return }
        let dir = userDir.appendingPathComponent("cheats")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try? Data(data).write(to: dir.appendingPathComponent("\(titleId).txt"))
    }

    private func applyNdsLayout() {
        guard identity.system == .nds, let core, let thread else { return }
        let layout = ndsLayout.rawValue
        thread.async { core.setOption("melonds_screen_layout1", layout) }
    }

    // MARK: 遊戲內存檔

    func syncSaves() {
        guard let thread, let core else { return }
        let id = identity, saves = self.saves
        thread.async { [ioQueue] in
            guard let sram = core.readSaveRam() else { return }
            ioQueue.async { _ = try? saves.writeBatterySave(id, sram) }
        }
    }

    func reset() {
        guard let thread, let core else { return }
        thread.async { core.reset() }
        show("已重新開始")
    }

    // MARK: 即時存檔

    func listStates() -> [SaveStateMeta] { saves.listStates(identity) }

    func thumbnail(slot: Int) -> NSImage? {
        guard let bytes = try? tree.readBytes(StorageLayout.stateThumb(identity, slot)) else { return nil }
        return NSImage(data: Data(bytes))
    }

    func isStateCompatible(_ meta: SaveStateMeta) -> Bool {
        saves.isStateCompatible(meta, coreId: descriptor.id, coreVersion: coreVersionTag)
    }

    func saveState(slot: Int) {
        guard let thread, let core else { return }
        let id = identity, saves = self.saves, tag = coreVersionTag, coreId = descriptor.id
        let thumb = thumbnailPNG()
        thread.async { [ioQueue] in
            guard let state = core.serialize() else {
                DispatchQueue.main.async { self.show("這個核心不支援即時存檔") }
                return
            }
            ioQueue.async {
                let ok = (try? saves.writeState(id, slot: slot, state: state, thumbnailPng: thumb, coreId: coreId, coreVersion: tag)) != nil
                DispatchQueue.main.async {
                    self.statesVersion += 1
                    self.show(ok ? "已存到槽 \(slot)" : "即時存檔寫入失敗")
                }
            }
        }
    }

    func loadState(slot: Int) {
        guard let thread, let core else { return }
        guard let data = saves.readState(identity, slot: slot) else { show("槽 \(slot) 是空的"); return }
        thread.async {
            let ok = core.unserialize(data)
            DispatchQueue.main.async {
                self.audio?.clear()
                self.show(ok ? "已讀取槽 \(slot)" : "讀取失敗（可能是不同版本核心建立的即時存檔）")
            }
        }
    }

    // MARK: 金手指

    private var cheatPath: String { StorageLayout.cheatFile(identity) }

    func loadCheats() -> [Cheat] {
        guard tree.exists(cheatPath), let text = try? tree.readText(cheatPath) else { return [] }
        return identity.system == .n3ds ? GatewayFormat.parse(text) : ChtFormat.parse(text)
    }

    func saveCheats(_ list: [Cheat]) {
        cheats = list
        let text = identity.system == .n3ds ? GatewayFormat.write(list) : ChtFormat.write(list)
        try? tree.writeText(cheatPath, text)
        if let core { applyCheatsOnCore(core) }
        let needsInterpreter = identity.system == .nds && list.contains { $0.enabled && $0.format != .memoryPatch }
        if needsInterpreter && !ndsInterpreterForCheats {
            show("NDS 金手指需要重新開啟遊戲才會生效（會改用直譯器執行）")
        }
    }

    /// 透過 retro_cheat_set 交給核心（mGBA：GameShark/AR/CodeBreaker；melonDS DS：Action Replay）
    /// 記憶體直寫（memoryPatch）改由每幀的記憶體鎖定處理
    private func applyCheatsOnCore(_ core: LibretroCore) {
        let codes = cheats.filter { $0.enabled && $0.format != .memoryPatch }.map { $0.codeLines.joined(separator: "+") }
        if let thread {
            thread.async { core.setCheats(codes) }
            pushLocks()
        } else {
            core.setCheats(codes) // 開始遊戲時，模擬執行緒還沒啟動
        }
    }

    // MARK: 記憶體搜尋與鎖定

    var memoryRegion: MemoryRegion {
        let base = MemoryRegion.systemRam(for: identity.system)
        return MemoryRegion(name: base.name, consoleBase: base.consoleBase, size: 0)
    }

    /// 系統記憶體快照（在模擬執行緒上複製）
    func snapshotRam() -> [UInt8]? {
        guard let thread, let core else { return nil }
        return thread.sync { core.systemRam().map { [UInt8]($0) } }
    }

    func writeRam(offset: Int, width: ValueWidth, value: Int64) {
        guard let thread, let core else { return }
        thread.async { Self.poke(core, offset: offset, width: width, value: value) }
    }

    private nonisolated static func poke(_ core: LibretroCore, offset: Int, width: ValueWidth, value: Int64) {
        guard let ram = core.systemRam(), offset >= 0, offset + width.bytes <= ram.count else { return }
        for k in 0..<width.bytes { ram[offset + k] = UInt8(truncatingIfNeeded: value >> (8 * k)) }
    }

    /// 把鎖定與 memoryPatch 金手指交給模擬執行緒，每幀寫回
    private func pushLocks() {
        guard let thread, let core else { return }
        let base = MemoryRegion.systemRam(for: identity.system).consoleBase
        var writes = locks.map { (offset: $0.offset, width: $0.width, value: $0.value) }
        for c in cheats where c.enabled && c.format == .memoryPatch {
            for line in c.codeLines {
                if let p = CheatCodeEncoder.parseMemoryPatch(line) {
                    writes.append((offset: Int(p.address - base), width: p.width, value: p.value))
                }
            }
        }
        let list = writes
        thread.async {
            thread.afterFrame = list.isEmpty ? nil : {
                for w in list { Self.poke(core, offset: w.offset, width: w.width, value: w.value) }
            }
        }
    }

    // MARK: 截圖

    func currentImage() -> CGImage? {
        frames.latest.flatMap(Self.cgImage)
    }

    nonisolated static func cgImage(_ f: VideoFrame) -> CGImage? {
        let data = f.pixels.withUnsafeBufferPointer { Data(buffer: $0) }
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        return CGImage(
            width: f.width, height: f.height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: f.width * 4,
            space: CGColorSpace(name: CGColorSpace.sRGB)!,
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue),
            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent
        )
    }

    func thumbnailPNG() -> [UInt8]? {
        guard let img = currentImage() else { return nil }
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dest, img, nil)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return [UInt8](out as Data)
    }

    func saveScreenshot() {
        guard let png = thumbnailPNG() else { return }
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd_HHmmss"
        let path = "screenshots/\(identity.storageKey)_\(f.string(from: Date())).png"
        do {
            try tree.writeBytes(path, png)
            show("截圖已存到 \(path)")
        } catch {
            show("截圖失敗：\(error.localizedDescription)")
        }
    }

    // MARK: 提示訊息

    func show(_ message: String) {
        toast = message
        toastTask?.cancel()
        toastTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(2.5))
            if !Task.isCancelled { self?.toast = nil }
        }
    }
}
