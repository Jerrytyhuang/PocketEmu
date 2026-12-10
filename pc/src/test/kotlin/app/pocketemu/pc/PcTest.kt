package app.pocketemu.pc

import app.pocketemu.core.cheats.ValueWidth
import app.pocketemu.pc.external.AzaharLauncher
import app.pocketemu.pc.game.GameSession
import app.pocketemu.pc.game.KeyBinding
import java.awt.event.KeyEvent
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PcTest {
    @Test
    fun keyBindingRoundTripAndLocation() {
        val rShift = KeyBinding(KeyEvent.VK_SHIFT, KeyEvent.KEY_LOCATION_RIGHT)
        assertEquals(rShift, KeyBinding.decode(rShift.encode()))
        assertTrue(rShift.matches(KeyEvent.VK_SHIFT, KeyEvent.KEY_LOCATION_RIGHT))
        assertFalse(rShift.matches(KeyEvent.VK_SHIFT, KeyEvent.KEY_LOCATION_LEFT))
        // 一般按鍵不分位置
        assertTrue(KeyBinding(KeyEvent.VK_X).matches(KeyEvent.VK_X, KeyEvent.KEY_LOCATION_STANDARD))
        assertNull(KeyBinding.decode("garbage"))
    }

    @Test
    fun memoryPatchParsing() {
        assertEquals(Triple(ValueWidth.U16, 0x02001234L, 0x3E7L), GameSession.parseMemoryPatch("U16:02001234:3E7"))
        assertNull(GameSession.parseMemoryPatch("3200074A+0008"))
        assertNull(GameSession.parseMemoryPatch("U64:0:0"))
    }

    @Test
    fun unzipRejectsZipSlip() {
        val dir = Files.createTempDirectory("pe-zip").toFile()
        try {
            val zip = File(dir, "evil.zip")
            ZipOutputStream(zip.outputStream()).use { z ->
                z.putNextEntry(ZipEntry("ok/azahar.exe")); z.write(1); z.closeEntry()
                z.putNextEntry(ZipEntry("../escape.txt")); z.write(2); z.closeEntry()
            }
            val dest = File(dir, "out")
            assertFailsWith<IllegalArgumentException> { AzaharLauncher.unzipSafely(zip, dest) }
            assertFalse(File(dir, "escape.txt").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unzipExtractsNormalArchive() {
        val dir = Files.createTempDirectory("pe-zip").toFile()
        try {
            val zip = File(dir, "good.zip")
            ZipOutputStream(zip.outputStream()).use { z ->
                z.putNextEntry(ZipEntry("azahar/azahar.exe")); z.write(byteArrayOf(1, 2, 3)); z.closeEntry()
            }
            val dest = File(dir, "out")
            AzaharLauncher.unzipSafely(zip, dest)
            assertEquals(3, File(dest, "azahar/azahar.exe").length())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun coreLookupNames() {
        val ext = Platform.libExtension
        assertEquals("mgba_libretro.$ext", CoreLocator.fileName(CoreLocator.coreFor(app.pocketemu.core.model.GameSystem.GBA)))
        assertEquals("melondsds_libretro.$ext", CoreLocator.fileName(CoreLocator.coreFor(app.pocketemu.core.model.GameSystem.NDS)))
        assertNull(CoreLocator.fileName(CoreLocator.coreFor(app.pocketemu.core.model.GameSystem.N3DS)))
    }
}
