package app.pocketemu.game

import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketemu.core.model.GameSystem
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 手把事件：按鍵（Android KEYCODE_BUTTON_*，LibretroDroid 會對應到 libretro joypad）與類比搖桿 */
interface PadInput {
    fun key(keyCode: Int, pressed: Boolean)
    fun analog(x: Float, y: Float)
}

data class PadLayout(
    val hasXY: Boolean,
    val hasLR: Boolean,
    val hasZLZR: Boolean,
    val hasAnalog: Boolean,
) {
    companion object {
        fun forSystem(s: GameSystem) = when (s) {
            GameSystem.NES, GameSystem.GB, GameSystem.GBC -> PadLayout(hasXY = false, hasLR = false, hasZLZR = false, hasAnalog = false)
            GameSystem.GBA -> PadLayout(hasXY = false, hasLR = true, hasZLZR = false, hasAnalog = false)
            GameSystem.SNES, GameSystem.NDS -> PadLayout(hasXY = true, hasLR = true, hasZLZR = false, hasAnalog = false)
            // 外部模擬器不會用到這裡，但 when 必須完整
            GameSystem.N3DS, GameSystem.GC, GameSystem.WII, GameSystem.SWITCH -> PadLayout(hasXY = true, hasLR = true, hasZLZR = true, hasAnalog = true)
        }
    }
}

// 深色半透明底 + 白框：遊戲畫面是白色（例如 NDS 開機畫面）時也看得清楚
private val padFill = Color(0x66202020)
private val padPressed = Color(0xAA808080)
private val padStroke = Color(0xB0FFFFFF)

/**
 * 直向 / Flex 模式：放在遊戲畫面下方的控制區（[overlay] = false）。
 * 橫向 / 封面螢幕：疊在遊戲畫面上（[overlay] = true），Select/Start 移到角落，中間留給觸控螢幕。
 */
@Composable
fun VirtualGamepad(layout: PadLayout, input: PadInput, overlay: Boolean, onMenu: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(12.dp)) {
        // 肩鍵
        if (layout.hasLR) {
            Row(Modifier.align(Alignment.TopStart), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (layout.hasZLZR) PadButton("ZL", KeyEvent.KEYCODE_BUTTON_L2, input, Modifier.size(64.dp, 36.dp), RoundedCornerShape(10.dp))
                PadButton("L", KeyEvent.KEYCODE_BUTTON_L1, input, Modifier.size(80.dp, 36.dp), RoundedCornerShape(10.dp))
            }
            Row(Modifier.align(Alignment.TopEnd), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PadButton("R", KeyEvent.KEYCODE_BUTTON_R1, input, Modifier.size(80.dp, 36.dp), RoundedCornerShape(10.dp))
                if (layout.hasZLZR) PadButton("ZR", KeyEvent.KEYCODE_BUTTON_R2, input, Modifier.size(64.dp, 36.dp), RoundedCornerShape(10.dp))
            }
        }

        // 左側：類比搖桿（3DS）+ 方向鍵
        Column(Modifier.align(Alignment.CenterStart).padding(top = if (layout.hasLR) 40.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (layout.hasAnalog) AnalogStick(input, 110.dp)
            DPad(input, if (layout.hasAnalog) 120.dp else 150.dp)
        }

        // 右側：動作鍵
        Box(Modifier.align(Alignment.CenterEnd).padding(top = if (layout.hasLR) 40.dp else 0.dp).size(160.dp)) {
            val s = 58.dp
            if (layout.hasXY) {
                PadButton("X", KeyEvent.KEYCODE_BUTTON_X, input, Modifier.size(s).align(Alignment.TopCenter), CircleShape)
                PadButton("Y", KeyEvent.KEYCODE_BUTTON_Y, input, Modifier.size(s).align(Alignment.CenterStart), CircleShape)
                PadButton("A", KeyEvent.KEYCODE_BUTTON_A, input, Modifier.size(s).align(Alignment.CenterEnd), CircleShape)
                PadButton("B", KeyEvent.KEYCODE_BUTTON_B, input, Modifier.size(s).align(Alignment.BottomCenter), CircleShape)
            } else {
                PadButton("B", KeyEvent.KEYCODE_BUTTON_B, input, Modifier.size(64.dp).align(Alignment.BottomStart).offset(y = (-16).dp), CircleShape)
                PadButton("A", KeyEvent.KEYCODE_BUTTON_A, input, Modifier.size(64.dp).align(Alignment.TopEnd).offset(y = 16.dp), CircleShape)
            }
        }

        // Select / 選單 / Start：直向放下方中間；橫向放左右下角，避免擋住 NDS/3DS 下螢幕的觸控區
        val select = @Composable { PadButton("SELECT", KeyEvent.KEYCODE_BUTTON_SELECT, input, Modifier.size(72.dp, 30.dp), RoundedCornerShape(15.dp), 11) }
        val start = @Composable { PadButton("START", KeyEvent.KEYCODE_BUTTON_START, input, Modifier.size(72.dp, 30.dp), RoundedCornerShape(15.dp), 11) }
        val menu = @Composable {
            Box(
                Modifier.size(44.dp, 30.dp).clip(RoundedCornerShape(15.dp)).background(padFill).border(1.dp, padStroke, RoundedCornerShape(15.dp))
                    .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); onMenu() } },
                contentAlignment = Alignment.Center,
            ) { Text("☰", color = Color.White, fontSize = 16.sp) }
        }
        if (overlay) {
            Row(Modifier.align(Alignment.BottomStart), horizontalArrangement = Arrangement.spacedBy(12.dp)) { menu(); select() }
            Box(Modifier.align(Alignment.BottomEnd)) { start() }
        } else {
            Row(
                Modifier.align(Alignment.BottomCenter),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { select(); menu(); start() }
        }
    }
}

@Composable
private fun PadButton(label: String, keyCode: Int, input: PadInput, modifier: Modifier, shape: Shape, fontSize: Int = 18) {
    var pressed by remember { mutableStateOf(false) }
    val view = LocalView.current
    Box(
        modifier.clip(shape).background(if (pressed) padPressed else padFill).border(1.dp, padStroke, shape)
            .pointerInput(keyCode) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    input.key(keyCode, true)
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    do {
                        val event = awaitPointerEvent()
                    } while (event.changes.any { it.pressed })
                    pressed = false
                    input.key(keyCode, false)
                }
            },
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Color.White, fontSize = fontSize.sp) }
}

/** 單一元件的十字鍵：依觸控點相對中心的角度決定方向，支援斜角與滑動切換 */
@Composable
private fun DPad(input: PadInput, size: Dp) {
    var active by remember { mutableStateOf(emptySet<Int>()) }
    val view = LocalView.current
    Box(
        Modifier.size(size).pointerInput(Unit) {
            fun dirs(p: Offset): Set<Int> {
                val cx = this.size.width / 2f; val cy = this.size.height / 2f
                val dx = (p.x - cx) / cx; val dy = (p.y - cy) / cy
                if (hypot(dx, dy) < 0.25f) return emptySet()
                val out = mutableSetOf<Int>()
                // 斜角區：兩軸都超過 0.4 倍主軸時同時按下
                val major = maxOf(abs(dx), abs(dy))
                if (abs(dx) >= major * 0.4f) out += if (dx < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                if (abs(dy) >= major * 0.4f) out += if (dy < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
                return out
            }
            fun update(next: Set<Int>) {
                (active - next).forEach { input.key(it, false) }
                (next - active).forEach { input.key(it, true) }
                if (next.isNotEmpty() && next != active) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                active = next
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                update(dirs(down.position))
                while (true) {
                    val e = awaitPointerEvent()
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) break
                    update(dirs(c.position))
                }
                update(emptySet())
            }
        },
    ) {
        val arm = size / 3
        val shape = RoundedCornerShape(8.dp)
        @Composable fun Arm(code: Int, align: Alignment, w: Dp, h: Dp, label: String) =
            Box(
                Modifier.align(align).size(w, h).clip(shape).background(if (code in active) padPressed else padFill).border(1.dp, padStroke, shape),
                contentAlignment = Alignment.Center,
            ) { Text(label, color = Color.White, fontSize = 14.sp) }
        Arm(KeyEvent.KEYCODE_DPAD_UP, Alignment.TopCenter, arm, arm * 1.15f, "▲")
        Arm(KeyEvent.KEYCODE_DPAD_DOWN, Alignment.BottomCenter, arm, arm * 1.15f, "▼")
        Arm(KeyEvent.KEYCODE_DPAD_LEFT, Alignment.CenterStart, arm * 1.15f, arm, "◀")
        Arm(KeyEvent.KEYCODE_DPAD_RIGHT, Alignment.CenterEnd, arm * 1.15f, arm, "▶")
    }
}

/** 3DS 類比搖桿（Circle Pad） */
@Composable
private fun AnalogStick(input: PadInput, size: Dp) {
    var knob by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.size(size).clip(CircleShape).background(padFill).border(1.dp, padStroke, CircleShape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val r = this.size.width / 2f
                    fun move(p: Offset) {
                        var dx = (p.x - r) / r; var dy = (p.y - r) / r
                        val len = hypot(dx, dy)
                        if (len > 1f) { dx /= len; dy /= len }
                        knob = Offset(dx, dy)
                        input.analog(dx, dy)
                    }
                    move(down.position)
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        move(c.position)
                    }
                    knob = Offset.Zero
                    input.analog(0f, 0f)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val travel = size / 2 - 22.dp
        Box(
            Modifier.offset { IntOffset((knob.x * travel.toPx()).roundToInt(), (knob.y * travel.toPx()).roundToInt()) }
                .size(44.dp).clip(CircleShape).background(padPressed),
        )
    }
}
