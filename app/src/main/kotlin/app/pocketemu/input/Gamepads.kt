package app.pocketemu.input

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import app.pocketemu.core.input.InputRouter
import app.pocketemu.core.input.PadAction
import app.pocketemu.settings.AppSettings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs

data class GamepadInfo(val id: Int, val name: String, val descriptor: String)

object Gamepads {
    fun isGamepad(d: InputDevice?): Boolean =
        d != null && !d.isVirtual && (d.supportsSource(InputDevice.SOURCE_GAMEPAD) || d.supportsSource(InputDevice.SOURCE_JOYSTICK))

    fun list(): List<GamepadInfo> = InputDevice.getDeviceIds().toList().mapNotNull(InputDevice::getDevice)
        .filter(::isGamepad).map { GamepadInfo(it.id, it.name, it.descriptor) }

    /** 手把接上 / 斷線時更新 */
    fun watch(context: Context): Flow<List<GamepadInfo>> = callbackFlow {
        val im = context.getSystemService(InputManager::class.java)
        val l = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) { trySend(list()) }
            override fun onInputDeviceRemoved(id: Int) { trySend(list()) }
            override fun onInputDeviceChanged(id: Int) { trySend(list()) }
        }
        im.registerInputDeviceListener(l, Handler(Looper.getMainLooper()))
        trySend(list())
        awaitClose { im.unregisterInputDeviceListener(l) }
    }.distinctUntilChanged()

    fun leftTrigger(e: MotionEvent) = maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE))
    fun rightTrigger(e: MotionEvent) = maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS))
}

/** 設定畫面「按下要使用的按鍵」。由 MainActivity 在事件分派前呼叫 */
object KeyCapture {
    var listener: ((device: InputDevice, keyCode: Int) -> Unit)? = null
    private var swallowUp: Int? = null

    fun onKey(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_UP && e.keyCode == swallowUp) { swallowUp = null; return true }
        val l = listener ?: return false
        if (!Gamepads.isGamepad(e.device) || e.keyCode == KeyEvent.KEYCODE_BACK) return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) { swallowUp = e.keyCode; l(e.device, e.keyCode) }
        return true
    }

    fun onMotion(e: MotionEvent): Boolean {
        val l = listener ?: return false
        if (!Gamepads.isGamepad(e.device)) return false
        val key = when {
            Gamepads.leftTrigger(e) > 0.6f -> KeyEvent.KEYCODE_BUTTON_L2
            Gamepads.rightTrigger(e) > 0.6f -> KeyEvent.KEYCODE_BUTTON_R2
            e.getAxisValue(MotionEvent.AXIS_HAT_X) < -0.5f -> KeyEvent.KEYCODE_DPAD_LEFT
            e.getAxisValue(MotionEvent.AXIS_HAT_X) > 0.5f -> KeyEvent.KEYCODE_DPAD_RIGHT
            e.getAxisValue(MotionEvent.AXIS_HAT_Y) < -0.5f -> KeyEvent.KEYCODE_DPAD_UP
            e.getAxisValue(MotionEvent.AXIS_HAT_Y) > 0.5f -> KeyEvent.KEYCODE_DPAD_DOWN
            else -> return true
        }
        l(e.device, key)
        return true
    }
}

/**
 * 遊戲中的實體手把。每支手把依自己的對應表轉換；所有手把都控制 1P
 * （支援的主機在單機上都是單人操作，外接手把不該變成沒有作用的 2P）。
 */
class GameGamepadInput(
    private val settings: AppSettings,
    /** 主機有類比搖桿（3DS）時直接送類比值，否則左搖桿可當十字鍵 */
    private val hasAnalog: Boolean,
    private val onAction: (PadAction, Boolean) -> Unit,
    private val onStick: (left: Boolean, x: Float, y: Float) -> Unit,
) {
    private val routers = HashMap<Int, InputRouter>()

    private fun router(d: InputDevice) = routers.getOrPut(d.id) { InputRouter(settings.mapping(d.descriptor), onAction) }

    fun onKey(e: KeyEvent): Boolean {
        val d = e.device ?: return false
        if (!Gamepads.isGamepad(d)) return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount > 0) return router(d).mapping.actionFor(e.keyCode) != null
        return router(d).key(d.id, e.keyCode, e.action == KeyEvent.ACTION_DOWN)
    }

    fun onMotion(e: MotionEvent): Boolean {
        val d = e.device ?: return false
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || !Gamepads.isGamepad(d)) return false
        val r = router(d)
        r.trigger(d.id, KeyEvent.KEYCODE_BUTTON_L2, Gamepads.leftTrigger(e))
        r.trigger(d.id, KeyEvent.KEYCODE_BUTTON_R2, Gamepads.rightTrigger(e))
        r.direction(d.id, "h", e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getAxisValue(MotionEvent.AXIS_HAT_Y))
        val x = dead(e.getAxisValue(MotionEvent.AXIS_X)); val y = dead(e.getAxisValue(MotionEvent.AXIS_Y))
        if (hasAnalog) {
            onStick(true, x, y)
            onStick(false, dead(e.getAxisValue(MotionEvent.AXIS_Z)), dead(e.getAxisValue(MotionEvent.AXIS_RZ)))
        } else if (settings.stickAsDpad.value) r.direction(d.id, "s", x, y)
        return true
    }

    /** 開選單、切到背景時呼叫，避免按鍵卡住 */
    fun releaseAll() {
        routers.values.forEach { it.releaseAll() }
        routers.clear() // 下次重新讀取對應表
        if (hasAnalog) { onStick(true, 0f, 0f); onStick(false, 0f, 0f) }
    }

    private fun dead(v: Float) = if (abs(v) < 0.12f) 0f else v
}
