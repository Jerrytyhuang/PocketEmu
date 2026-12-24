package app.pocketemu.core

import app.pocketemu.core.cheats.CheatCodeEncoder
import app.pocketemu.core.cheats.ValueWidth
import app.pocketemu.core.emulation.CoreBackend
import app.pocketemu.core.emulation.CoreRegistry
import app.pocketemu.core.gpu.DriverRecommender
import app.pocketemu.core.gpu.GpuInfo
import app.pocketemu.core.layout.DualScreenSplit
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.ByteArrayRomSource
import app.pocketemu.core.rom.Checksums
import app.pocketemu.core.rom.GameIdentifier
import app.pocketemu.core.rom.SwitchFile
import app.pocketemu.core.cheats.CheatFinder
import app.pocketemu.core.storage.StateCompression
import kotlin.test.*

class NewSystemsTest {
    private fun ByteArray.put(off: Int, s: String) = apply { s.forEachIndexed { i, c -> this[off + i] = c.code.toByte() } }
    private fun ByteArray.be32(off: Int, v: Long) = apply { for (i in 0..3) this[off + i] = (v ushr (24 - 8 * i)).toByte() }
    private fun ByteArray.le32(off: Int, v: Long) = apply { for (i in 0..3) this[off + i] = (v ushr (8 * i)).toByte() }
    private fun id(name: String, d: ByteArray) = GameIdentifier.identify(ByteArrayRomSource(name, d))

    private fun disc(wii: Boolean, gameId: String, title: String, size: Int = 0x1000) =
        ByteArray(size).put(0, gameId).put(0x20, title).be32(if (wii) 0x18 else 0x1C, if (wii) 0x5D1C9EA3L else 0xC2339F3DL)

    @Test fun nes() {
        val r = id("Super Game (Japan).nes", ByteArray(0x4010).put(0, "NES\u001A"))!!
        assertEquals(GameSystem.NES, r.system); assertEquals("Super Game (Japan)", r.internalTitle); assertNotNull(r.crc32)
        assertEquals(GameSystem.NES, id("x.fds", ByteArray(0x1000).put(0, "FDS\u001A"))!!.system)
    }

    @Test fun snesIgnoresCopierHeaderInCrc() {
        val rom = ByteArray(0x10000).put(0x7FC0, "TEST GAME            ")
        rom[0x7FDC] = 0xCB.toByte(); rom[0x7FDD] = 0xED.toByte(); rom[0x7FDE] = 0x34; rom[0x7FDF] = 0x12
        val plain = id("a.sfc", rom)!!
        val headered = id("a.smc", ByteArray(512) + rom)!!
        assertEquals("TEST GAME", plain.internalTitle); assertTrue(plain.headerValid)
        assertEquals(Checksums.crc32(rom.inputStream()), plain.crc32)
        assertEquals(plain.crc32, headered.crc32)
        assertEquals(plain.storageKey, headered.storageKey)
    }

    @Test fun isoIsClassifiedByContent() {
        assertEquals(GameSystem.GC, id("a.iso", disc(false, "GENE01", "Everything or Nothing"))!!.system)
        val w = id("a.iso", disc(true, "SOIE01", "Megamix"))!!
        assertEquals(GameSystem.WII, w.system); assertEquals("SOIE01", w.gameCode); assertNull(w.crc32)
        assertNull(id("ps2.iso", ByteArray(0x10000)), "不是 GC / Wii 的 ISO 不應列入")
    }

    @Test fun compressedDiscContainers() {
        val rvz = ByteArray(0x200).put(0, "RVZ\u0001").be32(0x48, 2)
        disc(true, "RMCE01", "Kart").copyInto(rvz, 0x58, 0, 0x80)
        assertEquals("RMCE01", id("a.rvz", rvz)!!.gameCode)
        val wbfs = ByteArray(0x400).put(0, "WBFS").also { it[8] = 9 }
        disc(true, "RSBE01", "Brawl").copyInto(wbfs, 0x200, 0, 0x80)
        assertEquals("RSBE01", id("a.wbfs", wbfs)!!.gameCode)
        assertEquals(GameSystem.GC, id("a.gcz", ByteArray(0x200).le32(0, 0xB10BC001L))!!.system)
    }

    @Test fun switchFiles() {
        assertTrue(SwitchFile.isBaseGame("Game [0100ABCD12340000][v0].nsp"))
        assertFalse(SwitchFile.isBaseGame("Game [0100ABCD12340800][v65536].nsp"))
        assertFalse(SwitchFile.isBaseGame("Game [DLC].nsp"))
        assertTrue(SwitchFile.isBaseGame("遊戲.xci"))
        val tik = "0100abcd123400000000000000000004.tik\u0000"
        val nsp = ByteArray(0x400).put(0, "PFS0").le32(4, 1).le32(8, tik.length.toLong()).put(0x28, tik)
        val r = id("遊戲.nsp", nsp)!!
        assertEquals(GameSystem.SWITCH, r.system); assertEquals("0100ABCD12340000", r.titleId)
        assertEquals(GameSystem.SWITCH, id("a.xci", ByteArray(0x400).put(0x100, "HEAD"))!!.system)
    }

    @Test fun everySystemHasSomewhereToRun() {
        GameSystem.entries.forEach { s ->
            if (s.externalOnly) { assertNotNull(CoreRegistry.externalFor(s)); assertFails { CoreRegistry.builtinFor(s) } }
            else assertEquals(CoreBackend.LIBRETRO, CoreRegistry.builtinFor(s).backend)
        }
    }

    @Test fun rawCheatCodes() {
        assertEquals("0075:63", CheatCodeEncoder.native(GameSystem.NES, "", 0x75, ValueWidth.U8, 99)!!.code)
        assertEquals("7E0010:34\n7E0011:12", CheatCodeEncoder.native(GameSystem.SNES, "", 0x7E0010, ValueWidth.U16, 0x1234)!!.code)
        assertNull(CheatCodeEncoder.native(GameSystem.SWITCH, "", 0, ValueWidth.U8, 1))
    }

    @Test fun dualScreenOnlyForDualScreenConsoles() {
        val s = DualScreenSplit.forSystem(GameSystem.N3DS)!!
        // 下螢幕 320×240（在 400×480 的合成畫面裡）
        assertEquals(320f / 240f, 400 * s.second.width / (480 * s.second.height), 0.001f)
        assertNull(DualScreenSplit.forSystem(GameSystem.GBA))
    }

    @Test fun dolphinIsBuiltIn() {
        assertEquals("dolphin_libretro", CoreRegistry.builtinFor(GameSystem.GC).id)
        assertEquals("dolphin_libretro", CoreRegistry.builtinFor(GameSystem.WII).id)
        assertEquals(GameSystem.GC, id("homebrew.dol", ByteArray(0x200))!!.system)
        assertTrue(CheatFinder.datUrl(GameSystem.WII).contains("redump"))
    }

    @Test fun stateCompressionRoundTrip() {
        val raw = ByteArray(3_000_000) { if (it < 700_000) (it * 31 xor (it shr 7)).toByte() else 0 }
        val z = StateCompression.pack(raw)
        assertTrue(z.size < raw.size / 2)
        assertContentEquals(raw, StateCompression.unpack(z))
        assertNull(StateCompression.unpack(z.copyOf(z.size / 2)))
        assertNull(StateCompression.unpack(raw))
        assertContentEquals(ByteArray(0), StateCompression.unpack(StateCompression.pack(ByteArray(0))))
    }
}
