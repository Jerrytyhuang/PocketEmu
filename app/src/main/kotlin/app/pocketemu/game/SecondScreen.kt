package app.pocketemu.game

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.pocketemu.core.layout.CropRect
import app.pocketemu.core.layout.DualScreenSplit
import app.pocketemu.device.Handheld
import com.swordfish.libretrodroid.GLRetroView
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/**
 * 雙螢幕掌機的下螢幕：
 *  - NDS / 3DS：顯示遊戲的下畫面，觸控直接對應
 *  - 其他主機：快速操作面板（專注模式時全黑）
 */
class SecondScreen(
    private val activity: GameActivity,
    private val view: GLRetroView,
    private val split: DualScreenSplit?,
) : DefaultLifecycleObserver {
    private var presentation: Presentation? = null
    private val dm = activity.getSystemService(DisplayManager::class.java)
    private var started = false
    /** 測試用：目前顯示遊戲下畫面的 SurfaceView */
    internal var gameSurface: SurfaceView? = null; private set
    internal val isShowing get() = presentation?.isShowing == true
    internal val decor get() = presentation?.window?.decorView

    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = show()
        override fun onDisplayChanged(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) { if (presentation?.display?.displayId == id) hide() }
    }

    override fun onStart(owner: LifecycleOwner) {
        started = true
        dm.registerDisplayListener(displays, Handler(Looper.getMainLooper()))
        show()
    }

    override fun onStop(owner: LifecycleOwner) {
        started = false
        dm.unregisterDisplayListener(displays)
        hide()
    }

    private fun show() {
        if (!started || presentation != null) return
        val current = activity.window.decorView.display?.displayId ?: Display.DEFAULT_DISPLAY
        val display = Handheld.secondDisplay(activity, current) ?: return
        val p = if (split != null) GameScreenPresentation(display, split) else PanelPresentation(display)
        runCatching { p.show() }
            .onSuccess { presentation = p; Log.i("PocketEmu", "第二螢幕：${display.name} ${if (split != null) "遊戲下畫面" else "操作面板"}") }
            .onFailure { Log.w("PocketEmu", "第二螢幕無法使用", it) }
    }

    private fun hide() {
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
        gameSurface = null
    }

    private fun CropRect.toRectF() = RectF(x, y, x + width, y + height)

    private abstract inner class Base(display: Display) :
        Presentation(activity, display, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setCancelable(false)
            // 不取得焦點：碰了下螢幕之後，實體按鍵仍要送到上螢幕的遊戲
            window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        // 萬一系統仍把按鍵送到這裡，轉交給遊戲
        override fun dispatchKeyEvent(event: KeyEvent) = activity.dispatchKeyEvent(event)
        override fun dispatchGenericMotionEvent(ev: MotionEvent) = activity.dispatchGenericMotionEvent(ev)
    }

    private inner class GameScreenPresentation(display: Display, private val split: DualScreenSplit) : Base(display) {
        @SuppressLint("ClickableViewAccessibility")
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val sv = SurfaceView(context)
            sv.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) = Unit
                override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) =
                    view.attachSecondaryScreen(h.surface, w, hgt, split.main.toRectF(), split.second.toRectF())
                override fun surfaceDestroyed(h: SurfaceHolder) = view.detachSecondaryScreen()
            })
            sv.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> view.sendSecondaryTouch(e.x / v.width, e.y / v.height, true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.sendSecondaryTouch(0f, 0f, false)
                }
                true
            }
            gameSurface = sv
            setContentView(sv)
        }
    }

    private inner class PanelPresentation(display: Display) : Base(display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val v = ComposeView(context)
            window!!.decorView.apply {
                setViewTreeLifecycleOwner(activity)
                setViewTreeSavedStateRegistryOwner(activity)
            }
            setContentView(v)
            v.setContent { MaterialTheme(colorScheme = darkColorScheme()) { CompanionPanel(activity) } }
        }
    }
}

@Composable
private fun CompanionPanel(activity: GameActivity) {
    val focus = activity.focusMode
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(focus) { revealed = false }
    if (focus && !revealed && !activity.isWii) {
        // 專注模式：全黑（OLED 等於關閉），點一下才暫時顯示
        Box(Modifier.fillMaxSize().background(Color.Black)
            .clickable(remember { MutableInteractionSource() }, indication = null) { revealed = true })
        return
    }
    if (focus) LaunchedEffect(Unit) { delay(6000); revealed = false }

    var now by remember { mutableStateOf("") }
    var battery by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        val bm = activity.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        while (true) {
            now = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
            battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            delay(10_000)
        }
    }
    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(activity.gameTitle, style = MaterialTheme.typography.titleLarge, maxLines = 2, modifier = Modifier.weight(1f))
                Text("$now　$battery%", style = MaterialTheme.typography.titleMedium, color = Color.LightGray)
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (activity.isWii) Box(
                    Modifier.fillMaxSize().background(Color(0xFF202020), MaterialTheme.shapes.medium).pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent().changes.firstOrNull { it.pressed }?.let {
                                activity.setWiiPointer(it.position.x / size.width, it.position.y / size.height); it.consume()
                            }
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) { Text("在這裡滑動 = Wii 遙控器指標", color = Color.Gray) }
                else activity.cover?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxHeight()) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PanelButton("選單") { if (activity.isMenuOpen) activity.closeMenu() else activity.openMenu() }
                PanelButton("快速存檔") { activity.quickSave() }
                PanelButton("快速讀檔") { activity.quickLoad() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PanelButton("速度 ${activity.speed}x", activity.speed > 1) { activity.setGameSpeed(when (activity.speed) { 1 -> 2; 2 -> 4; else -> 1 }) }
                PanelButton("專注模式", focus) { activity.toggleFocusMode() }
            }
        }
    }
}

@Composable
private fun RowScope.PanelButton(label: String, active: Boolean = false, onClick: () -> Unit) {
    val colors = if (active) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()
    Button(onClick, Modifier.weight(1f).height(64.dp), colors = colors, shape = MaterialTheme.shapes.medium, contentPadding = PaddingValues(4.dp)) {
        Text(label, textAlign = TextAlign.Center)
    }
}
