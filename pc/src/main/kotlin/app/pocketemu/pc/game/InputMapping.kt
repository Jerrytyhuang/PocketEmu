package app.pocketemu.pc.game

import app.pocketemu.pc.libretro.RetroButton
import com.studiohartman.jamepad.ControllerManager
import java.awt.event.KeyEvent
import java.util.logging.Logger
import java.util.prefs.Preferences

private val log = Logger.getLogger("input")

/** 一個鍵盤按鍵：AWT keyCode + 位置（區分左右 Shift） */
data class KeyBinding(val keyCode: Int, val location: Int = KeyEvent.KEY_LOCATION_STANDARD) {
    val label: String
        get() {
            val base = KeyEvent.getKeyText(keyCode)
            return when (location) {
                KeyEvent.KEY_LOCATION_LEFT -> "左 $base"
                KeyEvent.KEY_LOCATION_RIGHT -> "右 $base"
                KeyEvent.KEY_LOCATION_NUMPAD -> "數字鍵 $base"
                else -> base
            }
        }

    fun matches(code: Int, loc: Int): Boolean =
        code == keyCode && (location == KeyEvent.KEY_LOCATION_STANDARD || location == loc || location == KeyEvent.KEY_LOCATION_UNKNOWN)

    fun encode() = "$keyCode:$location"

    companion object {
        fun decode(s: String): KeyBinding? = s.split(':').takeIf { it.size == 2 }?.let {
            val c = it[0].toIntOrNull(); val l = it[1].toIntOrNull()
            if (c != null && l != null) KeyBinding(c, l) else null
        }
    }
}

/** 鍵盤對應（存在 Java Preferences，Windows 上是登錄檔 HKCU\Software\JavaSoft\Prefs） */
object KeyMap {
    private val prefs: Preferences = Preferences.userRoot().node("app/pocketemu/pc/keys")

    val defaults: Map<RetroButton, List<KeyBinding>> = mapOf(
        RetroButton.UP to listOf(KeyBinding(KeyEvent.VK_UP)),
        RetroButton.DOWN to listOf(KeyBinding(KeyEvent.VK_DOWN)),
        RetroButton.LEFT to listOf(KeyBinding(KeyEvent.VK_LEFT)),
        RetroButton.RIGHT to listOf(KeyBinding(KeyEvent.VK_RIGHT)),
        RetroButton.A to listOf(KeyBinding(KeyEvent.VK_X)),
        RetroButton.B to listOf(KeyBinding(KeyEvent.VK_Z)),
        RetroButton.X to listOf(KeyBinding(KeyEvent.VK_S)),
        RetroButton.Y to listOf(KeyBinding(KeyEvent.VK_A)),
        RetroButton.L to listOf(KeyBinding(KeyEvent.VK_Q)),
        RetroButton.R to listOf(KeyBinding(KeyEvent.VK_W)),
        RetroButton.L2 to listOf(KeyBinding(KeyEvent.VK_E)),
        RetroButton.R2 to listOf(KeyBinding(KeyEvent.VK_R)),
        RetroButton.START to listOf(KeyBinding(KeyEvent.VK_ENTER)),
        RetroButton.SELECT to listOf(KeyBinding(KeyEvent.VK_SHIFT, KeyEvent.KEY_LOCATION_RIGHT), KeyBinding(KeyEvent.VK_BACK_SPACE)),
    )

    /** 設定畫面可以改的按鈕 */
    val editable = listOf(
        RetroButton.UP, RetroButton.DOWN, RetroButton.LEFT, RetroButton.RIGHT,
        RetroButton.A, RetroButton.B, RetroButton.X, RetroButton.Y,
        RetroButton.L, RetroButton.R, RetroButton.L2, RetroButton.R2, RetroButton.START, RetroButton.SELECT,
    )

    @Volatile private var cache: Map<RetroButton, List<KeyBinding>> = load()

    private fun load(): Map<RetroButton, List<KeyBinding>> = editable.associateWith { b ->
        prefs.get(b.name, null)?.split(',')?.mapNotNull(KeyBinding::decode)?.takeIf { it.isNotEmpty() } ?: defaults[b].orEmpty()
    }

    fun bindings(): Map<RetroButton, List<KeyBinding>> = cache

    fun set(button: RetroButton, key: KeyBinding) {
        // 同一個鍵只能對應一個按鈕
        for ((b, keys) in cache) if (b != button && keys.any { it == key }) {
            prefs.put(b.name, keys.filter { it != key }.joinToString(",") { it.encode() })
        }
        prefs.put(button.name, key.encode())
        cache = load()
    }

    fun resetDefaults() {
        editable.forEach { prefs.remove(it.name) }
        cache = load()
    }

    fun buttonFor(keyCode: Int, location: Int): RetroButton? =
        cache.entries.firstOrNull { (_, keys) -> keys.any { it.matches(keyCode, location) } }?.key
}

/**
 * 手把（SDL GameController，透過 Jamepad）。依「位置」對應：
 * 下 = B、右 = A、左 = Y、上 = X（和實機相同，不管手把上印的字母）。
 * SDL 不是執行緒安全的，所有呼叫都在模擬執行緒上。
 */
class GamepadInput {
    private var manager: ControllerManager? = null
    private var failed = false
    var connectedName: String? = null; private set

    private fun ensure(): ControllerManager? {
        if (manager != null || failed) return manager
        // macOS 上 SDL 必須在主執行緒初始化，在模擬執行緒上初始化會和 AppKit 互相卡住。
        // PC 版的 macOS 只用來開發測試（Mac 使用者請用 Swift 版），預設不啟用手把。
        if (app.pocketemu.pc.Platform.os == app.pocketemu.pc.Os.MAC && System.getenv("POCKETEMU_GAMEPAD") != "1") {
            failed = true
            return null
        }
        return try {
            ControllerManager().also { it.initSDLGamepad(); manager = it }
        } catch (t: Throwable) {
            failed = true
            log.warning("手把支援無法啟用：${t.message}")
            null
        }
    }

    /** 回傳目前手把按下的按鈕 bitmask 與左搖桿，沒有手把時回傳 null */
    fun poll(): GamepadState? {
        val m = ensure() ?: return null
        return try {
            m.update()
            val s = m.getState(0)
            if (!s.isConnected) { connectedName = null; return null }
            connectedName = s.controllerType
            var b = 0
            fun on(v: Boolean, btn: RetroButton) { if (v) b = b or btn.mask }
            on(s.a, RetroButton.B); on(s.b, RetroButton.A); on(s.x, RetroButton.Y); on(s.y, RetroButton.X)
            on(s.lb, RetroButton.L); on(s.rb, RetroButton.R)
            on(s.leftTrigger > 0.5f, RetroButton.L2); on(s.rightTrigger > 0.5f, RetroButton.R2)
            on(s.start, RetroButton.START); on(s.back, RetroButton.SELECT)
            on(s.leftStickClick, RetroButton.L3); on(s.rightStickClick, RetroButton.R3)
            // 十字鍵 + 左搖桿都能控制方向
            on(s.dpadUp || s.leftStickY > 0.5f, RetroButton.UP)
            on(s.dpadDown || s.leftStickY < -0.5f, RetroButton.DOWN)
            on(s.dpadLeft || s.leftStickX < -0.5f, RetroButton.LEFT)
            on(s.dpadRight || s.leftStickX > 0.5f, RetroButton.RIGHT)
            GamepadState(b, (s.leftStickX * 32767).toInt().toShort(), (-s.leftStickY * 32767).toInt().toShort(), s.guide)
        } catch (t: Throwable) {
            null
        }
    }

    fun close() {
        runCatching { manager?.quitSDLGamepad() }
        manager = null
    }
}

data class GamepadState(val buttons: Int, val analogX: Short, val analogY: Short, val guide: Boolean)
