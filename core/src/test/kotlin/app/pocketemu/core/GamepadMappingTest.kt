package app.pocketemu.core

import app.pocketemu.core.input.*
import kotlin.test.*

class GamepadMappingTest {
    private val log = mutableListOf<Pair<PadAction, Boolean>>()
    private val router = InputRouter(GamepadMapping.BY_POSITION) { a, d -> log += a to d }

    @Test fun positionAndLabelPresets() {
        assertEquals(PadAction.B, GamepadMapping.BY_POSITION.actionFor(96))
        assertEquals(PadAction.A, GamepadMapping.BY_LABEL.actionFor(96))
    }

    @Test fun assignReplacesBothSides() {
        val m = GamepadMapping.BY_POSITION.assign(PadAction.FAST_FORWARD, 107)
        assertEquals(PadAction.FAST_FORWARD, m.actionFor(107)); assertTrue(m.keysFor(PadAction.R3).isEmpty())
        assertEquals(listOf(188), m.assign(PadAction.FAST_FORWARD, 188).keysFor(PadAction.FAST_FORWARD))
        assertEquals(m, GamepadMapping.decode(m.encode()))
        assertNull(GamepadMapping.decode("壞掉的資料"))
    }

    @Test fun keyAndAnalogTriggerTogetherEmitOnce() {
        // AYN Thor 的 L2 會同時送出 BUTTON_L2 與 AXIS_BRAKE
        router.trigger(1, 104, 0.6f); router.key(1, 104, true)
        router.key(1, 104, false); router.trigger(1, 104, 0.4f)
        assertEquals(listOf(PadAction.ZL to true), log)
        router.trigger(1, 104, 0.1f)
        assertEquals(listOf(PadAction.ZL to true, PadAction.ZL to false), log)
    }

    @Test fun hatAndStickShareDirections() {
        router.direction(1, "h", -1f, 0f); router.direction(1, "s", -1f, 0f); router.direction(1, "h", 0f, 0f)
        assertEquals(listOf(PadAction.LEFT to true), log)
        router.releaseAll()
        assertEquals(PadAction.LEFT to false, log.last())
        assertFalse(router.key(1, 999, true))
    }
}
