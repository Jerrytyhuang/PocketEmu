package app.pocketemu.core

import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.GameIdentity
import app.pocketemu.core.storage.*
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StorageTest {
    private fun newTree() = LocalStorageTree(Files.createTempDirectory("pocketemu").toFile())
    private val game = GameIdentity(GameSystem.GBA, "POKEMON EMER", "BPEE", null, 0x1F1C08FBL, true)

    @Test fun layoutPaths() {
        assertEquals("saves/gba/BPEE_1F1C08FB.sav", StorageLayout.batterySave(game))
        assertEquals("states/gba/BPEE_1F1C08FB/slot3.state", StorageLayout.stateFile(game, 3))
        val ds3 = GameIdentity(GameSystem.N3DS, "x", null, "000400000008FE00", null, true)
        assertEquals("3ds/cheats/000400000008FE00.txt", StorageLayout.cheatFile(ds3))
    }

    @Test fun initializeCreatesFolders() {
        val t = newTree()
        StorageLayout.initialize(t)
        assertTrue(t.exists("saves/gba")); assertTrue(t.exists("states/n3ds")); assertTrue(t.exists("README.txt"))
    }

    @Test fun batterySaveSessionBackups() {
        val t = newTree()
        val sm = SaveManager(t, keepBackups = 3)
        val p = StorageLayout.batterySave(game)
        assertNull(sm.readBatterySave(game))
        sm.beginSession(game) // 沒有存檔時不做事
        assertFalse(sm.writeBatterySave(game, ByteArray(0)), "空的 SRAM 不寫")

        // 5 次遊玩，每次遊玩中自動存檔多次
        for (session in 1..5) {
            sm.beginSession(game)
            for (tick in 1..4) sm.writeBatterySave(game, byteArrayOf(session.toByte(), tick.toByte()))
            assertFalse(sm.writeBatterySave(game, byteArrayOf(session.toByte(), 4)), "內容相同不應重寫")
        }
        assertContentEquals(byteArrayOf(5, 4), sm.readBatterySave(game))
        // .bak1～3 = 第 5、4、3 次遊玩「開始前」的存檔，不會被遊玩中的自動存檔洗掉
        assertContentEquals(byteArrayOf(4, 4), t.readBytes("$p.bak1"))
        assertContentEquals(byteArrayOf(3, 4), t.readBytes("$p.bak2"))
        assertContentEquals(byteArrayOf(2, 4), t.readBytes("$p.bak3"))
        assertFalse(t.exists("$p.bak4")); assertFalse(t.exists("$p.tmp"))

        // 再開一次 → 第 6 次遊玩前的 [5,4] 進 .bak1；沒玩就關掉、又開 → 不應重複輪替
        sm.beginSession(game); sm.beginSession(game); sm.beginSession(game)
        assertContentEquals(byteArrayOf(5, 4), t.readBytes("$p.bak1"))
        assertContentEquals(byteArrayOf(4, 4), t.readBytes("$p.bak2"))
        assertContentEquals(byteArrayOf(3, 4), t.readBytes("$p.bak3"))

        sm.restoreBackup(game, 3)
        assertContentEquals(byteArrayOf(3, 4), sm.readBatterySave(game))
        assertContentEquals(byteArrayOf(5, 4), t.readBytes("$p.bak1"), "還原前的版本應保留")
    }

    @Test fun saveStatesWithMeta() {
        val t = newTree()
        val sm = SaveManager(t, clock = { 1_000L })
        sm.writeState(game, 1, byteArrayOf(1, 2, 3), byteArrayOf(9), "mgba", "0.10.5")
        sm.writeState(game, 0, byteArrayOf(7), null, "mgba", "0.10.5")
        sm.writeState(game, 0, byteArrayOf(8), null, "mgba", "0.10.5")
        val states = sm.listStates(game)
        assertEquals(listOf(0, 1), states.map { it.slot })
        assertContentEquals(byteArrayOf(8), sm.readState(game, 0))
        assertTrue(t.exists(StorageLayout.stateFile(game, 0) + ".bak1"), "自動槽保留上一份")
        assertTrue(sm.isStateCompatible(states[1], "mgba", "0.10.5"))
        assertFalse(sm.isStateCompatible(states[1], "mgba", "0.11.0"))
    }

    @Test fun backupAndRestore() {
        val src = newTree()
        StorageLayout.initialize(src)
        val sm = SaveManager(src)
        sm.writeBatterySave(game, byteArrayOf(1))
        sm.beginSession(game)                     // 產生 .bak1，不應進備份
        sm.writeBatterySave(game, byteArrayOf(2))
        sm.writeState(game, 1, byteArrayOf(5), null, "mgba", "1")
        src.writeText("cheats/gba/BPEE_1F1C08FB.cht", "cheats = 0\n")
        src.writeText("3ds/cheats/000400000008FE00.txt", "[x]\n00000000 00000000\n")
        src.writeText("3ds/builtin/sdmc/save.bin", "3ds")

        val bm = BackupManager(src)
        val savesOnly = ByteArrayOutputStream().also { bm.createBackup(it, includeStates = false) }
        val full = ByteArrayOutputStream()
        val manifest = bm.createBackup(full, includeStates = true)
        assertEquals(
            listOf("3ds/builtin/sdmc/save.bin", "3ds/cheats/000400000008FE00.txt",
                "cheats/gba/BPEE_1F1C08FB.cht", "saves/gba/BPEE_1F1C08FB.sav",
                "states/gba/BPEE_1F1C08FB/slot1.json", "states/gba/BPEE_1F1C08FB/slot1.state"),
            manifest.files,
        )

        val dst = newTree()
        SaveManager(dst).writeBatterySave(game, byteArrayOf(42)) // 目的地已有不同存檔
        val report = BackupManager(dst).restore(full.toByteArray().inputStream())
        assertEquals(6, report.restored.size)
        assertContentEquals(byteArrayOf(2), SaveManager(dst).readBatterySave(game))
        assertContentEquals(byteArrayOf(42), dst.readBytes(StorageLayout.batterySave(game) + ".bak1"), "被覆蓋的存檔要保留")

        val r2 = BackupManager(dst).restore(savesOnly.toByteArray().inputStream())
        assertTrue(r2.restored.isEmpty(), "內容相同不應重複還原")
    }

    @Test fun restoreRejectsZipSlip() {
        val bad = ByteArrayOutputStream()
        ZipOutputStream(bad).use { z ->
            listOf("saves/../../evil.txt", "/etc/passwd", "other/x.txt").forEach {
                z.putNextEntry(ZipEntry(it)); z.write(1); z.closeEntry()
            }
        }
        val t = newTree()
        val r = BackupManager(t).restore(bad.toByteArray().inputStream())
        assertTrue(r.restored.isEmpty())
        assertEquals(3, r.skipped.size)
    }
}
