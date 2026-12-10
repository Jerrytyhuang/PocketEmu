import Foundation

/// 辨識結果。金手指搜尋與存檔命名都依賴它：
///  - GB/GBC/GBA/NDS：以 `crc32` 對 No-Intro DAT 找出標準名稱，或以 `gameCode` 對序號
///  - 3DS：以 `titleId` 直接對 CTRPF / Azahar 的金手指檔
public struct GameIdentity: Codable, Hashable, Sendable {
    public var system: GameSystem
    public var internalTitle: String
    /// GBA/NDS 的 4 碼遊戲代碼（例如 "BPEE"）；3DS 為產品代碼（例如 "CTR-P-ECDA"）
    public var gameCode: String?
    public var titleId: String?
    public var crc32: UInt32?
    public var headerValid: Bool

    public init(system: GameSystem, internalTitle: String, gameCode: String?, titleId: String?, crc32: UInt32?, headerValid: Bool) {
        self.system = system
        self.internalTitle = internalTitle
        self.gameCode = gameCode
        self.titleId = titleId
        self.crc32 = crc32
        self.headerValid = headerValid
    }

    public var crc32Hex: String? { crc32.map { String(format: "%08X", $0) } }

    /// 穩定的檔名鍵：存檔、即時存檔、金手指都用它當檔名（與 Android 版相同，存檔可互通）
    public var storageKey: String {
        if let titleId { return titleId }
        if let gameCode, let crc = crc32Hex { return "\(gameCode)_\(crc)" }
        if let crc = crc32Hex { return "\(Self.sanitize(internalTitle))_\(crc)" }
        return Self.sanitize(internalTitle)
    }

    public static func sanitize(_ s: String) -> String {
        let bad = CharacterSet(charactersIn: "\\/:*?\"<>|").union(CharacterSet(charactersIn: UnicodeScalar(0)...UnicodeScalar(0x1F)))
        let out = String(String.UnicodeScalarView(s.unicodeScalars.map { bad.contains($0) ? "_" : $0 }))
            .trimmingCharacters(in: .whitespaces)
        return out.isEmpty ? "unknown" : out
    }
}

public enum GameIdentifier {
    private static let gbLogo: [UInt8] = [
        0xCE, 0xED, 0x66, 0x66, 0xCC, 0x0D, 0x00, 0x0B, 0x03, 0x73, 0x00, 0x83, 0x00, 0x0C, 0x00, 0x0D,
        0x00, 0x08, 0x11, 0x1F, 0x88, 0x89, 0x00, 0x0E, 0xDC, 0xCC, 0x6E, 0xE6, 0xDD, 0xDD, 0xD9, 0x99,
        0xBB, 0xBB, 0x67, 0x63, 0x6E, 0x0E, 0xEC, 0xCC, 0xDD, 0xDC, 0x99, 0x9F, 0xBB, 0xB9, 0x33, 0x3E,
    ]

    /// - Parameter computeCrc: 3DS 檔案常有數 GB，不算 CRC（3DS 用 Title ID 就夠了）
    public static func identify(_ rom: RomSource, computeCrc: Bool = true) -> GameIdentity? {
        let head = rom.read(offset: 0, length: 0x400)
        let byExt = GameSystem.fromFileName(rom.fileName)

        // 依副檔名優先，再以 magic 判斷，讓改錯副檔名的檔案也能辨識
        let candidates = [byExt].compactMap { $0 } + GameSystem.allCases.filter { $0 != byExt }
        for sys in candidates {
            let found: GameIdentity?
            switch sys {
            case .gb, .gbc: found = identifyGb(head)
            case .gba: found = identifyGba(head)
            case .nds: found = identifyNds(head)
            case .n3ds: found = identify3ds(rom, head)
            }
            guard var id = found else { continue }
            // 副檔名不符但 header 也無效時，不要冒然認定
            if !id.headerValid && sys != byExt { continue }
            if id.crc32 == nil && computeCrc && id.system != .n3ds { id.crc32 = rom.crc32() }
            return id
        }
        return nil
    }

    static func identifyGb(_ h: [UInt8]) -> GameIdentity? {
        guard h.count >= 0x150 else { return nil }
        let logoOk = gbLogo.indices.allSatisfy { h[0x104 + $0] == gbLogo[$0] }
        var x = 0
        for i in 0x134...0x14C { x = (x - h.u8(i) - 1) & 0xFF }
        let checksumOk = x == h.u8(0x14D)
        let cgbFlag = h.u8(0x143)
        let isCgb = cgbFlag == 0x80 || cgbFlag == 0xC0
        // CGB 卡帶的標題只有 15 bytes（最後一 byte 是 CGB flag）
        return GameIdentity(
            system: isCgb ? .gbc : .gb,
            internalTitle: h.ascii(0x134, isCgb ? 15 : 16),
            gameCode: nil, titleId: nil, crc32: nil,
            headerValid: logoOk && checksumOk
        )
    }

    static func identifyGba(_ h: [UInt8]) -> GameIdentity? {
        guard h.count >= 0xC0 else { return nil }
        var chk = 0
        for i in 0xA0...0xBC { chk -= h.u8(i) }
        chk = (chk - 0x19) & 0xFF
        let code = h.ascii(0xAC, 4)
        return GameIdentity(
            system: .gba,
            internalTitle: h.ascii(0xA0, 12),
            gameCode: code.count == 4 ? code : nil,
            titleId: nil, crc32: nil,
            headerValid: h.u8(0xB2) == 0x96 && chk == h.u8(0xBD)
        )
    }

    static func identifyNds(_ h: [UInt8]) -> GameIdentity? {
        guard h.count >= 0x160 else { return nil }
        let code = h.ascii(0x0C, 4)
        return GameIdentity(
            system: .nds,
            internalTitle: h.ascii(0x00, 12),
            gameCode: code.count == 4 ? code : nil,
            titleId: nil, crc32: nil,
            headerValid: Checksums.crc16Modbus(h, from: 0, to: 0x15E) == h.u16le(0x15E)
        )
    }

    /// 支援 NCSD（.3ds/.cci 卡帶映像）、NCCH（.cxi/.app）與 3DSX 自製軟體。CIA 目前回傳 nil。
    static func identify3ds(_ rom: RomSource, _ h: [UInt8]) -> GameIdentity? {
        // 3DSX 自製軟體：沒有 Title ID，以檔名 + CRC 當存檔鍵
        if h.count >= 4 && h.ascii(0, 4) == "3DSX" {
            let name = (rom.fileName as NSString).deletingPathExtension
            return GameIdentity(system: .n3ds, internalTitle: name, gameCode: nil, titleId: nil, crc32: rom.crc32(), headerValid: true)
        }
        guard h.count >= 0x200 else { return nil }
        switch h.ascii(0x100, 4) {
        case "NCSD":
            let titleId = String(format: "%016llX", h.u64le(0x108))
            // 第一個分區（主程式 NCCH）的位移，單位為 media unit（0x200）
            let ncch = rom.read(offset: h.u32le(0x120) * 0x200, length: 0x200)
            let product = (ncch.count >= 0x160 && ncch.ascii(0x100, 4) == "NCCH") ? ncch.ascii(0x150, 16) : nil
            return GameIdentity(system: .n3ds, internalTitle: product ?? titleId, gameCode: product, titleId: titleId, crc32: nil, headerValid: true)
        case "NCCH":
            let titleId = String(format: "%016llX", h.u64le(0x118))
            let product = h.ascii(0x150, 16)
            return GameIdentity(
                system: .n3ds, internalTitle: product.isEmpty ? titleId : product,
                gameCode: product.isEmpty ? nil : product, titleId: titleId, crc32: nil, headerValid: true
            )
        default:
            return nil
        }
    }
}
