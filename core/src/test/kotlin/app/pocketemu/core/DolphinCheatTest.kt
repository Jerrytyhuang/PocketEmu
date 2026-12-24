package app.pocketemu.core

import app.pocketemu.core.cheats.*
import app.pocketemu.core.model.GameSystem
import kotlin.test.*

class DolphinCheatTest {
    @Test fun iniRoundTripKeepsEnabledState() {
        val src = "[Core]\nCPUThread = True\n[ActionReplay]\n# c\n\$Max Health\n043c4c08  00000050\n\$Encrypted\nABCD-1234-EFGH5\n" +
            "[Gecko]\n\$Speed [me]\nC26FE200 00000001\n60000000 00000000\n*note\n[ActionReplay_Enabled]\n\$Max Health\n"
        val c = DolphinCheats.parseIni(src)
        assertEquals(listOf("Max Health", "Encrypted", "Speed [me]"), c.map { it.description })
        assertEquals(listOf(true, false, false), c.map { it.enabled })
        assertEquals("043C4C08 00000050", c[0].code); assertEquals(CheatFormat.GECKO, c[2].format)
        val again = CheatFile.parse(GameSystem.GC, CheatFile.write(GameSystem.GC, c))
        assertEquals(c.map { it.code to it.enabled }, again.map { it.code to it.enabled })
        // 給核心的版本：同名也要能分開啟用
        val same = listOf(c[0].copy(enabled = false), c[0].copy(code = "04000000 00000001", enabled = true))
        assertEquals(listOf(false, true), DolphinCheats.parseIni(DolphinCheats.writeForCore(same)).map { it.enabled })
    }

    @Test fun geckoDatabaseTextSkipsIncompleteCodes() {
        val t = "RMCE01\r\nMario Kart Wii\r\n\r\nGood [A]\r\nC26FE200 00000001\r\n60000000 00000000\r\nnote\r\n\r\nFill in\r\n046FE200 80040078\r\n2834XXXX YYYYZZZZ\r\n\r\nOnly text\r\nhello\r\n"
        val c = DolphinCheats.parseGeckoText(t)
        assertEquals(listOf("Good (A)"), c.map { it.description }); assertEquals(2, c[0].code.lines().size)
    }

    @Test fun geckoDatabaseKeepsGameVersion() {
        val c = DolphinCheats.parseGeckoText("GALE01\nMelee\n\nVersion 1.0\n\nA\n041C3374 38030000\n\nVersion 1.1\n\nA\n041C3CD8 38030000\n")
        assertEquals(listOf("A（Version 1.0）", "A（Version 1.1）"), c.map { it.description })
    }

    /** Dolphin 隨附的所有遊戲設定檔都要能解析 */
    @Test fun bundledDolphinSettingsParse() {
        val zip = java.io.File("../app/src/main/assets/dolphin-sys.zip"); org.junit.Assume.assumeTrue(zip.exists())
        var games = 0; var codes = 0
        java.util.zip.ZipFile(zip).use { z ->
            z.entries().asSequence().filter { "/GameSettings/" in it.name && it.name.endsWith(".ini") }.forEach { e ->
                val c = DolphinCheats.parseIni(z.getInputStream(e).readBytes().toString(Charsets.UTF_8))
                if (c.isNotEmpty()) { games++; codes += c.size }
                assertTrue(c.all { it.code.isNotBlank() && it.description.isNotBlank() }, e.name)
            }
        }
        println("隨附代碼：$games 款、$codes 個"); assertTrue(games > 150)
    }

    @Test fun pasteIsValidated() {
        assertNull(DolphinCheats.fromPaste("x", "hello", CheatFormat.GECKO))
        assertNull(DolphinCheats.fromPaste("x", "ABCD-1234-EFGH5", CheatFormat.GECKO))
        assertNotNull(DolphinCheats.fromPaste("x", "ABCD-1234-EFGH5", CheatFormat.ACTION_REPLAY))
    }

    @Test fun memorySearchIsBigEndianAndEncodesActionReplay() {
        val r = MemoryRegion.defaultsFor(GameSystem.WII); assertEquals(listOf(0x8000_0000L, 0x9000_0000L), r.map { it.consoleBase })
        val b = ByteArray(16).also { it[6] = 1; it[7] = 2 }
        val s = MemorySearch(r[0], ValueWidth.U16, littleEndian = !GameSystem.WII.bigEndian)
        s.start(b); s.filter(b, SearchFilter.EqualTo(0x102)); assertEquals(listOf(6), s.results().map { it.offset })
        fun code(a: Long, w: ValueWidth, v: Long) = CheatCodeEncoder.native(GameSystem.GC, "x", a, w, v)?.code
        assertEquals("04200020 12345678", code(0x80200020, ValueWidth.U32, 0x12345678))
        assertEquals("03200020 0000FFFF", code(0x81200020, ValueWidth.U16, 0xFFFF))
        assertEquals("00000007 00000063", code(0x80000007, ValueWidth.U8, 99))
        assertNull(code(0x90000000, ValueWidth.U8, 1))
    }

    @Test fun switchCheatsAreCheckedBeforeEdenSilentlyRejectsThem() {
        assertEquals("0100000000010000", SwitchCheats.titleId(" 0100000000010000 ")); assertNull(SwitchCheats.titleId("0100000000010800")); assertNull(SwitchCheats.titleId("12"))
        assertEquals(SwitchCheats.Check(2, null), SwitchCheats.check("{master}\n04000000 00000000 00000001\n[A]\n04000000 00000000 00000001\n"))
        assertNotNull(SwitchCheats.check("04000000 00000000").error); assertNotNull(SwitchCheats.check("[A]\n0400 zz").error); assertNotNull(SwitchCheats.check("").error)
    }
}
