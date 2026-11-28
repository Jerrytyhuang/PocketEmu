package app.pocketemu.game

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.platform.LocalConfiguration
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
data class MemoryLock(val offset: Int, val address: Long, val width: ValueWidth, val value: Long)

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
    private var retroView: GLRetroView? = null
    private lateinit var session: GameSession

    // 遊戲內選單狀態（放在 Activity，關掉選單也保留）
    private var menuOpen by mutableStateOf(false)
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
                phase is Phase.Running -> openMenu()
                else -> finish()
            }
        }
        // 先註冊 → 對 ON_PAUSE 而言會在 GLRetroView 之後收到；serializeSRAM 直接走原生鎖，不受 GL 執行緒暫停影響
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onPause(owner: LifecycleOwner) { retroView?.let(session::syncSaves) }
        })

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
            startCore(data)
        }
    }

    private fun startCore(data: com.swordfish.libretrodroid.GLRetroViewData) {
        val view = GLRetroView(this, data).apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }
        retroView = view
        lifecycle.addObserver(view)
        phase = Phase.Running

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
        if (session.usingInternalStorage) toast = "尚未設定存檔資料夾，存檔暫存在 App 內部。建議到「存檔」分頁設定。"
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

    // ---------- 選單 ----------

    fun openMenu() {
        val view = retroView ?: return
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
            toast = r.fold({ "已存到存檔槽 $slot" }, { "即時存檔失敗：${it.message}" })
            statesVersion++
        }
    }

    fun loadState(slot: Int) {
        val view = retroView ?: return
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) { runCatching { session.loadState(view, slot) }.getOrElse { it.message } }
            toast = err ?: "已讀取存檔槽 $slot"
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
        retroView?.setMemoryPatches(GLRetroView.MEMORY_SYSTEM_RAM, list.map { l ->
            l.offset.toLong() to ByteArray(l.width.bytes) { i -> (l.value ushr (8 * i)).toByte() }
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
            val state = withContext(Dispatchers.IO) { runCatching { view.serializeState(false) }.getOrNull() }
            session.syncSaves(view)
            if (state != null) AppScope.launch { runCatching { session.saveStateData(0, state, thumb) } }
            finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy() // GLRetroView 在 ON_DESTROY 釋放核心
        if (::session.isInitialized) session.close()
    }

    // ---------- UI ----------

    @Composable
    private fun GameScreen() {
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            // 遊戲畫面：永遠在同一個呼叫位置，旋轉時只改 modifier，不會重建 GL surface
            retroView?.takeIf { phase !is Phase.Failed }?.let { view ->
                AndroidView(
                    factory = { view },
                    modifier = if (landscape) Modifier.fillMaxSize()
                    else Modifier.fillMaxWidth().fillMaxHeight(0.55f).align(Alignment.TopCenter),
                )
            }

            if (phase == Phase.Running) {
                val layout = PadLayout.forSystem(session.identity.system)
                VirtualGamepad(
                    layout, padInput, landscape, onMenu = ::openMenu,
                    modifier = if (landscape) Modifier.fillMaxSize()
                    else Modifier.fillMaxWidth().fillMaxHeight(0.45f).align(Alignment.BottomCenter),
                )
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
