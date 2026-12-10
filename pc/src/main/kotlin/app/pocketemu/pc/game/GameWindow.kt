package app.pocketemu.pc.game

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import app.pocketemu.core.model.GameSystem
import app.pocketemu.pc.Os
import app.pocketemu.pc.Platform
import app.pocketemu.pc.app.AppModel
import app.pocketemu.pc.libretro.VideoFrame
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import java.awt.event.KeyEvent
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import kotlin.math.floor
import kotlin.math.min

/** 畫面在視窗中實際繪製的位置（滑鼠座標換算成 NDS 觸控用） */
private data class DisplayRect(val left: Float, val top: Float, val width: Float, val height: Float)

@Composable
fun GameWindow(model: AppModel, session: GameSession, onClose: () -> Unit) {
    val initial = if (session.identity.system == GameSystem.NDS) DpSize(512.dp, 820.dp) else DpSize(720.dp, 560.dp)
    val state = rememberWindowState(size = initial)
    var dialog by remember { mutableStateOf<String?>(null) }

    Window(
        onCloseRequest = onClose,
        title = "${session.romFile.nameWithoutExtension} — PocketEmu",
        state = state,
        onPreviewKeyEvent = { e -> handleKey(session, e) },
    ) {
        DisposableFocus(session)
        GameMenus(model, session, onClose) { dialog = it }
        GameDisplay(model, session)

        when (dialog) {
            "states" -> StatesDialog(session) { dialog = null }
            "cheats" -> CheatsDialog(session) { dialog = null }
            "memory" -> MemorySearchDialog(session) { dialog = null }
        }
    }
}

/** 視窗失去焦點時放開所有按鍵，避免卡鍵 */
@Composable
private fun FrameWindowScope.DisposableFocus(session: GameSession) {
    androidx.compose.runtime.DisposableEffect(window) {
        val l = object : WindowFocusListener {
            override fun windowGainedFocus(e: WindowEvent?) {}
            override fun windowLostFocus(e: WindowEvent?) {
                session.keyboardButtons = 0
                session.fastForward = false
            }
        }
        window.addWindowFocusListener(l)
        onDispose { window.removeWindowFocusListener(l) }
    }
}

private fun handleKey(session: GameSession, e: androidx.compose.ui.input.key.KeyEvent): Boolean {
    val awt = e.awtEventOrNull ?: return false
    if (awt.isControlDown || awt.isMetaDown || awt.isAltDown) return false // 交給選單快捷鍵
    val down = e.type == KeyEventType.KeyDown
    if (awt.keyCode == KeyEvent.VK_TAB) { session.fastForward = down; return true }
    val b = KeyMap.buttonFor(awt.keyCode, awt.keyLocation) ?: return false
    session.keyboardButtons = if (down) session.keyboardButtons or b.mask else session.keyboardButtons and b.mask.inv()
    return true
}

@Composable
private fun FrameWindowScope.GameMenus(model: AppModel, s: GameSession, onClose: () -> Unit, open: (String) -> Unit) {
    val mac = Platform.os == Os.MAC
    fun cmd(key: Key, shift: Boolean = false) = KeyShortcut(key, ctrl = !mac, meta = mac, shift = shift)
    val fKeys = listOf(Key.F1, Key.F2, Key.F3, Key.F4, Key.F5, Key.F6, Key.F7, Key.F8, Key.F9)

    MenuBar {
        Menu("遊戲") {
            Item(if (s.paused) "繼續" else "暫停", shortcut = cmd(Key.P), onClick = { s.togglePause() })
            Item("重新開始", shortcut = cmd(Key.R), onClick = { s.reset() })
            Separator()
            Item("截圖", shortcut = KeyShortcut(Key.F12), onClick = { s.screenshot() })
            Separator()
            Item("關閉遊戲", shortcut = cmd(Key.W), onClick = onClose)
        }
        Menu("即時存檔") {
            Item("即時存檔管理…", onClick = { open("states") })
            Separator()
            Menu("存到…") {
                for (i in 1..9) Item("槽 $i", shortcut = KeyShortcut(fKeys[i - 1], shift = true), onClick = { s.saveState(i) })
            }
            Menu("讀取…") {
                Item("自動快照（槽 0）", onClick = { s.loadState(0) })
                for (i in 1..9) Item("槽 $i", shortcut = KeyShortcut(fKeys[i - 1]), onClick = { s.loadState(i) })
            }
        }
        Menu("畫面") {
            CheckboxItem("整數倍縮放", model.integerScaling, onCheckedChange = model::changeIntegerScaling)
            CheckboxItem("平滑濾鏡", model.smoothing, onCheckedChange = model::changeSmoothing)
            if (s.identity.system == GameSystem.NDS) {
                Separator()
                Menu("NDS 版面") {
                    for (l in NdsLayout.entries) RadioButtonItem(l.label, s.ndsLayout == l, onClick = { s.changeNdsLayout(l) })
                }
            }
            if (s.identity.system == GameSystem.N3DS) {
                Separator()
                Menu("3DS 版面") {
                    for (l in N3dsLayout.entries) RadioButtonItem(l.label, s.n3dsLayout == l, onClick = { s.changeN3dsLayout(l) })
                }
            }
        }
        Menu("金手指") {
            Item("金手指…", onClick = { open("cheats") })
            Item("記憶體搜尋…", onClick = { open("memory") })
        }
    }
}

@Composable
private fun GameDisplay(model: AppModel, s: GameSession) {
    var image by remember { mutableStateOf<Image?>(null) }
    // 繪製時記下位置給滑鼠換算用（不是 Compose 狀態，避免繪製中寫入狀態）
    val rectRef = remember { java.util.concurrent.atomic.AtomicReference(DisplayRect(0f, 0f, 1f, 1f)) }

    // 每次螢幕刷新時取最新的一幀
    LaunchedEffect(s) {
        var seen = -1L
        while (true) {
            withFrameNanos { }
            val seq = s.frameSeq
            if (seq != seen) {
                seen = seq
                s.latestFrame.get()?.let { f -> image?.close(); image = f.toSkiaImage() }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(s) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        if (s.identity.system != GameSystem.NDS && s.identity.system != GameSystem.N3DS) continue
                        val p = ev.changes.firstOrNull() ?: continue
                        val pressed = ev.buttons.isPrimaryPressed
                        when (ev.type) {
                            PointerEventType.Press, PointerEventType.Move, PointerEventType.Release -> pointer(s, rectRef.get(), p.position, pressed)
                            PointerEventType.Exit -> pointer(s, rectRef.get(), p.position, false)
                            else -> {}
                        }
                    }
                }
            },
        ) {
            val img = image ?: return@Canvas
            val aspect = s.aspectRatio.takeIf { it > 0f } ?: (img.width.toFloat() / img.height)
            var w = size.width; var h = w / aspect
            if (h > size.height) { h = size.height; w = h * aspect }
            if (model.integerScaling) {
                val k = floor(min(size.width / img.width, size.height / img.height)).coerceAtLeast(1f)
                // 以核心寬高比為準：寬度依整數倍，高度跟著寬高比
                w = img.width * k; h = w / aspect
                if (h > size.height) { h = img.height * k; w = h * aspect }
            }
            val left = (size.width - w) / 2; val top = (size.height - h) / 2
            rectRef.set(DisplayRect(left, top, w, h))
            val sampling = if (model.smoothing) FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE) else FilterMipmap(FilterMode.NEAREST, MipmapMode.NONE)
            drawIntoCanvas { c ->
                c.nativeCanvas.drawImageRect(
                    img, Rect.makeWH(img.width.toFloat(), img.height.toFloat()),
                    Rect.makeXYWH(left, top, w, h), sampling, null, true,
                )
            }
        }

        StatusOverlay(s)
    }
}

/** 滑鼠位置 → libretro 觸控座標（整個畫面 -32767..32767，melonDS DS / Azahar 依版面自己換算下螢幕） */
private fun pointer(s: GameSession, r: DisplayRect, pos: Offset, pressed: Boolean) {
    val nx = ((pos.x - r.left) / r.width).coerceIn(0f, 1f)
    val ny = ((pos.y - r.top) / r.height).coerceIn(0f, 1f)
    val inside = pos.x >= r.left && pos.x <= r.left + r.width && pos.y >= r.top && pos.y <= r.top + r.height
    s.inputPointer((nx * 65534 - 32767).toInt().toShort(), (ny * 65534 - 32767).toInt().toShort(), pressed && inside)
}

@Composable
private fun StatusOverlay(s: GameSession) {
    Box(Modifier.fillMaxSize().padding(10.dp)) {
        val status = buildList {
            if (s.paused) add("⏸ 暫停")
            if (s.fastForward) add("⏩ 快轉")
        }.joinToString("  ")
        if (status.isNotEmpty()) Pill(status, Modifier.align(Alignment.TopStart))
        s.toast?.let { Pill(it, Modifier.align(Alignment.BottomCenter)) }
    }
}

@Composable
private fun Pill(text: String, modifier: Modifier) {
    Text(
        text, color = Color.White, fontSize = 13.sp,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xCC000000)).padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

private fun VideoFrame.toSkiaImage(): Image {
    val ct = when (format) { VideoFrame.Format.RGB565 -> ColorType.RGB_565; VideoFrame.Format.BGRA8888 -> ColorType.BGRA_8888 }
    return Image.makeRaster(ImageInfo(width, height, ct, ColorAlphaType.OPAQUE), bytes, rowBytes)
}
