package app.pocketemu.core.input

/** 按鍵可以觸發的動作。[retroKey] 是送給核心的按鍵（Android KEYCODE_*）；null 表示由 App 自己處理 */
enum class PadAction(val label: String, val retroKey: Int?) {
    A("A", 96), B("B", 97), X("X", 99), Y("Y", 100),
    L("L", 102), R("R", 103), ZL("ZL", 104), ZR("ZR", 105),
    START("Start", 108), SELECT("Select", 109),
    UP("上", 19), DOWN("下", 20), LEFT("左", 21), RIGHT("右", 22),
    L3("L3", 106), R3("R3", 107),
    MENU("遊戲選單", null),
    FAST_FORWARD("快轉（切換）", null),
    QUICK_SAVE("快速存檔", null),
    QUICK_LOAD("快速讀檔", null),
    FOCUS("專注模式（切換）", null);

    val isGameButton: Boolean get() = retroKey != null
}

/** 實體按鍵 → 動作。鍵值是 Android KeyEvent 的 KEYCODE_* */
data class GamepadMapping(val bindings: Map<Int, PadAction>) {

    fun actionFor(keyCode: Int): PadAction? = bindings[keyCode]
    fun keysFor(action: PadAction): List<Int> = bindings.filterValues { it == action }.keys.sorted()

    /** 把 [keyCode] 指定給 [action]：一個動作只對應一顆鍵，原本占用的對應會被取代 */
    fun assign(action: PadAction, keyCode: Int): GamepadMapping =
        GamepadMapping(bindings.filter { (k, a) -> a != action && k != keyCode } + (keyCode to action))

    fun clear(action: PadAction): GamepadMapping = GamepadMapping(bindings.filterValues { it != action })

    fun encode(): String = bindings.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value.name}" }

    companion object {
        private const val SOUTH = 96; private const val EAST = 97; private const val WEST = 99; private const val NORTH = 100

        private val common = mapOf(
            102 to PadAction.L, 103 to PadAction.R, 104 to PadAction.ZL, 105 to PadAction.ZR,
            106 to PadAction.L3, 107 to PadAction.R3, 108 to PadAction.START, 109 to PadAction.SELECT,
            19 to PadAction.UP, 20 to PadAction.DOWN, 21 to PadAction.LEFT, 22 to PadAction.RIGHT,
            110 to PadAction.MENU,
        )

        /** 依位置（任天堂排列）：右邊那顆是 A、下面那顆是 B，不管手把上印什麼字 */
        val BY_POSITION = GamepadMapping(common + mapOf(SOUTH to PadAction.B, EAST to PadAction.A, WEST to PadAction.Y, NORTH to PadAction.X))

        /** 依標示：手把回報 A 就是 A */
        val BY_LABEL = GamepadMapping(common + mapOf(SOUTH to PadAction.A, EAST to PadAction.B, WEST to PadAction.X, NORTH to PadAction.Y))

        fun decode(s: String): GamepadMapping? = runCatching {
            GamepadMapping(s.split(',').filter { it.isNotBlank() }.associate {
                val (k, a) = it.split('=')
                k.toInt() to PadAction.valueOf(a)
            })
        }.getOrNull()
    }
}

/**
 * 把實體按鍵事件轉成動作。同一個動作可能同時由多個來源觸發
 * （例如 L2 同時送出按鍵與類比扳機、方向鍵同時有 HAT 與搖桿），
 * 全部放開才算放開，避免按鍵閃動或卡住。
 */
class InputRouter(var mapping: GamepadMapping, private val emit: (PadAction, Boolean) -> Unit) {
    private val held = HashMap<PadAction, MutableSet<String>>()

    /** @return 這顆鍵有對應，事件已處理 */
    fun key(device: Int, keyCode: Int, down: Boolean): Boolean {
        val action = mapping.actionFor(keyCode) ?: return false
        set(action, "k$device:$keyCode", down)
        return true
    }

    /** 類比扳機當成 [keyCode] 按鍵；0.35～0.5 之間維持原狀，避免在臨界值抖動 */
    fun trigger(device: Int, keyCode: Int, value: Float) {
        val action = mapping.actionFor(keyCode) ?: return
        val src = "t$device:$keyCode"
        val wasDown = held[action]?.contains(src) == true
        set(action, src, if (wasDown) value > 0.35f else value > 0.5f)
    }

    /** HAT 或搖桿當方向鍵。方向也會經過按鍵對應 */
    fun direction(device: Int, source: String, x: Float, y: Float, threshold: Float = 0.5f) {
        dir(device, source, 21, x < -threshold); dir(device, source, 22, x > threshold)
        dir(device, source, 19, y < -threshold); dir(device, source, 20, y > threshold)
    }

    private fun dir(device: Int, source: String, keyCode: Int, down: Boolean) {
        mapping.actionFor(keyCode)?.let { set(it, "$source$device:$keyCode", down) }
    }

    private fun set(action: PadAction, source: String, down: Boolean) {
        val s = held.getOrPut(action) { mutableSetOf() }
        val before = s.isNotEmpty()
        if (down) s += source else s -= source
        val after = s.isNotEmpty()
        if (before != after) emit(action, after)
    }

    /** 開選單、手把斷線、切到背景時全部放開 */
    fun releaseAll() {
        val active = held.filterValues { it.isNotEmpty() }.keys.toList()
        held.clear()
        active.forEach { emit(it, false) }
    }
}
