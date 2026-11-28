package app.pocketemu.core

import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.ByteArrayRomSource
import app.pocketemu.core.rom.Checksums
import app.pocketemu.core.rom.GameIdentifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RomIdentifyTest {

    private val gbLogo = intArrayOf(
        0xCE, 0xED, 0x66, 0x66, 0xCC, 0x0D, 0x00, 0x0B, 0x03, 0x73, 0x00, 0x83, 0x00, 0x0C, 0x00, 0x0D,
        0x00, 0x08, 0x11, 0x1F, 0x88, 0x89, 0x00, 0x0E, 0xDC, 0xCC, 0x6E, 0xE6, 0xDD, 0xDD, 0xD9, 0x99,
        0xBB, 0xBB, 0x67, 0x63, 0x6E, 0x0E, 0xEC, 0xCC, 0xDD, 0xDC, 0x99, 0x9F, 0xBB, 0xB9, 0x33, 0x3E,
    )

    private fun ByteArray.put(off: Int, s: String) = s.forEachIndexed { i, c -> this[off + i] = c.code.toByte() }

    fun makeGb(title: String, cgb: Boolean): ByteArray {
        val r = ByteArray(0x8000)
        gbLogo.forEachIndexed { i, b -> r[0x104 + i] = b.toByte() }
        r.put(0x134, title)
        if (cgb) r[0x143] = 0x80.toByte()
        var x = 0
        for (i in 0x134..0x14C) x = (x - (r[i].toInt() and 0xFF) - 1) and 0xFF
        r[0x14D] = x.toByte()
        return r
    }

    fun makeGba(title: String, code: String): ByteArray {
        val r = ByteArray(0x1000)
        r.put(0xA0, title); r.put(0xAC, code); r.put(0xB0, "01")
        r[0xB2] = 0x96.toByte()
        var chk = 0
        for (i in 0xA0..0xBC) chk -= (r[i].toInt() and 0xFF)
        r[0xBD] = ((chk - 0x19) and 0xFF).toByte()
        return r
    }

    fun makeNds(title: String, code: String): ByteArray {
        val r = ByteArray(0x1000)
        r.put(0, title); r.put(0x0C, code)
        val crc = Checksums.crc16Modbus(r, 0, 0x15E)
        r[0x15E] = (crc and 0xFF).toByte(); r[0x15F] = (crc shr 8).toByte()
        return r
    }

    fun makeNcsd(titleId: Long, product: String): ByteArray {
        val r = ByteArray(0x8000)
        r.put(0x100, "NCSD")
        for (i in 0 until 8) r[0x108 + i] = (titleId ushr (8 * i)).toByte()
        r[0x120] = 0x20 // 分區 0 位於 0x20 * 0x200 = 0x4000
        r.put(0x4000 + 0x100, "NCCH")
        r.put(0x4000 + 0x150, product)
        return r
    }

    @Test fun crc16MatchesKnownVector() {
        // CRC-16/MODBUS("123456789") = 0x4B37
        assertEquals(0x4B37, Checksums.crc16Modbus("123456789".toByteArray()))
    }

    @Test fun identifiesGbAndGbc() {
        val gb = GameIdentifier.identify(ByteArrayRomSource("a.gb", makeGb("TETRIS", false)))!!
        assertEquals(GameSystem.GB, gb.system); assertEquals("TETRIS", gb.internalTitle); assertTrue(gb.headerValid)
        // 副檔名寫 .gb 但 header 標示 CGB → 應判為 GBC
        val gbc = GameIdentifier.identify(ByteArrayRomSource("b.gb", makeGb("POKEMON", true)))!!
        assertEquals(GameSystem.GBC, gbc.system)
        assertNotNull(gbc.crc32)
    }

    @Test fun identifiesGbaEvenWithWrongExtension() {
        val id = GameIdentifier.identify(ByteArrayRomSource("game.bin", makeGba("POKEMON EMER", "BPEE")))!!
        assertEquals(GameSystem.GBA, id.system)
        assertEquals("BPEE", id.gameCode)
        assertTrue(id.headerValid)
        assertTrue(id.storageKey.startsWith("BPEE_"))
    }

    @Test fun identifiesNds() {
        val id = GameIdentifier.identify(ByteArrayRomSource("x.nds", makeNds("POKEMON D", "ADAE")))!!
        assertEquals(GameSystem.NDS, id.system); assertEquals("ADAE", id.gameCode); assertTrue(id.headerValid)
    }

    @Test fun identifies3dsTitleId() {
        val id = GameIdentifier.identify(ByteArrayRomSource("x.3ds", makeNcsd(0x000400000008FE00L, "CTR-P-ASPE")))!!
        assertEquals(GameSystem.N3DS, id.system)
        assertEquals("000400000008FE00", id.titleId)
        assertEquals("CTR-P-ASPE", id.gameCode)
        assertNull(id.crc32) // 3DS 不計算 CRC
        assertEquals("000400000008FE00", id.storageKey)
    }

    @Test fun identifies3dsxHomebrew() {
        val data = ByteArray(0x400).also { "3DSX".forEachIndexed { i, c -> it[i] = c.code.toByte() } }
        val id = GameIdentifier.identify(ByteArrayRomSource("ftpd.3dsx", data))!!
        assertEquals(GameSystem.N3DS, id.system)
        assertEquals("ftpd", id.internalTitle)
        assertNull(id.titleId)
        assertNotNull(id.crc32)
        assertTrue(id.storageKey.startsWith("ftpd_"))
    }

    @Test fun unknownDataReturnsNull() {
        assertNull(GameIdentifier.identify(ByteArrayRomSource("x.bin", ByteArray(0x1000))))
    }
}
