import CLibretro
import Foundation
import os

private let log = Logger(subsystem: "app.pocketemu.mac", category: "libretro")

/// libretro 的 C 回呼沒有 context 參數，所以同一時間只能有一個核心（與 RetroArch 相同）。
/// 所有對核心的呼叫都必須在 `EmulationThread` 上進行。
nonisolated(unsafe) private var activeCore: LibretroCore?

enum LibretroError: LocalizedError {
    case dlopen(String)
    case missingSymbol(String)
    case loadGameFailed
    case hardwareRenderUnsupported

    var errorDescription: String? {
        switch self {
        case .dlopen(let m): "無法載入核心：\(m)"
        case .missingSymbol(let s): "核心缺少函式 \(s)"
        case .loadGameFailed: "核心無法載入這個遊戲（ROM 可能損壞或不支援）"
        case .hardwareRenderUnsupported: "這個核心需要 OpenGL 硬體渲染，目前 Mac 版尚未支援"
        }
    }
}

/// 核心輸出的一幀（已轉成 32-bit BGRA，little-endian XRGB8888）
struct VideoFrame {
    var width: Int
    var height: Int
    var pixels: [UInt32]
}

/// 核心要求的輸入狀態，由 UI 執行緒寫入、模擬執行緒讀取
final class InputState: @unchecked Sendable {
    private var lock = os_unfair_lock()
    private var _buttons: UInt32 = 0
    private var _pointer: (x: Int16, y: Int16, pressed: Bool) = (0, 0, false)
    private var _analog: (x: Int16, y: Int16) = (0, 0)

    var buttons: UInt32 { os_unfair_lock_lock(&lock); defer { os_unfair_lock_unlock(&lock) }; return _buttons }
    var pointer: (x: Int16, y: Int16, pressed: Bool) { os_unfair_lock_lock(&lock); defer { os_unfair_lock_unlock(&lock) }; return _pointer }
    var analog: (x: Int16, y: Int16) { os_unfair_lock_lock(&lock); defer { os_unfair_lock_unlock(&lock) }; return _analog }

    func set(_ button: RetroButton, _ pressed: Bool) {
        os_unfair_lock_lock(&lock)
        if pressed { _buttons |= 1 << button.rawValue } else { _buttons &= ~(1 << button.rawValue) }
        os_unfair_lock_unlock(&lock)
    }

    func setPointer(x: Int16, y: Int16, pressed: Bool) {
        os_unfair_lock_lock(&lock); _pointer = (x, y, pressed); os_unfair_lock_unlock(&lock)
    }

    func setAnalog(x: Int16, y: Int16) {
        os_unfair_lock_lock(&lock); _analog = (x, y); os_unfair_lock_unlock(&lock)
    }

    func releaseAll() {
        os_unfair_lock_lock(&lock); _buttons = 0; _pointer.pressed = false; _analog = (0, 0); os_unfair_lock_unlock(&lock)
    }
}

/// RETRO_DEVICE_ID_JOYPAD_*
enum RetroButton: UInt32, CaseIterable {
    case b = 0, y, select, start, up, down, left, right, a, x, l, r, l2, r2, l3, r3
}

/// 一個以 dlopen 載入的 libretro 核心
final class LibretroCore {
    // MARK: 核心函式
    private typealias VoidFn = @convention(c) () -> Void
    private typealias UIntFn = @convention(c) () -> UInt32
    private typealias SetEnvFn = @convention(c) (retro_environment_t?) -> Void
    private typealias SetVideoFn = @convention(c) (retro_video_refresh_t?) -> Void
    private typealias SetSampleFn = @convention(c) (retro_audio_sample_t?) -> Void
    private typealias SetBatchFn = @convention(c) (retro_audio_sample_batch_t?) -> Void
    private typealias SetPollFn = @convention(c) (retro_input_poll_t?) -> Void
    private typealias SetStateFn = @convention(c) (retro_input_state_t?) -> Void
    private typealias SysInfoFn = @convention(c) (UnsafeMutablePointer<retro_system_info>?) -> Void
    private typealias AvInfoFn = @convention(c) (UnsafeMutablePointer<retro_system_av_info>?) -> Void
    private typealias SetPortFn = @convention(c) (UInt32, UInt32) -> Void
    private typealias LoadGameFn = @convention(c) (UnsafePointer<retro_game_info>?) -> Bool
    private typealias SizeFn = @convention(c) () -> Int
    private typealias SerializeFn = @convention(c) (UnsafeMutableRawPointer?, Int) -> Bool
    private typealias UnserializeFn = @convention(c) (UnsafeRawPointer?, Int) -> Bool
    private typealias CheatSetFn = @convention(c) (UInt32, Bool, UnsafePointer<CChar>?) -> Void
    private typealias MemDataFn = @convention(c) (UInt32) -> UnsafeMutableRawPointer?
    private typealias MemSizeFn = @convention(c) (UInt32) -> Int

    private let handle: UnsafeMutableRawPointer
    private let fnInit: VoidFn
    private let fnDeinit: VoidFn
    private let fnApiVersion: UIntFn
    private let fnSetEnvironment: SetEnvFn
    private let fnSetVideo: SetVideoFn
    private let fnSetSample: SetSampleFn
    private let fnSetBatch: SetBatchFn
    private let fnSetPoll: SetPollFn
    private let fnSetState: SetStateFn
    private let fnSystemInfo: SysInfoFn
    private let fnAvInfo: AvInfoFn
    private let fnSetPort: SetPortFn
    private let fnReset: VoidFn
    private let fnRun: VoidFn
    private let fnSerializeSize: SizeFn
    private let fnSerialize: SerializeFn
    private let fnUnserialize: UnserializeFn
    private let fnCheatReset: VoidFn
    private let fnCheatSet: CheatSetFn
    private let fnLoadGame: LoadGameFn
    private let fnUnloadGame: VoidFn
    private let fnMemData: MemDataFn
    private let fnMemSize: MemSizeFn

    // MARK: 狀態
    let libraryName: String
    private(set) var coreName = ""
    private(set) var coreVersion = ""
    private(set) var needFullPath = false
    private(set) var avInfo = retro_system_av_info()
    private var pixelFormat = RETRO_PIXEL_FORMAT_0RGB1555
    private var gameLoaded = false
    private var initialized = false

    /// 核心選項：預設值（核心宣告）與覆寫值（前端指定）
    private var optionDefaults: [String: String] = [:]
    private var optionValues: [String: String]
    private var optionCStrings: [String: UnsafeMutablePointer<CChar>] = [:]
    private var optionsDirty = false

    private let systemDir: UnsafeMutablePointer<CChar>
    private let saveDir: UnsafeMutablePointer<CChar>
    private var gamePath: UnsafeMutablePointer<CChar>?
    private var gameData: Data?

    let input = InputState()
    /// 沒有類比輸入時由十字鍵產生左類比（3DS 的 circle pad，鍵盤玩家用）
    var dpadDrivesAnalog = false
    /// 每幀的影像（在模擬執行緒上呼叫）
    var onVideo: ((VideoFrame) -> Void)?
    /// 交錯的 16-bit 立體聲樣本（在模擬執行緒上呼叫）
    var onAudio: ((UnsafeBufferPointer<Int16>) -> Void)?
    /// 幾何變化（例如 NDS 切換版面）
    var onGeometryChange: ((retro_game_geometry) -> Void)?
    /// 核心顯示的訊息
    var onMessage: ((String) -> Void)?

    private var lastFrame: VideoFrame?

    init(url: URL, systemDirectory: URL, saveDirectory: URL, options: [String: String]) throws {
        guard let h = dlopen(url.path, RTLD_LAZY | RTLD_LOCAL) else {
            throw LibretroError.dlopen(String(cString: dlerror()))
        }
        handle = h
        libraryName = url.lastPathComponent

        func sym<T>(_ name: String, _: T.Type = T.self) throws -> T {
            guard let p = dlsym(h, name) else { throw LibretroError.missingSymbol(name) }
            return unsafeBitCast(p, to: T.self)
        }
        do {
            fnInit = try sym("retro_init")
            fnDeinit = try sym("retro_deinit")
            fnApiVersion = try sym("retro_api_version")
            fnSetEnvironment = try sym("retro_set_environment")
            fnSetVideo = try sym("retro_set_video_refresh")
            fnSetSample = try sym("retro_set_audio_sample")
            fnSetBatch = try sym("retro_set_audio_sample_batch")
            fnSetPoll = try sym("retro_set_input_poll")
            fnSetState = try sym("retro_set_input_state")
            fnSystemInfo = try sym("retro_get_system_info")
            fnAvInfo = try sym("retro_get_system_av_info")
            fnSetPort = try sym("retro_set_controller_port_device")
            fnReset = try sym("retro_reset")
            fnRun = try sym("retro_run")
            fnSerializeSize = try sym("retro_serialize_size")
            fnSerialize = try sym("retro_serialize")
            fnUnserialize = try sym("retro_unserialize")
            fnCheatReset = try sym("retro_cheat_reset")
            fnCheatSet = try sym("retro_cheat_set")
            fnLoadGame = try sym("retro_load_game")
            fnUnloadGame = try sym("retro_unload_game")
            fnMemData = try sym("retro_get_memory_data")
            fnMemSize = try sym("retro_get_memory_size")
        } catch {
            dlclose(h)
            throw error
        }

        optionValues = options
        try? FileManager.default.createDirectory(at: systemDirectory, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: saveDirectory, withIntermediateDirectories: true)
        systemDir = strdup(systemDirectory.path)
        saveDir = strdup(saveDirectory.path)

        var info = retro_system_info()
        fnSystemInfo(&info)
        coreName = info.library_name.map { String(cString: $0) } ?? libraryName
        coreVersion = info.library_version.map { String(cString: $0) } ?? "?"
        needFullPath = info.need_fullpath
    }

    deinit {
        if activeCore === self { shutdown() }
        dlclose(handle)
        free(systemDir)
        free(saveDir)
        free(gamePath)
        optionCStrings.values.forEach { free($0) }
    }

    // MARK: 生命週期（全部在模擬執行緒上呼叫）

    func loadGame(at url: URL) throws {
        precondition(activeCore == nil || activeCore === self, "同一時間只能載入一個核心")
        activeCore = self
        pocketemu_set_log_sink { level, msg in
            guard let msg else { return }
            let s = String(cString: msg).trimmingCharacters(in: .newlines)
            if level >= 2 { log.warning("\(s, privacy: .public)") } else { log.debug("\(s, privacy: .public)") }
        }

        fnSetEnvironment(environmentCallback)
        fnInit()
        initialized = true
        fnSetVideo(videoCallback)
        fnSetSample(audioSampleCallback)
        fnSetBatch(audioBatchCallback)
        fnSetPoll(inputPollCallback)
        fnSetState(inputStateCallback)

        gamePath = strdup(url.path)
        var game = retro_game_info()
        game.path = UnsafePointer(gamePath)
        if !needFullPath {
            gameData = try Data(contentsOf: url, options: .mappedIfSafe)
        }
        let ok: Bool = gameData.map { data in
            data.withUnsafeBytes { buf in
                game.data = buf.baseAddress
                game.size = buf.count
                return fnLoadGame(&game)
            }
        } ?? fnLoadGame(&game)
        guard ok else { throw LibretroError.loadGameFailed }
        gameLoaded = true

        fnAvInfo(&avInfo)
        fnSetPort(0, UInt32(RETRO_DEVICE_JOYPAD))
        log.info("核心 \(self.coreName, privacy: .public) \(self.coreVersion, privacy: .public) 已載入，\(self.avInfo.geometry.base_width)x\(self.avInfo.geometry.base_height) @ \(self.avInfo.timing.fps) fps，音訊 \(self.avInfo.timing.sample_rate) Hz")
    }

    func shutdown() {
        if gameLoaded { fnUnloadGame(); gameLoaded = false }
        if initialized { fnDeinit(); initialized = false }
        gameData = nil
        if activeCore === self { activeCore = nil }
    }

    func runFrame() { fnRun() }
    func reset() { fnReset() }

    // MARK: 存檔與即時存檔

    /// 電池存檔（RETRO_MEMORY_SAVE_RAM）
    func readSaveRam() -> [UInt8]? { readMemory(UInt32(RETRO_MEMORY_SAVE_RAM)) }

    func writeSaveRam(_ data: [UInt8]) {
        guard let p = fnMemData(UInt32(RETRO_MEMORY_SAVE_RAM)) else { return }
        let n = min(data.count, fnMemSize(UInt32(RETRO_MEMORY_SAVE_RAM)))
        data.withUnsafeBytes { p.copyMemory(from: $0.baseAddress!, byteCount: n) }
    }

    func readMemory(_ id: UInt32) -> [UInt8]? {
        let size = fnMemSize(id)
        guard size > 0, let p = fnMemData(id) else { return nil }
        return [UInt8](UnsafeRawBufferPointer(start: p, count: size))
    }

    /// 系統記憶體（記憶體搜尋與鎖定用）
    func systemRam() -> UnsafeMutableRawBufferPointer? {
        let id = UInt32(RETRO_MEMORY_SYSTEM_RAM)
        let size = fnMemSize(id)
        guard size > 0, let p = fnMemData(id) else { return nil }
        return UnsafeMutableRawBufferPointer(start: p, count: size)
    }

    func serialize() -> [UInt8]? {
        let size = fnSerializeSize()
        guard size > 0 else { return nil }
        var buf = [UInt8](repeating: 0, count: size)
        let ok = buf.withUnsafeMutableBytes { fnSerialize($0.baseAddress, size) }
        return ok ? buf : nil
    }

    func unserialize(_ data: [UInt8]) -> Bool {
        data.withUnsafeBytes { fnUnserialize($0.baseAddress, data.count) }
    }

    // MARK: 金手指

    func setCheats(_ codes: [String]) {
        fnCheatReset()
        for (i, code) in codes.enumerated() {
            code.withCString { fnCheatSet(UInt32(i), true, $0) }
        }
    }

    // MARK: 核心選項

    func setOption(_ key: String, _ value: String) {
        optionValues[key] = value
        optionsDirty = true
    }

    var declaredOptions: [String: String] { optionDefaults }

    fileprivate func optionValue(_ key: String) -> UnsafeMutablePointer<CChar>? {
        guard let v = optionValues[key] ?? optionDefaults[key] else { return nil }
        if let existing = optionCStrings[key], String(cString: existing) == v { return existing }
        optionCStrings[key].map { free($0) }
        let c = strdup(v)!
        optionCStrings[key] = c
        return c
    }

    // MARK: 環境回呼

    fileprivate func environment(_ cmd: UInt32, _ data: UnsafeMutableRawPointer?) -> Bool {
        let command = cmd & ~UInt32(0x10000) // 去掉 RETRO_ENVIRONMENT_EXPERIMENTAL
        switch command {
        case 1: // SET_ROTATION
            return false
        case 2: // GET_OVERSCAN
            data?.assumingMemoryBound(to: Bool.self).pointee = false
            return true
        case 3: // GET_CAN_DUPE
            data?.assumingMemoryBound(to: Bool.self).pointee = true
            return true
        case 6, 60: // SET_MESSAGE / SET_MESSAGE_EXT
            if command == 6, let m = data?.assumingMemoryBound(to: retro_message.self).pointee, let msg = m.msg {
                onMessage?(String(cString: msg))
            } else if command == 60, let m = data?.assumingMemoryBound(to: retro_message_ext.self).pointee, let msg = m.msg {
                onMessage?(String(cString: msg))
            }
            return true
        case 8: // SET_PERFORMANCE_LEVEL
            return true
        case 9: // GET_SYSTEM_DIRECTORY
            data?.assumingMemoryBound(to: UnsafePointer<CChar>?.self).pointee = UnsafePointer(systemDir)
            return true
        case 10: // SET_PIXEL_FORMAT
            guard let raw = data?.assumingMemoryBound(to: retro_pixel_format.self).pointee else { return false }
            guard raw == RETRO_PIXEL_FORMAT_XRGB8888 || raw == RETRO_PIXEL_FORMAT_RGB565 || raw == RETRO_PIXEL_FORMAT_0RGB1555 else { return false }
            pixelFormat = raw
            return true
        case 11, 35, 44, 66: // SET_INPUT_DESCRIPTORS / SET_CONTROLLER_INFO / SET_SUPPORT_ACHIEVEMENTS / SET_CONTENT_INFO_OVERRIDE
            return true
        case 13: // SET_HW_RENDER：尚未支援 OpenGL，回傳 false 讓核心改用軟體渲染
            log.warning("核心要求硬體渲染，已拒絕（改用軟體渲染）")
            return false
        case 15: // GET_VARIABLE
            guard let v = data?.assumingMemoryBound(to: retro_variable.self), let key = v.pointee.key else { return false }
            guard let value = optionValue(String(cString: key)) else { v.pointee.value = nil; return false }
            v.pointee.value = UnsafePointer(value)
            return true
        case 16: // SET_VARIABLES："描述; 預設|其他"
            var p = data?.assumingMemoryBound(to: retro_variable.self)
            while let cur = p, let key = cur.pointee.key {
                if let value = cur.pointee.value {
                    let s = String(cString: value)
                    if let semi = s.firstIndex(of: ";") {
                        let choices = s[s.index(after: semi)...].trimmingCharacters(in: .whitespaces)
                        optionDefaults[String(cString: key)] = String(choices.split(separator: "|").first ?? "")
                    }
                }
                p = cur + 1
            }
            return true
        case 17: // GET_VARIABLE_UPDATE
            data?.assumingMemoryBound(to: Bool.self).pointee = optionsDirty
            optionsDirty = false
            return true
        case 27: // GET_LOG_INTERFACE
            data?.assumingMemoryBound(to: retro_log_callback.self).pointee.log = pocketemu_log_printf()
            return true
        case 31: // GET_SAVE_DIRECTORY
            data?.assumingMemoryBound(to: UnsafePointer<CChar>?.self).pointee = UnsafePointer(saveDir)
            return true
        case 32: // SET_SYSTEM_AV_INFO
            if let av = data?.assumingMemoryBound(to: retro_system_av_info.self).pointee {
                avInfo = av
                onGeometryChange?(av.geometry)
            }
            return true
        case 36: // SET_MEMORY_MAPS
            return true
        case 37: // SET_GEOMETRY
            if let g = data?.assumingMemoryBound(to: retro_game_geometry.self).pointee {
                avInfo.geometry = g
                onGeometryChange?(g)
            }
            return true
        case 39: // GET_LANGUAGE
            data?.assumingMemoryBound(to: UInt32.self).pointee = UInt32(RETRO_LANGUAGE_ENGLISH.rawValue)
            return true
        case 47: // GET_AUDIO_VIDEO_ENABLE：bit0 影像、bit1 音訊
            data?.assumingMemoryBound(to: Int32.self).pointee = 3
            return true
        case 51: // GET_INPUT_BITMASKS
            return true
        case 52: // GET_CORE_OPTIONS_VERSION
            data?.assumingMemoryBound(to: UInt32.self).pointee = 2
            return true
        case 53: // SET_CORE_OPTIONS（v1 陣列）
            if let defs = data?.assumingMemoryBound(to: retro_core_option_definition.self) { registerV1(defs) }
            return true
        case 54: // SET_CORE_OPTIONS_INTL
            if let intl = data?.assumingMemoryBound(to: retro_core_options_intl.self).pointee, let us = intl.us {
                registerV1(UnsafeMutablePointer(mutating: us))
            }
            return true
        case 55, 69: // SET_CORE_OPTIONS_DISPLAY / UPDATE_DISPLAY_CALLBACK
            return true
        case 57: // GET_MESSAGE_INTERFACE_VERSION
            data?.assumingMemoryBound(to: UInt32.self).pointee = 1
            return true
        case 59: // GET_INPUT_MAX_USERS
            data?.assumingMemoryBound(to: UInt32.self).pointee = 1
            return true
        case 67: // SET_CORE_OPTIONS_V2
            if let opts = data?.assumingMemoryBound(to: retro_core_options_v2.self).pointee, let defs = opts.definitions {
                registerV2(defs)
            }
            return true
        case 68: // SET_CORE_OPTIONS_V2_INTL
            if let intl = data?.assumingMemoryBound(to: retro_core_options_v2_intl.self).pointee,
               let us = intl.us?.pointee, let defs = us.definitions {
                registerV2(defs)
            }
            return true
        case 70: // SET_VARIABLE（核心主動改選項）
            if let v = data?.assumingMemoryBound(to: retro_variable.self).pointee, let k = v.key, let val = v.value {
                optionValues[String(cString: k)] = String(cString: val)
            }
            return true
        default:
            return false
        }
    }

    private func registerV1(_ defs: UnsafeMutablePointer<retro_core_option_definition>) {
        var p = defs
        while let key = p.pointee.key {
            let def = p.pointee.default_value.map { String(cString: $0) }
                ?? withUnsafeBytes(of: p.pointee.values) { firstValue($0) }
            if let def { optionDefaults[String(cString: key)] = def }
            p += 1
        }
    }

    private func registerV2(_ defs: UnsafeMutablePointer<retro_core_option_v2_definition>) {
        var p = defs
        while let key = p.pointee.key {
            let def = p.pointee.default_value.map { String(cString: $0) }
                ?? withUnsafeBytes(of: p.pointee.values) { firstValue($0) }
            if let def { optionDefaults[String(cString: key)] = def }
            p += 1
        }
    }

    /// values 是固定長度的 C 陣列（Swift 匯入成 tuple），第一個 value 是預設值
    private func firstValue(_ raw: UnsafeRawBufferPointer) -> String? {
        raw.bindMemory(to: retro_core_option_value.self).first?.value.map { String(cString: $0) }
    }

    // MARK: 影像 / 音訊 / 輸入回呼

    fileprivate func video(_ data: UnsafeRawPointer?, _ width: UInt32, _ height: UInt32, _ pitch: Int) {
        guard let data, Int(bitPattern: data) != -1 else {
            // NULL = 重複上一幀（GET_CAN_DUPE）
            if let f = lastFrame { onVideo?(f) }
            return
        }
        let w = Int(width), h = Int(height)
        var pixels = [UInt32](repeating: 0, count: w * h)
        pixels.withUnsafeMutableBufferPointer { out in
            switch pixelFormat {
            case RETRO_PIXEL_FORMAT_XRGB8888:
                for y in 0..<h {
                    let row = data.advanced(by: y * pitch).assumingMemoryBound(to: UInt32.self)
                    (out.baseAddress! + y * w).update(from: row, count: w)
                }
            case RETRO_PIXEL_FORMAT_RGB565:
                for y in 0..<h {
                    let row = data.advanced(by: y * pitch).assumingMemoryBound(to: UInt16.self)
                    for x in 0..<w {
                        let p = UInt32(row[x])
                        let r = (p >> 11) & 0x1F, g = (p >> 5) & 0x3F, b = p & 0x1F
                        out[y * w + x] = ((r << 3 | r >> 2) << 16) | ((g << 2 | g >> 4) << 8) | (b << 3 | b >> 2)
                    }
                }
            default: // 0RGB1555
                for y in 0..<h {
                    let row = data.advanced(by: y * pitch).assumingMemoryBound(to: UInt16.self)
                    for x in 0..<w {
                        let p = UInt32(row[x])
                        let r = (p >> 10) & 0x1F, g = (p >> 5) & 0x1F, b = p & 0x1F
                        out[y * w + x] = ((r << 3 | r >> 2) << 16) | ((g << 3 | g >> 2) << 8) | (b << 3 | b >> 2)
                    }
                }
            }
        }
        let frame = VideoFrame(width: w, height: h, pixels: pixels)
        lastFrame = frame
        onVideo?(frame)
    }

    fileprivate func audio(_ data: UnsafePointer<Int16>?, _ frames: Int) -> Int {
        if let data { onAudio?(UnsafeBufferPointer(start: data, count: frames * 2)) }
        return frames
    }

    fileprivate func inputState(_ port: UInt32, _ device: UInt32, _ index: UInt32, _ id: UInt32) -> Int16 {
        guard port == 0 else { return 0 }
        switch Int32(device) {
        case RETRO_DEVICE_JOYPAD:
            let b = input.buttons
            if id == UInt32(RETRO_DEVICE_ID_JOYPAD_MASK) { return Int16(truncatingIfNeeded: b) }
            return (b >> id) & 1 != 0 ? 1 : 0
        case RETRO_DEVICE_ANALOG:
            guard index == UInt32(RETRO_DEVICE_INDEX_ANALOG_LEFT) else { return 0 }
            var a = input.analog
            if dpadDrivesAnalog && a.x == 0 && a.y == 0 {
                let b = input.buttons
                func on(_ btn: RetroButton) -> Bool { b & (1 << btn.rawValue) != 0 }
                a.x = on(.left) ? -32767 : on(.right) ? 32767 : 0
                a.y = on(.up) ? -32767 : on(.down) ? 32767 : 0
            }
            return id == UInt32(RETRO_DEVICE_ID_ANALOG_X) ? a.x : a.y
        case RETRO_DEVICE_POINTER:
            let p = input.pointer
            switch Int32(id) {
            case RETRO_DEVICE_ID_POINTER_X: return p.x
            case RETRO_DEVICE_ID_POINTER_Y: return p.y
            case RETRO_DEVICE_ID_POINTER_PRESSED: return p.pressed ? 1 : 0
            case RETRO_DEVICE_ID_POINTER_COUNT: return p.pressed ? 1 : 0
            default: return 0
            }
        default:
            return 0
        }
    }
}

// MARK: C 回呼（轉交給目前的核心）

private let environmentCallback: retro_environment_t = { cmd, data in
    activeCore?.environment(cmd, data) ?? false
}

private let videoCallback: retro_video_refresh_t = { data, w, h, pitch in
    activeCore?.video(data, w, h, pitch)
}

private let audioSampleCallback: retro_audio_sample_t = { l, r in
    var s = [l, r]
    _ = s.withUnsafeMutableBufferPointer { activeCore?.audio(UnsafePointer($0.baseAddress), 1) }
}

private let audioBatchCallback: retro_audio_sample_batch_t = { data, frames in
    activeCore?.audio(data, frames) ?? frames
}

private let inputPollCallback: retro_input_poll_t = {}

private let inputStateCallback: retro_input_state_t = { port, device, index, id in
    activeCore?.inputState(port, device, index, id) ?? 0
}
