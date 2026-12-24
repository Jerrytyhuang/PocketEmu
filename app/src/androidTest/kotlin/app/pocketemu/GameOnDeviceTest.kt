package app.pocketemu

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pocketemu.device.Handheld
import app.pocketemu.game.GameActivity
import app.pocketemu.input.Gamepads
import com.swordfish.libretrodroid.GLRetroView
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 用自製測試 ROM 在實機上驗證核心載入、存檔、手把與雙螢幕（不含任何商業遊戲） */
@RunWith(AndroidJUnit4::class)
class GameOnDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun waitFor(what: String, ms: Long = 15000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        fail("逾時：$what")
    }

    private fun <T> onMain(f: () -> T): T { var r: T? = null; inst.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }

    private fun play(asset: String, block: (GameActivity, GLRetroView) -> Unit) {
        val rom = File(ctx.cacheDir, "itest-$asset")
        inst.context.assets.open(asset).use { i -> rom.outputStream().use { i.copyTo(it) } }
        val a = inst.startActivitySync(GameActivity.intent(ctx, Uri.fromFile(rom)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as GameActivity
        try {
            waitFor("$asset 核心啟動") { a.retroView?.isReady == true }
            Thread.sleep(1200)
            block(a, a.retroView!!)
        } finally {
            onMain { a.finish() }
            waitFor("結束") { a.isDestroyed }
            rom.delete()
        }
    }

    private fun GLRetroView.byteAt(offset: Int) = readMemory(GLRetroView.MEMORY_SYSTEM_RAM, false)[offset]
    private fun assertRunning(v: GLRetroView, offset: Int) {
        val seen = (1..8).map { Thread.sleep(37); v.byteAt(offset) }.toSet()
        assertTrue("主迴圈應持續遞增 RAM，實際 $seen", seen.size > 2)
    }

    private fun center(v: SurfaceView): Int {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        val l = CountDownLatch(1); var code = -1
        PixelCopy.request(v, b, { code = it; l.countDown() }, Handler(Looper.getMainLooper()))
        assertTrue(l.await(3, TimeUnit.SECONDS)); assertEquals(PixelCopy.SUCCESS, code)
        val c = b.getPixel(b.width / 2, b.height / 2)
        File(ctx.cacheDir, "last.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        Log.i("PocketEmuTest", "surface ${b.width}x${b.height} 中心 #%08X 四分之一處 #%08X".format(c, b.getPixel(b.width / 2, b.height / 4)))
        return c
    }

    private fun assertMostly(expected: Int, actual: Int) {
        val e = listOf(Color.red(expected), Color.green(expected), Color.blue(expected)); val a = listOf(Color.red(actual), Color.green(actual), Color.blue(actual))
        assertTrue("預期 $e 實際 $a", e.zip(a).all { (x, y) -> if (x > 128) y > 150 else y < 110 })
    }

    private fun fps(v: GLRetroView): Pair<Double, Double> {
        val old = v.frameTimeListener; var n = 0; var total = 0L; var max = 0L
        v.frameTimeListener = { n++; total += it; if (it > max) max = it }
        val t = SystemClock.elapsedRealtimeNanos(); Thread.sleep(4000); val sec = (SystemClock.elapsedRealtimeNanos() - t) / 1e9
        v.frameTimeListener = old
        return n / sec to total / 1e6 / maxOf(1, n)
    }

    private fun report(name: String, v: GLRetroView) {
        val (f, ms) = fps(v)
        Log.i("PocketEmuTest", "$name：%.1f fps，每幀 %.2f ms".format(f, ms))
        assertTrue("$name 應接近 60 fps，實際 $f", f in 55.0..65.0)
    }

    @Test fun nes() = play("test.nes") { a, v ->
        assertEquals("fceumm", a.session.core.id)
        assertRunning(v, 0x10); assertEquals(0x2000, v.serializeSRAM(false).size)
        assertTrue(v.serializeState(false).isNotEmpty())
        report("FC", v)
    }

    @Test fun snes() = play("test.sfc") { a, v ->
        assertEquals("bsnes_mercury", a.session.core.id)
        assertRunning(v, 0x10); assertEquals(0x800, v.serializeSRAM(false).size)
        assertTrue(v.unserializeState(v.serializeState(false), false))
        assertMostly(Color.RED, center(v))
        report("SFC", v)
    }

    @Test fun gamepadAndQuickSave() = play("test.gb") { a, v ->
        assertRunning(v, 0)
        assumeTrue("需要實體手把", Gamepads.list().isNotEmpty())
        val id = Gamepads.list().first().id
        fun press(code: Int) = onMain {
            val t = SystemClock.uptimeMillis()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
                a.dispatchKeyEvent(KeyEvent(t, t, action, code, 0, 0, id, 0, 0, android.view.InputDevice.SOURCE_GAMEPAD))
        }
        onMain { a.quickSave() }
        waitFor("快速存檔") { a.session.listStates().any { it.slot == 10 } }
        press(KeyEvent.KEYCODE_BUTTON_MODE)
        waitFor("手把開選單") { a.isMenuOpen }
        Thread.sleep(400)
        val paused = v.byteAt(0); Thread.sleep(200); assertEquals("選單開啟時應暫停", paused, v.byteAt(0))
        onMain { a.closeMenu() }; assertRunning(v, 0)
        report("GB", v)
    }

    @Test fun ndsSplitsAcrossScreens() = play("test.nds") { a, v ->
        assertRunning(v, 0x100000)
        if (Handheld.isDualScreenHandheld) {
            waitFor("下螢幕") { a.secondScreen?.isShowing == true && (a.secondScreen?.gameSurface?.height ?: 0) > 0 }
            Thread.sleep(500)
            assertMostly(Color.RED, center(v))
            assertMostly(Color.BLUE, center(a.secondScreen!!.gameSurface!!))
        }
        report("NDS", v)
    }

    /** 第一次編譯著色器時畫面可能晚幾幀才出現 */
    private fun waitRed(v: SurfaceView) = waitFor("紅色畫面", 6000) { Thread.sleep(400); center(v).let { Color.red(it) > 150 && Color.blue(it) < 110 } }

    @Test fun gamecubeOnBuiltinDolphin() = play("test.dol") { a, v ->
        assertEquals("dolphin_libretro", a.session.core.id)
        assertRunning(v, 0x200003)
        waitRed(v)
        report("GC", v)
        // GC 手把：A = 0x0100（big-endian u32 的第 2 個 byte bit 0）
        assertEquals(0, v.byteAt(0x200011).toInt() and 1)
        v.sendKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A)
        waitFor("GC 手把按鍵", 3000) { (v.byteAt(0x200010).toInt() and 0x0F) != 0 || (v.byteAt(0x200011).toInt() and 0xFF) != 0 }
        Log.i("PocketEmuTest", "GC 手把 " + (0..3).joinToString(" ") { "%02X".format(v.byteAt(0x200010 + it)) })
        v.sendKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A)
        // 即時存檔：壓縮、讀回，並確認模擬繼續
        val t = SystemClock.elapsedRealtime(); val since = System.currentTimeMillis()
        onMain { a.quickSave() }
        waitFor("GC 快速存檔", 20000) { a.session.listStates().any { it.slot == 10 && it.createdAtEpochMs >= since } }
        val meta = a.session.listStates().first { it.slot == 10 }
        Log.i("PocketEmuTest", "GC 即時存檔 ${meta.sizeBytes / 1024} KB，${SystemClock.elapsedRealtime() - t} ms")
        assertNull(kotlinx.coroutines.runBlocking { a.session.loadState(v, 10) })
        assertRunning(v, 0x200003); Thread.sleep(300); waitRed(v)
    }

    @Test fun wiiOnBuiltinDolphin() = play("test-wii.dol") { a, v ->
        assertRunning(v, 0x200003)
        waitRed(v)
        report("Wii", v)
        assertTrue("應建立 Wii 內部空間", File(ctx.filesDir, "cores/dolphin/saves/User/Wii").isDirectory)
    }

    private fun GLRetroView.u32(id: Int, off: Long) = java.nio.ByteBuffer.wrap(peekMemory(id, off, 4)).int

    /** Action Replay 由 Dolphin 真的寫入記憶體，並能改數值與關閉 */
    @Test fun dolphinCheats() = play("test.dol") { a, v ->
        val ram = GLRetroView.MEMORY_SYSTEM_RAM
        val before = a.cheats
        fun cheat(value: Long, on: Boolean) = listOf(app.pocketemu.core.cheats.CheatCodeEncoder.native(
            app.pocketemu.core.model.GameSystem.GC, "itest", 0x80200020, app.pocketemu.core.cheats.ValueWidth.U32, value)!!.copy(enabled = on))
        try {
            onMain { a.updateCheats(cheat(0x12345678, true)) }
            waitFor("金手指寫入", 8000) { v.u32(ram, 0x200020) == 0x12345678 }
            onMain { a.updateCheats(cheat(0x0BADCAFE, true)) }
            waitFor("換成新數值", 8000) { v.u32(ram, 0x200020) == 0x0BADCAFE }
            // 選單暫停時也不能卡死
            onMain { a.openMenu() }; Thread.sleep(400)
            onMain { a.updateCheats(cheat(0x0BADCAFE, false)) }; Thread.sleep(500); onMain { a.closeMenu() }
            assertRunning(v, 0x200003)
            waitFor("關閉後不再寫入", 8000) { v.writeMemory(ram, 0x200020, ByteArray(4), false); Thread.sleep(400); v.u32(ram, 0x200020) == 0 }
            report("GC 金手指關閉後", v)
        } finally { onMain { a.updateCheats(before) }; Thread.sleep(500) }
    }

    /** Wii 的第二塊記憶體可以讀、寫、鎖定；鎖定以 big-endian 寫入 */
    @Test fun wiiMem2AndLocks() = play("test-wii.dol") { a, v ->
        val (mem1, mem2) = app.pocketemu.game.MEMORY_IDS
        assertEquals(0x1800000L, v.getMemorySize(mem1)); assertEquals(0x4000000L, v.getMemorySize(mem2))
        val w = app.pocketemu.core.cheats.ValueWidth.U32
        onMain { a.updateLocks(listOf(app.pocketemu.game.MemoryLock(mem1, 0x200030, 0x80200030, w, 0x11223344),
            app.pocketemu.game.MemoryLock(mem2, 0x1000, 0x90001000, w, 0x55667788))) }
        waitFor("兩塊都鎖定", 3000) { v.u32(mem1, 0x200030) == 0x11223344 && v.u32(mem2, 0x1000) == 0x55667788 }
        val t = SystemClock.elapsedRealtime()
        val s = app.pocketemu.core.cheats.MemorySearch(app.pocketemu.core.cheats.MemoryRegion.defaultsFor(app.pocketemu.core.model.GameSystem.WII)[1], w, littleEndian = false)
        val snap = v.readMemory(mem2, false); s.start(snap, owned = true); s.filter(snap, app.pocketemu.core.cheats.SearchFilter.EqualTo(0x55667788), owned = true)
        assertTrue(s.results().any { it.consoleAddress == 0x90001000L })
        Log.i("PocketEmuTest", "搜尋 MEM2 64MB：${SystemClock.elapsedRealtime() - t} ms，${s.candidateCount} 個候選")
        onMain { a.updateLocks(emptyList()) }; Thread.sleep(200)
        v.writeMemory(mem2, 0x1000, ByteArray(4), false); Thread.sleep(200); assertEquals(0, v.u32(mem2, 0x1000))
    }
}
