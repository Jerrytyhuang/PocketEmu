package app.pocketemu.game

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import app.pocketemu.core.layout.GameLayoutCalculator
import app.pocketemu.core.layout.Hinge
import app.pocketemu.core.layout.PxRect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.pocketemu.AppScope
import app.pocketemu.core.input.PadAction
import app.pocketemu.core.layout.DualScreenSplit
import app.pocketemu.core.storage.StorageLayout
import app.pocketemu.device.Handheld
import app.pocketemu.input.GameGamepadInput
import app.pocketemu.input.Gamepads
import app.pocketemu.library.CoverRepository
import app.pocketemu.library.RomEntry
import app.pocketemu.settings.AppSettings
import app.pocketemu.settings.TouchPadMode
import android.view.MotionEvent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pocketemu.core.cheats.Cheat
import app.pocketemu.core.cheats.MemorySearch
import app.pocketemu.core.cheats.ValueWidth
import com.swordfish.libretrodroid.GLRetroView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 記憶體鎖定（每幀寫回） */
/** 主要記憶體與 Wii 的 MEM2（記憶體對映的第 2 項），順序與 MemoryRegion.defaultsFor 相同 */
val MEMORY_IDS = listOf(GLRetroView.MEMORY_SYSTEM_RAM, GLRetroView.MEMORY_MAP_BASE + 1)

data class MemoryLock(val memoryId: Int, val offset: Int, val address: Long, val width: ValueWidth, val value: Long)

class GameActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_ROM = "rom"
        fun intent(context: Context, rom: Uri): Intent =
            Intent(context, GameActivity::class.java).putExtra(EXTRA_ROM, rom.toString())
    }

    private sealed interface Phase {
        data class Loading(val message: String) : Phase
        data object Running : Phase
        data class Failed(val message: String) : Phase
    }

    private var phase by mutableStateOf<Phase>(Phase.Loading("準備中…"))
    /** 摺疊螢幕的摺痕（Galaxy Z Flip 半摺疊時用 Flex 模式版面） */
    private var hinge by mutableStateOf<Hinge?>(null)
    private var targetRefresh: Float? = null
    private var debugForceHalfOpened = false
    private val frameHint by lazy { FrameHint(applicationContext) }
    internal var retroView: GLRetroView? = null; private set
    internal lateinit var session: GameSession; private set

    // 遊戲內選單狀態（放在 Activity，關掉選單也保留）
    private var menuOpen by mutableStateOf(false)
    val isMenuOpen: Boolean get() = menuOpen
    private val settings by lazy { AppSettings.get(this) }
    var focusMode by mutableStateOf(false); private set
    var gameTitle by mutableStateOf(""); private set
    var cover by mutableStateOf<Bitmap?>(null); private set
    private var gamepad: GameGamepadInput? = null
    internal var secondScreen: SecondScreen? = null; private set
    private var hasGamepad by mutableStateOf(false)
    private var lastBack = 0L
    private var menuThumb by mutableStateOf<Bitmap?>(null)
    private var askResume by mutableStateOf(false)
    private var toast by mutableStateOf<String?>(null)
    var cheats by mutableStateOf<List<Cheat>>(emptyList())
    var memorySearch by mutableStateOf<MemorySearch?>(null)
    var memorySearchVersion by mutableIntStateOf(0)
    var locks by mutableStateOf<List<MemoryLock>>(emptyList())
    var speed by mutableIntStateOf(1)
    /** 即時存檔寫入完成後遞增，讓選單重新讀取清單 */
    var statesVersion by mutableIntStateOf(0)

    private val padInput = object : PadInput {
        override fun key(keyCode: Int, pressed: Boolean) {
            retroView?.sendKeyEvent(if (pressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, keyCode)
        }
        override fun analog(x: Float, y: Float) {
            retroView?.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, x, y)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val rom = intent.getStringExtra(EXTRA_ROM)?.toUri()
        if (rom == null) { finish(); return }
        session = GameSession(this, rom)

        onBackPressedDispatcher.addCallback(this) {
            when {
                phase is Phase.Running && menuOpen -> closeMenu()
                // 專注模式：避免誤觸返回鍵打斷遊戲（手把的「遊戲選單」鍵不受影響）
                phase is Phase.Running && focusMode && android.os.SystemClock.uptimeMillis() - lastBack > 2000 -> {
                    lastBack = android.os.SystemClock.uptimeMillis()
                    toast = "再按一次返回鍵開啟選單"
                }
                phase is Phase.Running -> openMenu()
                else -> finish()
            }
        }
        // 先註冊 → 對 ON_PAUSE 而言會在 GLRetroView 之後收到；serializeSRAM 直接走原生鎖，不受 GL 執行緒暫停影響
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onPause(owner: LifecycleOwner) {
                gamepad?.releaseAll()
                FocusMode.restore(this@GameActivity)
                retroView?.let(session::syncSaves)
            }
            override fun onResume(owner: LifecycleOwner) { if (focusMode) FocusMode.enter(this@GameActivity) }
        })

        // 測試用：部分模擬器映像不會回報半摺疊狀態；只有 debug 版接受這個開關
        debugForceHalfOpened = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            intent.getBooleanExtra("pocketemu.debug.halfOpened", false)
        focusMode = settings.focusMode.value
        // 掌機的實體按鍵在橫向兩側，固定橫向，避免平放時轉成直向
        if (Handheld.isAynThor) requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        lifecycleScope.launch {
            Gamepads.watch(this@GameActivity).collect { list ->
                gamepad?.releaseAll()
                hasGamepad = list.isNotEmpty()
            }
        }
        targetRefresh = RefreshRateTuning.request60Hz(this)
        // 摺疊狀態（Flex 模式）：半摺疊時遊戲在摺痕上方、手把在下方
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WindowInfoTracker.getOrCreate(this@GameActivity).windowLayoutInfo(this@GameActivity).collect { info ->
                    android.util.Log.i("PocketEmu", "摺疊狀態：${info.displayFeatures}")
                    hinge = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()?.let { f ->
                        Hinge(
                            PxRect(f.bounds.left, f.bounds.top, f.bounds.right, f.bounds.bottom),
                            horizontal = f.orientation == FoldingFeature.Orientation.HORIZONTAL,
                            halfOpened = f.state == FoldingFeature.State.HALF_OPENED || debugForceHalfOpened,
                        )
                    }
                }
            }
        }

        setContent { MaterialTheme(colorScheme = darkColorScheme()) { GameScreen() } }

        lifecycleScope.launch {
            val data = try {
                withContext(Dispatchers.IO) {
                    session.prepare { msg -> lifecycleScope.launch(Dispatchers.Main) { phase = Phase.Loading(msg) } }
                }
            } catch (e: Exception) {
                phase = Phase.Failed(e.message ?: e.toString())
                return@launch
            }
            targetRefresh?.let { RefreshRateTuning.await(this@GameActivity, it) }
            startCore(data)
        }
    }

    private fun startCore(data: com.swordfish.libretrodroid.GLRetroViewData) {
        val view = GLRetroView(this, data).apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }
        view.frameTimeListener = frameHint::report
        retroView = view
        lifecycle.addObserver(view)
        val system = session.identity.system
        gamepad = GameGamepadInput(
            settings, hasAnalog = PadLayout.forSystem(system).hasAnalog, onAction = ::onPadAction,
            onStick = ::onStick,
        )
        if (settings.secondScreen.value) secondScreen = SecondScreen(this, view, DualScreenSplit.forSystem(system)).also(lifecycle::addObserver)
        phase = Phase.Running
        gameTitle = session.fileTitle
        lifecycleScope.launch { cover = CoverRepository.get(this@GameActivity).load(RomEntry(session.romUri, session.fileName, 0, system)) }

        lifecycleScope.launch {
            view.getGLRetroErrors().collect { code -> phase = Phase.Failed(errorText(code)) }
        }
        lifecycleScope.launch {
            view.getGLRetroEvents().first { it is GLRetroView.GLRetroEvents.FrameRendered }
            onGameReady(view)
        }
    }

    private suspend fun onGameReady(view: GLRetroView) {
        view.requestFocus()
        cheats = withContext(Dispatchers.IO) { session.loadCheats() }
        session.applyCheats(view, cheats)
        if (withContext(Dispatchers.IO) { session.listStates().any { it.slot == 0 } }) askResume = true
        if (session.usingInternalStorage && !focusMode) toast = "尚未設定存檔資料夾，存檔暫存在 App 內部。建議到「存檔」分頁設定。"
        // 每 30 秒同步一次遊戲內存檔，避免閃退遺失進度
        lifecycleScope.launch {
            while (true) {
                delay(30_000)
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !menuOpen) session.syncSaves(view)
            }
        }
    }

    private fun errorText(code: Int) = when (code) {
        GLRetroView.ERROR_LOAD_LIBRARY -> "核心載入失敗（${session.core.displayName}）。"
        GLRetroView.ERROR_LOAD_GAME -> if (session.identity.system == app.pocketemu.core.model.GameSystem.N3DS)
            "3DS 遊戲載入失敗：內建核心只能讀取「已解密」的 .3ds/.cci/.cxi/.3dsx。加密的檔案請先解密，或改用 Azahar 開啟。"
        else "遊戲載入失敗：檔案可能損毀、已加密，或不是這個核心支援的格式。"
        GLRetroView.ERROR_GL_NOT_COMPATIBLE -> "此裝置的 GPU 不支援這個核心需要的 OpenGL ES 版本。3DS 遊戲可改用 Azahar 開啟。"
        GLRetroView.ERROR_SERIALIZATION -> "即時存檔讀寫失敗。"
        else -> "模擬器發生錯誤（代碼 $code）。"
    }

    // ---------- 實體手把 ----------

    /** 遊戲進行中才攔截；選單與對話框開著時讓系統做焦點導覽 */
    private val gamepadActive get() = phase == Phase.Running && !menuOpen && !askResume

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        (gamepadActive && gamepad?.onKey(event) == true) || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean =
        (gamepadActive && gamepad?.onMotion(ev) == true) || super.dispatchGenericMotionEvent(ev)

    private fun onPadAction(action: PadAction, pressed: Boolean) {
        action.retroKey?.let { padInput.key(it, pressed); return }
        if (!pressed) return
        when (action) {
            PadAction.MENU -> openMenu()
            PadAction.FAST_FORWARD -> setGameSpeed(if (speed == 1) 2 else 1)
            PadAction.QUICK_SAVE -> quickSave()
            PadAction.QUICK_LOAD -> quickLoad()
            PadAction.FOCUS -> toggleFocusMode()
            else -> Unit
        }
    }

    val isWii: Boolean get() = session.identity.system == app.pocketemu.core.model.GameSystem.WII
    /** 下螢幕觸控設定的 Wii 指標位置；推右搖桿就改由搖桿控制 */
    private var wiiPointer: Pair<Float, Float>? = null

    private fun onStick(left: Boolean, x: Float, y: Float) {
        val view = retroView ?: return
        if (left) { view.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, x, y); return }
        if (x != 0f || y != 0f) wiiPointer = null
        val p = wiiPointer ?: (x to y)
        view.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, p.first, p.second)
    }

    /** [x]、[y] 為 0～1 */
    fun setWiiPointer(x: Float, y: Float) {
        val p = (2 * x - 1).coerceIn(-1f, 1f) to (2 * y - 1).coerceIn(-1f, 1f)
        wiiPointer = p
        retroView?.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, p.first, p.second)
    }

    /** Wii 控制器變更後立即套用 */
    fun applyDolphinSettings() { retroView?.updateVariables(*session.dolphinVariables()) }

    fun quickSave() {
        val view = retroView?.takeIf { it.isReady } ?: return
        if (menuOpen) saveState(StorageLayout.QUICK_SLOT)
        else capture(view) { bmp -> menuThumb = bmp; saveState(StorageLayout.QUICK_SLOT) }
    }

    fun quickLoad() { if (retroView?.isReady == true) loadState(StorageLayout.QUICK_SLOT) }

    fun toggleFocusMode() {
        focusMode = !focusMode
        settings.setFocusMode(focusMode)
        if (focusMode) FocusMode.enter(this) else FocusMode.restore(this)
        toast = if (!focusMode) "專注模式：關閉" else if (FocusMode.hasAccess(this)) "專注模式：開啟" else "專注模式：開啟（勿擾未授權，可到「手把」分頁設定）"
    }

    // ---------- 選單 ----------

    fun openMenu() {
        val view = retroView ?: return
        if (menuOpen) return
        gamepad?.releaseAll()
        menuOpen = true
        capture(view) { bmp ->
            menuThumb = bmp
            view.emulationPaused = true // 截圖完才暫停，確保縮圖是目前畫面
        }
    }

    fun closeMenu() {
        menuOpen = false
        retroView?.emulationPaused = false
        retroView?.requestFocus()
    }

    private fun capture(view: GLRetroView, done: (Bitmap?) -> Unit) {
        if (view.width == 0 || view.height == 0) { done(null); return }
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        runCatching {
            PixelCopy.request(view, bmp, { result ->
                done(if (result == PixelCopy.SUCCESS) bmp.scale(320, 320 * view.height / view.width) else null)
            }, Handler(Looper.getMainLooper()))
        }.onFailure { done(null) }
    }

    fun saveState(slot: Int) {
        val view = retroView ?: return
        lifecycleScope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { session.saveState(view, slot, menuThumb) } }
            toast = r.fold({ if (slot == StorageLayout.QUICK_SLOT) "已快速存檔" else "已存到存檔槽 $slot" }, { "即時存檔失敗：${it.message}" })
            statesVersion++
        }
    }

    fun loadState(slot: Int) {
        val view = retroView ?: return
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) { runCatching { session.loadState(view, slot) }.getOrElse { it.message } }
            toast = err ?: if (slot == StorageLayout.QUICK_SLOT) "已讀取快速存檔" else "已讀取存檔槽 $slot"
            if (err == null) closeMenu()
        }
    }

    fun updateCheats(list: List<Cheat>) {
        if (session.identity.system == app.pocketemu.core.model.GameSystem.NDS && !session.ndsInterpreterForCheats &&
            list.any { it.enabled } && cheats.none { it.enabled }
        ) {
            toast = "NDS 金手指需要關閉 JIT：請「存檔並結束」後重新開啟遊戲，金手指才會生效"
        }
        cheats = list
        retroView?.let { session.applyCheats(it, list) }
        lifecycleScope.launch { runCatching { withContext(Dispatchers.IO) { session.saveCheats(list) } } }
    }

    fun updateLocks(list: List<MemoryLock>) {
        locks = list
        val big = session.identity.system.bigEndian
        // 每塊記憶體各送一次（空清單 = 清除）
        for (id in MEMORY_IDS) retroView?.setMemoryPatches(id, list.filter { it.memoryId == id }.map { l ->
            l.offset.toLong() to ByteArray(l.width.bytes) { i -> (l.value ushr (8 * if (big) l.width.bytes - 1 - i else i)).toByte() }
        })
    }

    fun setGameSpeed(s: Int) { speed = s; retroView?.frameSpeed = s }

    fun resetGame() { retroView?.reset(); closeMenu() }

    fun showToast(msg: String) { toast = msg }

    /** 結束：先自動存到槽 0，再寫遊戲內存檔 */
    fun exitGame() {
        val view = retroView
        if (view == null || !view.isReady) { finish(); return }
        phase = Phase.Loading("儲存中…")
        lifecycleScope.launch {
            val thumb = menuThumb
            val state = withContext(Dispatchers.IO) { runCatching { session.serialize(view) }.getOrNull() }
            session.syncSaves(view)
            if (state != null) AppScope.launch { runCatching { session.saveStateData(0, state, thumb) } }
            finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy() // GLRetroView 在 ON_DESTROY 釋放核心
        frameHint.close()
        if (::session.isInitialized) { session.close(); session.mirrorAfterExit() }
    }

    // ---------- UI ----------

    @Composable
    private fun GameScreen() {
        val density = LocalDensity.current
        val cutoutTop = WindowInsets.displayCutout.getTop(density)
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val spec = GameLayoutCalculator.compute(constraints.maxWidth, constraints.maxHeight, density.density, hinge, cutoutTop)
            val touchMode by settings.touchPad.collectAsStateWithLifecycle()
            val showPad = when (touchMode) { TouchPadMode.AUTO -> !hasGamepad; TouchPadMode.ALWAYS -> true; TouchPadMode.NEVER -> false }
            // 不顯示虛擬手把時，直向也把整個畫面給遊戲
            val gameRect = if (showPad) spec.game else PxRect(0, spec.game.top, constraints.maxWidth, constraints.maxHeight)
            fun Modifier.place(r: PxRect) = this
                .offset { IntOffset(r.left, r.top) }
                .size(with(density) { r.width.toDp() }, with(density) { r.height.toDp() })

            // 遊戲畫面：永遠在同一個呼叫位置，旋轉 / 摺疊時只改位置與大小，不會重建 GL surface
            retroView?.takeIf { phase !is Phase.Failed }?.let { view ->
                AndroidView(factory = { view }, modifier = Modifier.place(gameRect))
            }

            if (phase == Phase.Running) {
                val layout = PadLayout.forSystem(session.identity.system)
                // 外層用原本的 density 定位；封面螢幕等小畫面在內層以縮小的 density 繪製手把（所有 dp 尺寸等比例縮小）。
                // 注意 size() 的 dp 會以所在節點的 density 換算，所以不能把 place() 放進縮放後的環境裡
                if (showPad) Box(Modifier.place(spec.pad)) {
                    CompositionLocalProvider(LocalDensity provides Density(density.density * spec.padScale, density.fontScale)) {
                        VirtualGamepad(layout, padInput, overlay = spec.padOverlay, onMenu = ::openMenu, modifier = Modifier.fillMaxSize())
                    }
                }
                if (menuOpen) GameMenu(this@GameActivity, session, retroView!!)
            }

            // 狀態畫面畫在遊戲畫面之後（上層），否則會被 GLSurfaceView 的 surface 蓋住
            when (val p = phase) {
                is Phase.Loading -> Column(Modifier.align(Alignment.Center).background(Color(0xCC000000), MaterialTheme.shapes.medium).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text(p.message, color = Color.White, modifier = Modifier.padding(16.dp))
                }
                is Phase.Failed -> Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(p.message, color = Color.White)
                    Button(onClick = ::finish, modifier = Modifier.padding(top = 16.dp)) { Text("返回") }
                }
                Phase.Running -> Unit
            }

            toast?.let { msg ->
                LaunchedEffect(msg) { delay(2500); toast = null }
                Text(
                    msg, color = Color.White,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 32.dp)
                        .background(Color(0xCC000000), MaterialTheme.shapes.medium).padding(12.dp),
                )
            }

            if (askResume) {
                AlertDialog(
                    onDismissRequest = { askResume = false },
                    title = { Text("繼續上次的進度？") },
                    text = { Text("找到離開遊戲時自動建立的即時存檔。") },
                    confirmButton = { TextButton(onClick = { askResume = false; loadState(0) }) { Text("繼續") } },
                    dismissButton = { TextButton(onClick = { askResume = false }) { Text("從頭開始") } },
                )
            }
        }
    }
}
