import Foundation
import Testing
@testable import PocketEmuCore

final class FakeHttp: HttpClient, @unchecked Sendable {
    let responses: [String: String]
    private(set) var requested: [String] = []
    private let lock = NSLock()

    init(_ responses: [String: String]) { self.responses = responses }

    func getText(_ url: String) async throws -> String {
        lock.withLock { requested.append(url) }
        guard let r = responses[url] else { throw HttpError(status: 404, url: url) }
        return r
    }
}

private let dat = """
clrmamepro (
\tname "Nintendo - Game Boy Advance"
)

game (
\tname "007 - NightFire (USA, Europe) (En,Fr,De)"
\tserial "BJBE"
\trom ( name "007 - NightFire (USA, Europe) (En,Fr,De).gba" size 8388608 crc 1A2B3C4D md5 00 serial "BJBE" )
)
game (
\tname "Pokemon - Emerald Version (USA, Europe)"
\trom ( name "x.gba" size 16777216 crc 1F1C08FB serial "BPEE" )
)
"""

@Suite struct CheatTests {
    @Test func chtRoundTrip() {
        let text = """
        cheats = 2

        cheat0_desc = "Enable Code (Must Be On)"
        cheat0_code = "00007358+000A+100092B8+0007"
        cheat0_enable = false

        cheat1_desc = "Infinite Health"
        cheat1_code = "3200074A+0008"
        cheat1_enable = true
        """
        let cheats = ChtFormat.parse(text)
        #expect(cheats.count == 2)
        #expect(cheats[0].code == "00007358\n000A\n100092B8\n0007")
        #expect(cheats[1].enabled)
        #expect(ChtFormat.parse(ChtFormat.write(cheats)) == cheats)
    }

    @Test func gatewayParseAndWrite() {
        let text = "\n\n[1001 Lives (Story Mode)]\n102085B8 000003E9\n\n[Multi]\n*citra_enabled\n28054150 00000009\nd2000000 00000000\n{comment}\n"
        let cheats = GatewayFormat.parse(text)
        #expect(cheats.count == 2)
        #expect(cheats[0].code == "102085B8 000003E9")
        #expect(cheats[1].enabled)
        #expect(cheats[1].code == "28054150 00000009\nD2000000 00000000")
        #expect(GatewayFormat.parse(GatewayFormat.write(cheats)) == cheats)
    }

    @Test func datIndexLookups() {
        let idx = DatIndex.parse(dat)
        #expect(idx.count == 2)
        #expect(idx.name(forCrc: "1f1c08fb") == "Pokemon - Emerald Version (USA, Europe)")
        #expect(idx.names(forSerial: "BJBE") == ["007 - NightFire (USA, Europe) (En,Fr,De)"])
    }

    @Test func scoring() {
        #expect(CheatFinder.score(gameName: "Pokemon - Emerald Version (USA, Europe)", chtFile: "Pokemon - Emerald Version (USA, Europe) (Code Breaker).cht") == 100)
        #expect((61...99).contains(CheatFinder.score(gameName: "007 - NightFire (USA, Europe) (En,Fr,De)", chtFile: "007 - NightFire (USA, Europe) (Code Breaker).cht")))
        #expect(CheatFinder.score(gameName: "Pokemon - Ruby Version (USA)", chtFile: "Pokemon - Emerald Version (USA) (Code Breaker).cht") == 0)
    }

    @Test func finderLibretroFlow() async throws {
        let gh = "https://api.github.com/repos/libretro/libretro-database/git/trees"
        let http = FakeHttp([
            CheatFinder.datUrl(.gba): dat,
            "\(gh)/master": #"{"tree":[{"path":"cht","type":"tree","sha":"C1"}]}"#,
            "\(gh)/C1": #"{"tree":[{"path":"Nintendo - Game Boy Advance","type":"tree","sha":"G1"}]}"#,
            "\(gh)/G1": #"""
            {"tree":[
              {"path":"Pokemon - Emerald Version (USA, Europe) (Code Breaker).cht","type":"blob","sha":"a"},
              {"path":"Pokemon - Emerald Version (USA, Europe) (Action Replay).cht","type":"blob","sha":"b"},
              {"path":"Pokemon - Ruby Version (USA) (Code Breaker).cht","type":"blob","sha":"c"}]}
            """#,
        ])
        let id = GameIdentity(system: .gba, internalTitle: "POKEMON EMER", gameCode: "BPEE", titleId: nil, crc32: 0x1F1C08FB, headerValid: true)
        let finder = CheatFinder(http: http)
        let c = try await finder.findCandidates(id)
        #expect(c.count == 2)
        #expect(c.allSatisfy { $0.score == 100 })
        #expect(c[0].url.contains("Pokemon%20-%20Emerald%20Version%20%28USA%2C%20Europe%29"))
        // 第二次查詢應使用快取，不再打 API
        let before = http.requested.count
        _ = try await finder.findCandidates(id)
        #expect(http.requested.count == before)
    }

    @Test func finderCrcMissFallsBackToSerial() async throws {
        let http = FakeHttp([CheatFinder.datUrl(.gba): dat])
        let id = GameIdentity(system: .gba, internalTitle: "POKEMON EMER", gameCode: "BPEE", titleId: nil, crc32: 0xDEADBEEF, headerValid: true)
        #expect(try await CheatFinder(http: http).resolveGameNames(id) == ["Pokemon - Emerald Version (USA, Europe)"])
    }

    @Test func finder3dsByTitleId() async throws {
        let http = FakeHttp([
            "https://api.github.com/repos/iSharingan/CTRPF-AR-CHEAT-CODES/git/trees/master?recursive=1": #"""
            {"tree":[
              {"path":"Cheats/1001 Spikes (USA)/000400000008FE00.txt","type":"blob","sha":"1"},
              {"path":"Cheats/Other (USA)/0004000000123400.txt","type":"blob","sha":"2"},
              {"path":"README.md","type":"blob","sha":"3"}]}
            """#,
        ])
        let id = GameIdentity(system: .n3ds, internalTitle: "CTR-P-ASPE", gameCode: "CTR-P-ASPE", titleId: "000400000008FE00", crc32: nil, headerValid: true)
        let c = try await CheatFinder(http: http).findCandidates(id)
        #expect(c.count == 1)
        #expect(c[0].displayName == "1001 Spikes (USA)")
        #expect(c[0].format == .gatewayAr)
        #expect(c[0].url == "https://raw.githubusercontent.com/iSharingan/CTRPF-AR-CHEAT-CODES/master/Cheats/1001%20Spikes%20%28USA%29/000400000008FE00.txt")
    }

    @Test func memorySearchFindsHealth() {
        let region = MemoryRegion(name: "WRAM", consoleBase: 0x0200_0000, size: 64)
        var ram = [UInt8](repeating: 0, count: 64)
        func setU16(_ off: Int, _ v: Int) { ram[off] = UInt8(v & 0xFF); ram[off + 1] = UInt8((v >> 8) & 0xFF) }
        setU16(10, 100); setU16(20, 100); setU16(30, 7)

        let s = MemorySearch(region: region, width: .u16)
        s.start(ram)
        #expect(s.candidateCount == 32)
        s.filter(ram, .equalTo(100))
        #expect(s.candidateCount == 2)
        setU16(10, 80); setU16(20, 100) // 受傷：位址 10 減少
        s.filter(ram, .decreased)
        let hits = s.results()
        #expect(hits.count == 1)
        #expect(hits[0].consoleAddress == 0x0200_000A)
        #expect(hits[0].value == 80)
        setU16(10, 60)
        s.filter(ram, .decreasedBy(20))
        #expect(s.candidateCount == 1)
    }

    @Test func encodesNativeCodes() {
        #expect(CheatCodeEncoder.native(.gb, "x", address: 0xC134, width: .u8, value: 0xFF)?.code == "01FF34C1")
        #expect(CheatCodeEncoder.native(.nds, "x", address: 0x0200000A, width: .u32, value: 999)?.code == "0200000A 000003E7")
        #expect(CheatCodeEncoder.native(.n3ds, "x", address: 0x0200000A, width: .u16, value: 99)?.code == "1200000A 00000063")
        #expect(CheatCodeEncoder.native(.gba, "x", address: 0x0200000A, width: .u16, value: 99)?.code == "8200000A 0063")
        let patch = CheatCodeEncoder.memoryPatch("x", hit: SearchHit(offset: 10, consoleAddress: 0x0200000A, value: 80), width: .u16, value: 99)
        #expect(patch.code == "U16:0200000A:63")
        let parsed = CheatCodeEncoder.parseMemoryPatch(patch.code)
        #expect(parsed?.width == .u16)
        #expect(parsed?.address == 0x0200000A)
        #expect(parsed?.value == 99)
    }
}
