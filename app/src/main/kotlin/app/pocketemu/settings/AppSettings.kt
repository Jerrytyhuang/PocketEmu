package app.pocketemu.settings

import android.content.Context
import android.content.SharedPreferences
import app.pocketemu.core.input.GamepadMapping
import app.pocketemu.device.Handheld
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class TouchPadMode(val label: String) { AUTO("自動（有實體按鍵時隱藏）"), ALWAYS("永遠顯示"), NEVER("永遠隱藏") }

/** 內建 Dolphin 的 Wii 控制器（dolphin_wiimote_default_device 的值） */
enum class WiiController(val label: String, val value: String) {
    NUNCHUK("Wii 遙控器 + 雙節棍", "nunchuk"), SIDEWAYS("橫拿 Wii 遙控器", "sideways"),
    UPRIGHT("直拿 Wii 遙控器", "upright"), CLASSIC("傳統控制器", "classic")
}

/** App 設定（SharedPreferences）。按鍵對應以手把的 descriptor 為鍵，每支手把各自記住 */
class AppSettings private constructor(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _touchPad = MutableStateFlow(
        runCatching { TouchPadMode.valueOf(prefs.getString("touch_pad", null)!!) }.getOrDefault(TouchPadMode.AUTO))
    val touchPad: StateFlow<TouchPadMode> = _touchPad
    private val _focusMode = MutableStateFlow(prefs.getBoolean("focus_mode", false))
    val focusMode: StateFlow<Boolean> = _focusMode
    private val _secondScreen = MutableStateFlow(prefs.getBoolean("second_screen", Handheld.isDualScreenHandheld))
    val secondScreen: StateFlow<Boolean> = _secondScreen
    private val _stickAsDpad = MutableStateFlow(prefs.getBoolean("stick_as_dpad", true))
    val stickAsDpad: StateFlow<Boolean> = _stickAsDpad
    private val _onlineCovers = MutableStateFlow(prefs.getBoolean("online_covers", true))
    val onlineCovers: StateFlow<Boolean> = _onlineCovers

    private val _dolphinScale = MutableStateFlow(prefs.getInt("dolphin_scale", 2))
    /** GameCube / Wii 內部解析度倍率（1 = 640×528） */
    val dolphinScale: StateFlow<Int> = _dolphinScale
    private val _wiiController = MutableStateFlow(
        runCatching { WiiController.valueOf(prefs.getString("wii_controller", null)!!) }.getOrDefault(WiiController.NUNCHUK))
    val wiiController: StateFlow<WiiController> = _wiiController

    fun setDolphinScale(v: Int) { prefs.edit().putInt("dolphin_scale", v).apply(); _dolphinScale.value = v }
    fun setWiiController(v: WiiController) { prefs.edit().putString("wii_controller", v.name).apply(); _wiiController.value = v }
    fun setTouchPad(v: TouchPadMode) { prefs.edit().putString("touch_pad", v.name).apply(); _touchPad.value = v }
    fun setFocusMode(v: Boolean) = put("focus_mode", v, _focusMode)
    fun setSecondScreen(v: Boolean) = put("second_screen", v, _secondScreen)
    fun setStickAsDpad(v: Boolean) = put("stick_as_dpad", v, _stickAsDpad)
    fun setOnlineCovers(v: Boolean) = put("online_covers", v, _onlineCovers)

    fun mapping(descriptor: String): GamepadMapping =
        prefs.getString("pad:$descriptor", null)?.let(GamepadMapping::decode) ?: GamepadMapping.BY_POSITION

    fun setMapping(descriptor: String, m: GamepadMapping) = prefs.edit().putString("pad:$descriptor", m.encode()).apply()

    /** 專注模式開啟勿擾前的狀態；非 null 代表上次沒有正常還原（例如閃退） */
    var savedInterruptionFilter: Int?
        get() = prefs.getInt("dnd_before", -1).takeIf { it >= 0 }
        set(v) { prefs.edit().apply { if (v == null) remove("dnd_before") else putInt("dnd_before", v) }.commit() }

    private fun put(key: String, v: Boolean, flow: MutableStateFlow<Boolean>) {
        prefs.edit().putBoolean(key, v).apply(); flow.value = v
    }

    companion object {
        @Volatile private var instance: AppSettings? = null
        fun get(context: Context): AppSettings =
            instance ?: synchronized(this) { instance ?: AppSettings(context.applicationContext).also { instance = it } }
    }
}
