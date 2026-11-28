package app.pocketemu.core

import app.pocketemu.core.cheats.*
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.GameIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CheatTest {

    @Test fun chtRoundTrip() {
        val text = """
            cheats = 2

            cheat0_desc = "Enable Code (Must Be On)"
            cheat0_code = "00007358+000A+100092B8+0007"
            cheat0_enable = false

            cheat1_desc = "Infinite Health"
            cheat1_code = "3200074A+0008"
            cheat1_enable = true
        """.trimIndent()
        val cheats = ChtFormat.parse(text)
        assertEquals(2, cheats.size)
        assertEquals("00007358\n000A\n100092B8\n0007", cheats[0].code)
        assertTrue(cheats[1].enabled)
        assertEquals(cheats, ChtFormat.parse(ChtFormat.write(cheats)))
    }

    @Test fun gatewayParseAndWrite() {
        val text = "\n\n[1001 Lives (Story Mode)]\n102085B8 000003E9\n\n[Multi]\n*citra_enabled\n28054150 00000009\nd2000000 00000000\n{comment}\n"
        val cheats = GatewayFormat.parse(text)
        assertEquals(2, cheats.size)
        assertEquals("102085B8 000003E9", cheats[0].code)
        assertTrue(cheats[1].enabled)
        assertEquals("28054150 00000009\nD2000000 00000000", cheats[1].code)
        assertEquals(cheats, GatewayFormat.parse(GatewayFormat.write(cheats)))
    }

    private val dat = """
        clrmamepro (
        	name "Nintendo - Game Boy Advance"
        )

        game (
        	name "007 - NightFire (USA, Europe) (En,Fr,De)"
        	serial "BJBE"
        	rom ( name "007 - NightFire (USA, Europe) (En,Fr,De).gba" size 8388608 crc 1A2B3C4D md5 00 serial "BJBE" )
        )
        game (
        	name "Pokemon - Emerald Version (USA, Europe)"
        	rom ( name "x.gba" size 16777216 crc 1F1C08FB serial "BPEE" )
        )
    """.trimIndent()

    @Test fun datIndexLookups() {
        val idx = DatIndex.parse(dat.reader())
        assertEquals(2, idx.size)
        assertEquals("Pokemon - Emerald Version (USA, Europe)", idx.nameForCrc("1f1c08fb"))
        assertEquals(listOf("007 - NightFire (USA, Europe) (En,Fr,De)"), idx.namesForSerial("BJBE"))
    }

    @Test fun scoring() {
        assertEquals(100, CheatFinder.score("Pokemon - Emerald Version (USA, Europe)", "Pokemon - Emerald Version (USA, Europe) (Code Breaker).cht"))
        assertTrue(CheatFinder.score("007 - NightFire (USA, Europe) (En,Fr,De)", "007 - NightFire (USA, Europe) (Code Breaker).cht") in 61..99)
        assertEquals(0, CheatFinder.score("Pokemon - Ruby Version (USA)", "Pokemon - Emerald Version (USA) (Code Breaker).cht"))
    }

    @Test fun finderLibretroFlow() {
        val gh = "https://api.github.com/repos/libretro/libretro-database/git/trees"
        val http = FakeHttp(
            mapOf(
                CheatFinder.datUrl(GameSystem.GBA) to dat,
                "$gh/master" to """{"tree":[{"path":"cht","type":"tree","sha":"C1"}]}""",
                "$gh/C1" to """{"tree":[{"path":"Nintendo - Game Boy Advance","type":"tree","sha":"G1"}]}""",
                "$gh/G1" to """{"tree":[
                    {"path":"Pokemon - Emerald Version (USA, Europe) (Code Breaker).cht","type":"blob","sha":"a"},
                    {"path":"Pokemon - Emerald Version (USA, Europe) (Action Replay).cht","type":"blob","sha":"b"},
                    {"path":"Pokemon - Ruby Version (USA) (Code Breaker).cht","type":"blob","sha":"c"}]}""",
            ),
        )
        val id = GameIdentity(GameSystem.GBA, "POKEMON EMER", "BPEE", null, 0x1F1C08FBL, true)
        val finder = CheatFinder(http)
        val c = finder.findCandidates(id)
        assertEquals(2, c.size)
        assertTrue(c.all { it.score == 100 })
        assertTrue(c[0].url.contains("Pokemon%20-%20Emerald%20Version%20%28USA%2C%20Europe%29"))
        // 第二次查詢應使用快取，不再打 API
        val before = http.requested.size
        finder.findCandidates(id)
        assertEquals(before, http.requested.size)
    }

    @Test fun finderCrcMissFallsBackToSerial() {
        val http = FakeHttp(mapOf(CheatFinder.datUrl(GameSystem.GBA) to dat))
        val id = GameIdentity(GameSystem.GBA, "POKEMON EMER", "BPEE", null, 0xDEADBEEFL, true)
        assertEquals(listOf("Pokemon - Emerald Version (USA, Europe)"), CheatFinder(http).resolveGameNames(id))
    }

    @Test fun finder3dsByTitleId() {
        val http = FakeHttp(
            mapOf(
                "https://api.github.com/repos/iSharingan/CTRPF-AR-CHEAT-CODES/git/trees/master?recursive=1" to """{"tree":[
                    {"path":"Cheats/1001 Spikes (USA)/000400000008FE00.txt","type":"blob","sha":"1"},
                    {"path":"Cheats/Other (USA)/0004000000123400.txt","type":"blob","sha":"2"},
                    {"path":"README.md","type":"blob","sha":"3"}]}""",
            ),
        )
        val id = GameIdentity(GameSystem.N3DS, "CTR-P-ASPE", "CTR-P-ASPE", "000400000008FE00", null, true)
        val c = CheatFinder(http).findCandidates(id)
        assertEquals(1, c.size)
        assertEquals("1001 Spikes (USA)", c[0].displayName)
        assertEquals(CheatFormat.GATEWAY_AR, c[0].format)
        assertEquals("https://raw.githubusercontent.com/iSharingan/CTRPF-AR-CHEAT-CODES/master/Cheats/1001%20Spikes%20%28USA%29/000400000008FE00.txt", c[0].url)
    }

    @Test fun memorySearchFindsHealth() {
        val region = MemoryRegion("WRAM", 0x0200_0000, 64)
        val ram = ByteArray(64)
        fun setU16(off: Int, v: Int) { ram[off] = v.toByte(); ram[off + 1] = (v shr 8).toByte() }
        setU16(10, 100); setU16(20, 100); setU16(30, 7)

        val s = MemorySearch(region, ValueWidth.U16)
        s.start(ram)
        assertEquals(32, s.candidateCount)
        s.filter(ram, SearchFilter.EqualTo(100))
        assertEquals(2, s.candidateCount)
        setU16(10, 80); setU16(20, 100) // 受傷：位址 10 減少
        s.filter(ram, SearchFilter.Decreased)
        val hits = s.results()
        assertEquals(1, hits.size)
        assertEquals(0x0200_000AL, hits[0].consoleAddress)
        assertEquals(80L, hits[0].value)
        setU16(10, 60)
        s.filter(ram, SearchFilter.DecreasedBy(20))
        assertEquals(1, s.candidateCount)
    }

    @Test fun encodesNativeCodes() {
        assertEquals("01FF34C1", CheatCodeEncoder.native(GameSystem.GB, "x", 0xC134, ValueWidth.U8, 0xFF)!!.code)
        assertEquals("0200000A 000003E7", CheatCodeEncoder.native(GameSystem.NDS, "x", 0x0200000A, ValueWidth.U32, 999)!!.code)
        assertEquals("1200000A 00000063", CheatCodeEncoder.native(GameSystem.N3DS, "x", 0x0200000A, ValueWidth.U16, 99)!!.code)
        assertEquals("8200000A 0063", CheatCodeEncoder.native(GameSystem.GBA, "x", 0x0200000A, ValueWidth.U16, 99)!!.code)
        assertEquals("U16:0200000A:63", CheatCodeEncoder.memoryPatch("x", SearchHit(10, 0x0200000A, 80), ValueWidth.U16, 99).code)
    }
}
