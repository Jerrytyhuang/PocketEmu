import Foundation

public enum ValueWidth: Int, CaseIterable, Codable, Sendable {
    case u8 = 1, u16 = 2, u32 = 4
    public var bytes: Int { rawValue }
    public var name: String {
        switch self { case .u8: "U8"; case .u16: "U16"; case .u32: "U32" }
    }
}

/// 模擬器公開的一段記憶體，以及它在主機上的實際位址（用來產生金手指碼）
public struct MemoryRegion: Hashable, Sendable {
    public let name: String
    public let consoleBase: Int64
    public let size: Int

    public init(name: String, consoleBase: Int64, size: Int) {
        self.name = name; self.consoleBase = consoleBase; self.size = size
    }

    /// libretro 的 RETRO_MEMORY_SYSTEM_RAM 對應到的主機位址
    public static func systemRam(for system: GameSystem) -> MemoryRegion {
        switch system {
        case .gb, .gbc: MemoryRegion(name: "WRAM", consoleBase: 0xC000, size: 0x2000)
        case .gba: MemoryRegion(name: "EWRAM", consoleBase: 0x0200_0000, size: 0x40000)
        case .nds: MemoryRegion(name: "Main RAM", consoleBase: 0x0200_0000, size: 0x40_0000)
        case .n3ds: MemoryRegion(name: "FCRAM (App)", consoleBase: 0x0800_0000, size: 0x0800_0000)
        }
    }
}

public enum SearchFilter: Sendable, Equatable {
    case equalTo(Int64), notEqualTo(Int64)
    case increased, decreased, unchanged, changed
    case increasedBy(Int64), decreasedBy(Int64)
}

public struct SearchHit: Hashable, Sendable, Identifiable {
    public var id: Int { offset }
    public let offset: Int
    public let consoleAddress: Int64
    public let value: Int64
}

/// 記憶體搜尋（找出「生命值、金錢」的位址）。
/// 先 `start(快照)`，之後每次 `filter(新快照, 條件)` 縮小候選，最後 `results()` 轉成金手指。
public final class MemorySearch {
    public let region: MemoryRegion
    public let width: ValueWidth
    private let littleEndian: Bool
    /// 只搜尋對齊的位址（大多遊戲的變數都對齊），可大幅減少候選數
    private let aligned: Bool
    private var candidates: [Int] = []
    private var previous: [UInt8]?

    public init(region: MemoryRegion, width: ValueWidth, littleEndian: Bool = true, aligned: Bool = true) {
        self.region = region; self.width = width; self.littleEndian = littleEndian; self.aligned = aligned
    }

    public var candidateCount: Int { candidates.count }
    public var started: Bool { previous != nil }

    public func start(_ snapshot: [UInt8]) {
        let step = aligned ? width.bytes : 1
        candidates = Array(stride(from: 0, through: snapshot.count - width.bytes, by: step))
        previous = snapshot
    }

    public func filter(_ snapshot: [UInt8], _ f: SearchFilter) {
        guard let prev = previous else { preconditionFailure("請先呼叫 start()") }
        let mask: Int64 = width == .u32 ? 0xFFFF_FFFF : (Int64(1) << (width.bytes * 8)) - 1
        candidates = candidates.filter { i in
            guard i + width.bytes <= snapshot.count, i + width.bytes <= prev.count else { return false }
            let now = read(snapshot, i), old = read(prev, i)
            switch f {
            case .equalTo(let v): return now == v & mask
            case .notEqualTo(let v): return now != v & mask
            case .increased: return now > old
            case .decreased: return now < old
            case .unchanged: return now == old
            case .changed: return now != old
            case .increasedBy(let d): return now - old == d
            case .decreasedBy(let d): return old - now == d
            }
        }
        previous = snapshot
    }

    public func results(limit: Int = 200) -> [SearchHit] {
        guard let snap = previous else { return [] }
        return candidates.prefix(limit).map { SearchHit(offset: $0, consoleAddress: region.consoleBase + Int64($0), value: read(snap, $0)) }
    }

    private func read(_ b: [UInt8], _ off: Int) -> Int64 {
        var v: Int64 = 0
        for k in 0..<width.bytes {
            let byte = Int64(b[off + k])
            v = littleEndian ? v | (byte << (8 * k)) : (v << 8) | byte
        }
        return v
    }
}

/// 由搜尋結果產生「持續寫入」金手指碼
public enum CheatCodeEncoder {
    /// 前端通用的直接寫入格式，由前端每幀寫回記憶體（所有主機都可用）
    public static func memoryPatch(_ desc: String, hit: SearchHit, width: ValueWidth, value: Int64) -> Cheat {
        Cheat(description: desc, code: String(format: "%@:%08llX:%llX", width.name, hit.consoleAddress, value), enabled: true, format: .memoryPatch)
    }

    /// 原生格式（可分享給其他模擬器）：
    ///  - GB/GBC：GameShark `01VVLLHH`（位址小端）
    ///  - GBA：Code Breaker `3AAAAAAA 00VV`(8) / `8AAAAAAA VVVV`(16)
    ///  - NDS：Action Replay DS `0XXXXXXX`(32) / `1XXXXXXX`(16) / `2XXXXXXX`(8)
    ///  - 3DS：Gateway，代碼類型與 ARDS 相同；位址為 28 bits
    public static func native(_ system: GameSystem, _ desc: String, address: Int64, width: ValueWidth, value: Int64) -> Cheat? {
        switch system {
        case .gb, .gbc:
            guard width == .u8 else { return nil }
            return Cheat(description: desc, code: String(format: "01%02llX%02llX%02llX", value & 0xFF, address & 0xFF, (address >> 8) & 0xFF), enabled: true, format: .libretroCht)
        case .gba:
            let a = address & 0x0FFF_FFFF
            let code: String
            switch width {
            case .u8: code = String(format: "3%07llX %04llX", a, value & 0xFF)
            case .u16: code = String(format: "8%07llX %04llX", a, value & 0xFFFF)
            case .u32: code = String(format: "8%07llX %04llX\n8%07llX %04llX", a, value & 0xFFFF, a + 2, (value >> 16) & 0xFFFF)
            }
            return Cheat(description: desc, code: code, enabled: true, format: .libretroCht)
        case .nds, .n3ds:
            let type: Int64 = switch width { case .u32: 0; case .u16: 1; case .u8: 2 }
            let line = String(format: "%llX%07llX %08llX", type, address & 0x0FFF_FFFF, value & 0xFFFF_FFFF)
            return Cheat(description: desc, code: line, enabled: true, format: system == .n3ds ? .gatewayAr : .libretroCht)
        }
    }

    /// 解析 memoryPatch 代碼 "U16:02001234:3E7"
    public static func parseMemoryPatch(_ code: String) -> (width: ValueWidth, address: Int64, value: Int64)? {
        let parts = code.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ":")
        guard parts.count == 3,
              let w = ValueWidth.allCases.first(where: { $0.name == parts[0] }),
              let a = Int64(parts[1], radix: 16), let v = Int64(parts[2], radix: 16) else { return nil }
        return (w, a, v)
    }
}
