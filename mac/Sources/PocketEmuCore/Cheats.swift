import Foundation

public enum CheatFormat: String, Codable, Sendable {
    /// libretro .cht（GB/GBC/GBA/NDS），code 以 '+' 分隔多行
    case libretroCht
    /// 3DS Gateway / Action Replay（Azahar 讀取 cheats/<TitleID>.txt）
    case gatewayAr
    /// 記憶體搜尋產生的直接寫入，由前端每幀套用
    case memoryPatch
}

public struct Cheat: Codable, Hashable, Sendable, Identifiable {
    public var id = UUID()
    public var description: String
    /// 多行代碼以 '\n' 分隔（統一格式，輸出時再轉換）
    public var code: String
    public var enabled: Bool
    public var format: CheatFormat

    public init(description: String, code: String, enabled: Bool = false, format: CheatFormat) {
        self.description = description
        self.code = code
        self.enabled = enabled
        self.format = format
    }

    /// 代碼行（去掉空白行）
    public var codeLines: [String] {
        code.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    public static func == (a: Cheat, b: Cheat) -> Bool {
        a.description == b.description && a.code == b.code && a.enabled == b.enabled && a.format == b.format
    }

    public func hash(into h: inout Hasher) {
        h.combine(description); h.combine(code); h.combine(enabled); h.combine(format)
    }
}

/// libretro .cht 格式：
/// ```
/// cheats = 2
/// cheat0_desc = "Infinite Health"
/// cheat0_code = "3200074A+0008"
/// cheat0_enable = false
/// ```
public enum ChtFormat {
    private static let line = try! NSRegularExpression(pattern: #"^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$"#)

    public static func parse(_ text: String) -> [Cheat] {
        var kv: [String: String] = [:]
        for raw in text.components(separatedBy: .newlines) {
            let ns = raw as NSString
            guard let m = line.firstMatch(in: raw, range: NSRange(location: 0, length: ns.length)) else { continue }
            var v = ns.substring(with: m.range(at: 2))
            if v.count >= 2, v.hasPrefix("\""), v.hasSuffix("\"") { v = String(v.dropFirst().dropLast()) }
            kv[ns.substring(with: m.range(at: 1))] = v
        }
        guard let count = kv["cheats"].flatMap({ Int($0) }) else { return [] }
        return (0..<count).compactMap { i in
            guard let code = kv["cheat\(i)_code"] else { return nil }
            return Cheat(
                description: kv["cheat\(i)_desc"] ?? "Cheat \(i)",
                code: code.split(separator: "+").map(String.init).filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.joined(separator: "\n"),
                enabled: kv["cheat\(i)_enable"]?.lowercased() == "true",
                format: .libretroCht
            )
        }
    }

    public static func write(_ cheats: [Cheat]) -> String {
        var s = "cheats = \(cheats.count)\n\n"
        for (i, c) in cheats.enumerated() {
            s += "cheat\(i)_desc = \"\(c.description.replacingOccurrences(of: "\"", with: "'"))\"\n"
            s += "cheat\(i)_code = \"\(c.codeLines.joined(separator: "+"))\"\n"
            s += "cheat\(i)_enable = \(c.enabled)\n\n"
        }
        return s
    }
}

/// 3DS Gateway 格式（CTRPF 資料庫與 Azahar 共用）：
/// ```
/// [Infinite Lives]
/// *citra_enabled
/// 102085B8 000003E9
/// ```
public enum GatewayFormat {
    private static let enabledTag = "*citra_enabled"
    private static let codeLine = try! NSRegularExpression(pattern: #"^[0-9A-Fa-f]{8}\s+[0-9A-Fa-f]{8}$"#)

    public static func parse(_ text: String) -> [Cheat] {
        var out: [Cheat] = []
        var name: String?
        var enabled = false
        var lines: [String] = []

        func flush() {
            guard let n = name else { return }
            if !lines.isEmpty { out.append(Cheat(description: n, code: lines.joined(separator: "\n"), enabled: enabled, format: .gatewayAr)) }
            name = nil; enabled = false; lines = []
        }

        for raw in text.components(separatedBy: .newlines) {
            let l = raw.trimmingCharacters(in: .whitespaces)
            if l.hasPrefix("[") && l.hasSuffix("]") && l.count >= 2 {
                flush()
                name = String(l.dropFirst().dropLast()).trimmingCharacters(in: .whitespaces)
            } else if l.lowercased() == enabledTag {
                enabled = true
            } else if codeLine.firstMatch(in: l, range: NSRange(location: 0, length: (l as NSString).length)) != nil {
                lines.append(l.uppercased().split(whereSeparator: \.isWhitespace).joined(separator: " "))
            }
        }
        flush()
        return out
    }

    public static func write(_ cheats: [Cheat]) -> String {
        var s = ""
        for c in cheats {
            s += "[\(c.description.replacingOccurrences(of: "]", with: ")"))]\n"
            if c.enabled { s += "\(enabledTag)\n" }
            for l in c.codeLines { s += l + "\n" }
            s += "\n"
        }
        return s
    }
}

/// 解析 libretro-database 的 No-Intro clrmamepro DAT，建立 CRC32 / 序號 → 標準遊戲名稱的對照。
public struct DatIndex: Sendable {
    private let byCrc: [String: String]
    private let bySerial: [String: [String]]

    public var count: Int { byCrc.count }

    public func name(forCrc crc32Hex: String) -> String? { byCrc[crc32Hex.uppercased()] }

    /// 同一序號可能有多個版本（Rev 1、不同語言），回傳全部
    public func names(forSerial serial: String) -> [String] { bySerial[serial.uppercased()] ?? [] }

    private static func firstGroup(_ re: NSRegularExpression, _ s: String) -> String? {
        let ns = s as NSString
        guard let m = re.firstMatch(in: s, range: NSRange(location: 0, length: ns.length)) else { return nil }
        return ns.substring(with: m.range(at: 1))
    }

    public static func parse(_ text: String) -> DatIndex {
        let gameName = try! NSRegularExpression(pattern: #"^\s*name\s+"(.*)"\s*$"#)
        let romCrc = try! NSRegularExpression(pattern: #"\bcrc\s+([0-9A-Fa-f]{8})\b"#)
        let romSerial = try! NSRegularExpression(pattern: #"\bserial\s+"([^"]+)""#)
        let gameSerial = try! NSRegularExpression(pattern: #"^\s*serial\s+"([^"]+)"\s*$"#)

        var byCrc: [String: String] = [:]
        var bySerial: [String: [String]] = [:]
        var inGame = false
        var current: String?

        func addSerial(_ serial: String, _ name: String) {
            // DAT 中多序號以逗號分隔，例如 "AXVE, AXVP"
            for s in serial.split(separator: ",").map({ $0.trimmingCharacters(in: .whitespaces).uppercased() }) where !s.isEmpty {
                if !(bySerial[s]?.contains(name) ?? false) { bySerial[s, default: []].append(name) }
            }
        }

        text.enumerateLines { line, _ in
            let t = line.trimmingCharacters(in: .whitespaces)
            if t.hasPrefix("game (") || t == "game(" { inGame = true; current = nil; return }
            guard inGame else { return }
            if t == ")" { inGame = false; current = nil; return }
            if current == nil, let n = firstGroup(gameName, t) { current = n; return }
            if t.hasPrefix("rom (") || t.hasPrefix("rom(") {
                guard let name = current else { return }
                if let crc = firstGroup(romCrc, t) { byCrc[crc.uppercased()] = name }
                if let serial = firstGroup(romSerial, t) { addSerial(serial, name) }
                return
            }
            if let serial = firstGroup(gameSerial, t), let name = current { addSerial(serial, name) }
        }
        return DatIndex(byCrc: byCrc, bySerial: bySerial)
    }
}
