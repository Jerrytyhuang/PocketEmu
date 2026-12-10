import Testing
@testable import PocketEmuCore

private let gbLogo: [UInt8] = [
    0xCE, 0xED, 0x66, 0x66, 0xCC, 0x0D, 0x00, 0x0B, 0x03, 0x73, 0x00, 0x83, 0x00, 0x0C, 0x00, 0x0D,
    0x00, 0x08, 0x11, 0x1F, 0x88, 0x89, 0x00, 0x0E, 0xDC, 0xCC, 0x6E, 0xE6, 0xDD, 0xDD, 0xD9, 0x99,
    0xBB, 0xBB, 0x67, 0x63, 0x6E, 0x0E, 0xEC, 0xCC, 0xDD, 0xDC, 0x99, 0x9F, 0xBB, 0xB9, 0x33, 0x3E,
]

private func put(_ r: inout [UInt8], _ off: Int, _ s: String) {
    for (i, c) in s.utf8.enumerated() { r[off + i] = c }
}

func makeGb(_ title: String, cgb: Bool) -> [UInt8] {
    var r = [UInt8](repeating: 0, count: 0x8000)
    for (i, b) in gbLogo.enumerated() { r[0x104 + i] = b }
    put(&r, 0x134, title)
    if cgb { r[0x143] = 0x80 }
    var x = 0
    for i in 0x134...0x14C { x = (x - Int(r[i]) - 1) & 0xFF }
    r[0x14D] = UInt8(x)
    return r
}

func makeGba(_ title: String, _ code: String) -> [UInt8] {
    var r = [UInt8](repeating: 0, count: 0x1000)
    put(&r, 0xA0, title); put(&r, 0xAC, code); put(&r, 0xB0, "01")
    r[0xB2] = 0x96
    var chk = 0
    for i in 0xA0...0xBC { chk -= Int(r[i]) }
    r[0xBD] = UInt8((chk - 0x19) & 0xFF)
    return r
}

func makeNds(_ title: String, _ code: String) -> [UInt8] {
    var r = [UInt8](repeating: 0, count: 0x1000)
    put(&r, 0, title); put(&r, 0x0C, code)
    let crc = Checksums.crc16Modbus(r, from: 0, to: 0x15E)
    r[0x15E] = UInt8(crc & 0xFF); r[0x15F] = UInt8(crc >> 8)
    return r
}

func makeNcsd(_ titleId: UInt64, _ product: String) -> [UInt8] {
    var r = [UInt8](repeating: 0, count: 0x8000)
    put(&r, 0x100, "NCSD")
    for i in 0..<8 { r[0x108 + i] = UInt8(truncatingIfNeeded: titleId >> (8 * UInt64(i))) }
    r[0x120] = 0x20 // 分區 0 位於 0x20 * 0x200 = 0x4000
    put(&r, 0x4000 + 0x100, "NCCH")
    put(&r, 0x4000 + 0x150, product)
    return r
}

@Suite struct RomIdentifyTests {
    @Test func crc16MatchesKnownVector() {
        // CRC-16/MODBUS("123456789") = 0x4B37
        #expect(Checksums.crc16Modbus(Array("123456789".utf8)) == 0x4B37)
    }

    @Test func crc32MatchesKnownVector() {
        #expect(Checksums.crc32(Array("123456789".utf8)) == 0xCBF4_3926)
    }

    @Test func identifiesGbAndGbc() throws {
        let gb = try #require(GameIdentifier.identify(ByteArrayRomSource(fileName: "a.gb", data: makeGb("TETRIS", cgb: false))))
        #expect(gb.system == .gb)
        #expect(gb.internalTitle == "TETRIS")
        #expect(gb.headerValid)
        // 副檔名寫 .gb 但 header 標示 CGB → 應判為 GBC
        let gbc = try #require(GameIdentifier.identify(ByteArrayRomSource(fileName: "b.gb", data: makeGb("POKEMON", cgb: true))))
        #expect(gbc.system == .gbc)
        #expect(gbc.crc32 != nil)
    }

    @Test func identifiesGbaEvenWithWrongExtension() throws {
        let id = try #require(GameIdentifier.identify(ByteArrayRomSource(fileName: "game.bin", data: makeGba("POKEMON EMER", "BPEE"))))
        #expect(id.system == .gba)
        #expect(id.gameCode == "BPEE")
        #expect(id.headerValid)
        #expect(id.storageKey.hasPrefix("BPEE_"))
    }

    @Test func identifiesNds() throws {
        let id = try #require(GameIdentifier.identify(ByteArrayRomSource(fileName: "x.nds", data: makeNds("POKEMON D", "ADAE"))))
        #expect(id.system == .nds)
        #expect(id.gameCode == "ADAE")
        #expect(id.headerValid)
    }

    @Test func identifies3dsTitleId() throws {
        let id = try #require(GameIdentifier.identify(ByteArrayRomSource(fileName: "x.3ds", data: makeNcsd(0x0004_0000_0008_FE00, "CTR-P-ASPE"))))
        #expect(id.system == .n3ds)
        #expect(id.titleId == "000400000008FE00")
        #expect(id.gameCode == "CTR-P-ASPE")
        #expect(id.crc32 == nil) // 3DS 不計算 CRC
        #expect(id.storageKey == "000400000008FE00")
    }

    @Test func identifies3dsxHomebrew() throws {
        var data = [UInt8](repeating: 0, count: 0x400)
        put(&data, 0, "3DSX")
        let id = try #require(GameIdentifier.identify(ByteArrayRomSource(fileName: "ftpd.3dsx", data: data)))
        #expect(id.system == .n3ds)
        #expect(id.internalTitle == "ftpd")
        #expect(id.titleId == nil)
        #expect(id.crc32 != nil)
        #expect(id.storageKey.hasPrefix("ftpd_"))
    }

    @Test func unknownDataReturnsNil() {
        #expect(GameIdentifier.identify(ByteArrayRomSource(fileName: "x.bin", data: [UInt8](repeating: 0, count: 0x1000))) == nil)
    }

    @Test func storageKeyMatchesAndroid() {
        let id = GameIdentity(system: .gba, internalTitle: "POKEMON EMER", gameCode: "BPEE", titleId: nil, crc32: 0x1F1C08FB, headerValid: true)
        #expect(id.storageKey == "BPEE_1F1C08FB")
        #expect(GameIdentity.sanitize("a/b:c?") == "a_b_c_")
        #expect(GameIdentity.sanitize("  ") == "unknown")
    }

    @Test func systemFromFileName() {
        #expect(GameSystem.fromFileName("Pokemon.GBA") == .gba)
        #expect(GameSystem.fromFileName("x.cci") == .n3ds)
        #expect(GameSystem.fromFileName("noext") == nil)
        #expect(GameSystem.fromFileName("trailing.") == nil)
    }
}
