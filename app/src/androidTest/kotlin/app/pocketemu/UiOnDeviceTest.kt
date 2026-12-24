package app.pocketemu

import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pocketemu.core.input.GamepadMapping
import app.pocketemu.core.input.PadAction
import app.pocketemu.core.model.GameSystem
import app.pocketemu.game.FocusMode
import app.pocketemu.game.GameActivity
import app.pocketemu.input.Gamepads
import app.pocketemu.input.KeyCapture
import app.pocketemu.library.CoverRepository
import app.pocketemu.library.RomEntry
import app.pocketemu.settings.AppSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 截圖存到 cache/shots，供人工檢查版面 */
@RunWith(AndroidJUnit4::class)
class UiOnDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val shots = File(ctx.cacheDir, "shots").apply { mkdirs() }

    private fun save(b: Bitmap, name: String) = File(shots, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    private fun shot(name: String) = save(inst.uiAutomation.takeScreenshot(), name)

    private val games = listOf(
        GameSystem.NES to "Super Mario Bros. (World).nes", GameSystem.SNES to "Super Metroid (Japan, USA) (En,Ja).sfc",
        GameSystem.GB to "Tetris (World) (Rev 1).gb", GameSystem.GBC to "Pokemon - Crystal Version (USA).gbc",
        GameSystem.GBA to "Metroid Fusion (USA).gba", GameSystem.NDS to "Mario Kart DS.nds", GameSystem.N3DS to "Mario Kart 7 (USA).3ds",
        GameSystem.GC to "Super Mario Sunshine (USA).rvz", GameSystem.WII to "Mario Kart Wii (USA).wbfs", GameSystem.SWITCH to "Switch 遊戲範例.nsp",
    ).map { (s, n) -> RomEntry(Uri.parse("file:///itest/$n"), n, 1 shl 20, s) }

    @Test fun libraryWithCovers() {
        val repo = CoverRepository.get(ctx)
        val got = runBlocking { games.map { g -> async { g.system to repo.load(g) } }.awaitAll() }.toMap()
        got.forEach { (s, b) -> if (s == GameSystem.SWITCH) assertNull(b) else assertNotNull("$s 沒有封面", b) }

        val a = inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            inst.runOnMainSync {
                val vm = ViewModelProvider(a)[MainViewModel::class.java]
                val f = MainViewModel::class.java.getDeclaredField("_library").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST") val flow = f.get(vm) as MutableStateFlow<LibraryState>
                flow.value = flow.value.copy(roms = games)
            }
            Thread.sleep(1500); shot("1-library")
            for (name in listOf("2-gamepad", "3-device")) { key(a::dispatchKeyEvent, KeyEvent.KEYCODE_BUTTON_R1); Thread.sleep(900); shot(name) }
        } finally {
            inst.runOnMainSync { a.finish() }
            File(ctx.filesDir, "covers").listFiles()?.forEach { it.delete() }
        }
    }

    private fun key(dispatch: (KeyEvent) -> Boolean, code: Int) = inst.runOnMainSync {
        val t = SystemClock.uptimeMillis(); val id = Gamepads.list().firstOrNull()?.id ?: 0
        for (act in 0..1) dispatch(KeyEvent(t, t, act, code, 0, 0, id, 0, 0, InputDevice.SOURCE_GAMEPAD))
    }

    @Test fun remappedButtonIsUsedInGame() {
        val pad = Gamepads.list().firstOrNull(); assumeTrue(pad != null)
        val s = AppSettings.get(ctx); val before = s.mapping(pad!!.descriptor); val focus = s.focusMode.value
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val filter = nm.currentInterruptionFilter
        val rom = File(ctx.cacheDir, "itest-ui.gb")
        inst.context.assets.open("test.gb").use { i -> rom.outputStream().use { i.copyTo(it) } }
        try {
            // 設定畫面的擷取流程
            var captured = 0
            KeyCapture.listener = { _, k -> captured = k }
            key({ KeyCapture.onKey(it) }, KeyEvent.KEYCODE_BUTTON_THUMBL)
            KeyCapture.listener = null
            assertEquals(KeyEvent.KEYCODE_BUTTON_THUMBL, captured)
            s.setMapping(pad.descriptor, GamepadMapping.BY_POSITION.assign(PadAction.FAST_FORWARD, captured)); s.setFocusMode(false)

            val g = inst.startActivitySync(GameActivity.intent(ctx, Uri.fromFile(rom)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as GameActivity
            while (g.retroView?.isReady != true) Thread.sleep(50)
            Thread.sleep(1500)
            key(g::dispatchKeyEvent, captured); assertEquals("改過的按鍵應切換快轉", 2, g.speed)
            inst.runOnMainSync {
                g.secondScreen?.decor?.takeIf { it.width > 0 }?.let { d ->
                    save(Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888).also { d.draw(Canvas(it)) }, "4-panel")
                }
            }
            shot("5-game")
            inst.runOnMainSync { g.toggleFocusMode() }; Thread.sleep(500)
            if (FocusMode.hasAccess(ctx) && filter == NotificationManager.INTERRUPTION_FILTER_ALL)
                assertEquals("專注時應開啟勿擾", NotificationManager.INTERRUPTION_FILTER_PRIORITY, nm.currentInterruptionFilter)
            inst.runOnMainSync { g.openMenu() }; Thread.sleep(900); shot("6-menu")
            inst.runOnMainSync { g.finish() }
            while (!g.isDestroyed) Thread.sleep(50)
            Thread.sleep(300)
            assertEquals("離開遊戲應還原勿擾", filter, nm.currentInterruptionFilter)
        } finally { s.setMapping(pad.descriptor, before); s.setFocusMode(focus); rom.delete(); FocusMode.restore(ctx) }
    }
}
