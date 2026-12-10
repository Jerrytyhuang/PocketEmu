package app.pocketemu.pc.libretro

import app.pocketemu.core.model.GameSystem

/** 各主機的核心選項（遊戲與 --smoke 自我測試共用，確保測到的就是實際使用的設定） */
object CoreOptions {
    fun forSystem(system: GameSystem, ndsLayout: String = "top-bottom"): Map<String, String> = when (system) {
        GameSystem.NDS -> mapOf(
            "melonds_touch_mode" to "touch",
            // JIT 的 fastmem 需要 melonDS 自己的例外處理程式，但它和 JVM 衝突而被 NativeGuards 停用，
            // 所以 PC 版一律使用直譯器（見 NativeGuards）
            "melonds_jit_enable" to "disabled",
            "melonds_threaded_renderer" to "enabled",
            "melonds_render_mode" to "software",
            "melonds_screen_layout1" to ndsLayout,
            "melonds_number_of_screen_layouts" to "1",
            "melonds_show_current_layout" to "disabled",
            "melonds_mic_input" to "silence",
            "melonds_show_cursor" to "timeout",
        )
        GameSystem.GB, GameSystem.GBC, GameSystem.GBA -> mapOf("mgba_skip_bios" to "ON", "mgba_sgb_borders" to "OFF")
        GameSystem.N3DS -> emptyMap()
    }
}
