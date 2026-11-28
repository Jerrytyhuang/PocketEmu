package app.pocketemu.game

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import android.system.Os
import android.system.OsConstants
import app.pocketemu.AppScope
import app.pocketemu.core.cheats.Cheat
import app.pocketemu.core.cheats.ChtFormat
import app.pocketemu.core.cheats.GatewayFormat
import app.pocketemu.core.emulation.CoreDescriptor
import app.pocketemu.core.emulation.CoreRegistry
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.GameIdentity
import app.pocketemu.core.storage.SaveManager
import app.pocketemu.core.storage.SaveStateMeta
import app.pocketemu.core.storage.StorageLayout
import app.pocketemu.core.storage.StorageTree
import app.pocketemu.core.storage.readText
import app.pocketemu.core.storage.walkFiles
import app.pocketemu.core.storage.writeText
import app.pocketemu.library.IdentityCache
import app.pocketemu.storage.TreeAccess
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.LibretroDroid
import com.swordfish.libretrodroid.ShaderConfig
import com.swordfish.libretrodroid.Variable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream

/**
 * 一次遊玩的所有狀態：ROM、核心、存檔同步、即時存檔、金手指。
 * 所有 serialize* 都以 useEmulationThread=false 呼叫：原生層每個操作都持有 coreLock，從任何執行緒呼叫都安全。
 */
private const val TAG = "PocketEmu"

class GameSession(context: Context, val romUri: Uri) {
    private val ctx = context.applicationContext
    val tree: StorageTree
    val usingInternalStorage: Boolean
    private val saves: SaveManager
    private val writeLock = Mutex()

    lateinit var identity: GameIdentity; private set
    lateinit var core: CoreDescriptor; private set
    private lateinit var coreDir: File
    private var pfd: ParcelFileDescriptor? = null

    /** NDS 這次是否因為金手指而關閉 JIT */
    var ndsInterpreterForCheats = false; private set

    private val appVersion = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "dev"
    /** 核心隨 App 打包，所以用「核心 id + App 版本」判斷即時存檔相容性 */
    val coreVersion: String get() = "${core.id}@$appVersion"

    init {
        val (t, internal) = TreeAccess.open(ctx)
        tree = t; usingInternalStorage = internal
        saves = SaveManager(tree)
    }

    /** 在 IO 執行緒呼叫 */
    fun prepare(progress: (String) -> Unit): GLRetroViewData {
        progress("辨識遊戲…")
        identity = IdentityCache(ctx).getOrIdentify(romUri)
        core = CoreRegistry.builtinFor(identity.system)
        coreDir = File(ctx.filesDir, "cores/${identity.system.folderName}")
        val systemDir = File(coreDir, "system").apply { mkdirs() }
        val savesDir = File(coreDir, "saves").apply { mkdirs() }

        if (identity.system == GameSystem.N3DS) {
            progress("還原 3DS 資料…")
            restoreBuiltin3dsIfEmpty()
        }
        saves.beginSession(identity)
        val sram = saves.readBatterySave(identity)
        // melonDS 在 JIT 模式下不會執行 Action Replay（ARM7 VBlank 中斷不經過 AREngine），
        // 所以有啟用金手指時改用直譯器；沒有金手指時保留 JIT 的效能
        ndsInterpreterForCheats = identity.system == GameSystem.NDS && loadCheats().any { it.enabled }

        progress("準備 ROM…")
        val path = prepareRomPath(progress)

        return GLRetroViewData(ctx).apply {
            coreFilePath = core.libraryName
            gameFilePath = path
            systemDirectory = systemDir.absolutePath
            savesDirectory = savesDir.absolutePath
            saveRAMState = sram?.takeIf { it.isNotEmpty() }
            variables = coreVariables()
            shader = when (identity.system) {
                GameSystem.GB, GameSystem.GBC, GameSystem.GBA -> ShaderConfig.Sharp
                else -> ShaderConfig.Default
            }
            preferLowLatencyAudio = true
            rumbleEventsEnabled = false
        }
    }

    private fun coreVariables(): Array<Variable> = when (identity.system) {
        GameSystem.NDS -> buildList {
            add(Variable("melonds_touch_mode", "touch"))
            add(Variable("melonds_jit_enable", if (ndsInterpreterForCheats) "disabled" else "enabled"))
            add(Variable("melonds_threaded_renderer", "enabled"))
            // 與「裝置與驅動」分頁的推薦一致：弱機改用 OpenGL 渲染器，把 3D 交給 GPU
            val mem = android.app.ActivityManager.MemoryInfo().also {
                ctx.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it)
            }
            if (!app.pocketemu.core.gpu.DriverRecommender.ndsPrefersSoftware(
                    Runtime.getRuntime().availableProcessors(), mem.totalMem / (1024 * 1024))
            ) add(Variable("melonds_render_mode", "opengl"))
        }.toTypedArray()
        GameSystem.N3DS -> arrayOf(
            Variable("citra_use_cpu_jit", "enabled"),
            Variable("citra_use_hw_shaders", "enabled"),
            Variable("citra_use_shader_jit", "enabled"),
            Variable("citra_use_virtual_sd", "enabled"),
        )
        else -> emptyArray()
    }

    /**
     * 盡量不複製 ROM，依序嘗試：
     *  1. fd 對應的真實路徑（readlink /proc/self/fd/N）。SAF provider 常回傳底層的 /data/media/... 路徑，
     *     換成 /storage/emulated/...；需要「所有檔案存取權」才讀得到
     *  2. 指向 /proc/self/fd/N 的符號連結（保留副檔名給核心判斷）
     *  3. 都不行才複製到快取
     * 每一步都先自己試讀一次：讀得到就代表核心（同一行程）也讀得到。
     */
    private fun prepareRomPath(progress: (String) -> Unit): String {
        val p = ctx.contentResolver.openFileDescriptor(romUri, "r") ?: error("無法開啟 ROM")
        pfd = p
        val name = GameIdentity.sanitize(displayName())
        val st = Os.fstat(p.fileDescriptor)
        fun readable(f: File) = runCatching { FileInputStream(f).use { it.read() >= 0 } }.getOrDefault(false)

        if (OsConstants.S_ISREG(st.st_mode)) {
            val real = runCatching { Os.readlink("/proc/self/fd/${p.fd}") }.getOrNull()
            val candidates = listOfNotNull(real, real?.replaceFirst(Regex("^/data/media/"), "/storage/emulated/"))
                .distinct().filter { it.startsWith("/") }
            candidates.map(::File).firstOrNull { readable(it) && it.length() == st.st_size }?.let {
                Log.i(TAG, "ROM 直接讀取：${it.path}")
                return it.path
            }
            val linkDir = File(ctx.cacheDir, "rom-link").apply { deleteRecursively(); mkdirs() }
            val link = File(linkDir, name)
            runCatching { Os.symlink("/proc/self/fd/${p.fd}", link.path) }
            if (readable(link)) {
                Log.i(TAG, "ROM 透過 fd 連結讀取")
                return link.path
            }
            link.delete()
            Log.i(TAG, "ROM 無法直接讀取（真實路徑：$real），複製到快取")
        }

        val copyDir = File(ctx.cacheDir, "rom-copy").apply { mkdirs() }
        val target = File(copyDir, "${romUri.toString().hashCode().toUInt()}_$name")
        val total = if (st.st_size > 0) st.st_size else -1L
        if (!target.exists() || (total > 0 && target.length() != total)) {
            val tmp = File(copyDir, target.name + ".part")
            ctx.contentResolver.openInputStream(romUri)!!.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) progress("複製 ROM 到快取… ${done * 100 / total}%")
                    }
                }
            }
            tmp.renameTo(target)
        }
        // 只保留最近 2 個複製檔，避免快取塞爆
        copyDir.listFiles()?.filter { it != target }?.sortedByDescending { it.lastModified() }?.drop(1)?.forEach { it.delete() }
        target.setLastModified(System.currentTimeMillis())
        return target.path
    }

    private fun displayName(): String =
        ctx.contentResolver.query(romUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: romUri.lastPathSegment?.substringAfterLast('/') ?: "game"

    // ---------- 存檔同步 ----------

    /** 在主執行緒取出 SRAM（很快），寫檔丟到背景，Activity 結束也會完成 */
    fun syncSaves(view: GLRetroView) {
        if (!view.isReady) return
        val sram = runCatching { view.serializeSRAM(false) }.getOrNull()
        AppScope.launch {
            writeLock.withLock {
                runCatching { if (sram != null) saves.writeBatterySave(identity, sram) }
                if (identity.system == GameSystem.N3DS) runCatching { mirrorBuiltin3ds() }
            }
        }
    }

    // ---------- 即時存檔 ----------

    fun listStates(): List<SaveStateMeta> = saves.listStates(identity)

    fun thumbnail(slot: Int): Bitmap? = runCatching {
        tree.openRead(StorageLayout.stateThumb(identity, slot)).use { android.graphics.BitmapFactory.decodeStream(it) }
    }.getOrNull()

    suspend fun saveState(view: GLRetroView, slot: Int, thumb: Bitmap?) =
        saveStateData(slot, view.serializeState(false), thumb)

    suspend fun saveStateData(slot: Int, data: ByteArray, thumb: Bitmap?) {
        val png = thumb?.let { b ->
            ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        writeLock.withLock { saves.writeState(identity, slot, data, png, core.id, coreVersion) }
    }

    /** @return null = 成功；否則為錯誤訊息 */
    suspend fun loadState(view: GLRetroView, slot: Int): String? {
        val data = writeLock.withLock { saves.readState(identity, slot) } ?: return "這個存檔槽是空的"
        return if (view.unserializeState(data, false)) null else "讀取失敗（可能是不同版本核心建立的即時存檔）"
    }

    fun isStateCompatible(meta: SaveStateMeta) = saves.isStateCompatible(meta, core.id, coreVersion)

    // ---------- 金手指 ----------

    private val cheatPath get() = StorageLayout.cheatFile(identity)

    fun loadCheats(): List<Cheat> = runCatching {
        if (!tree.exists(cheatPath)) return emptyList()
        val text = tree.readText(cheatPath)
        if (identity.system == GameSystem.N3DS) GatewayFormat.parse(text) else ChtFormat.parse(text)
    }.getOrDefault(emptyList())

    suspend fun saveCheats(cheats: List<Cheat>) = writeLock.withLock {
        tree.writeText(cheatPath, if (identity.system == GameSystem.N3DS) GatewayFormat.write(cheats) else ChtFormat.write(cheats))
    }

    /** 透過 retro_cheat_set 交給核心（mGBA：GameShark/AR/CodeBreaker；melonDS DS：Action Replay） */
    fun applyCheats(view: GLRetroView, cheats: List<Cheat>) {
        if (!view.isReady) { Log.w(TAG, "applyCheats: 核心尚未就緒，略過"); return }
        runCatching {
            LibretroDroid.resetCheat()
            cheats.filter { it.enabled }.forEachIndexed { i, c ->
                val code = c.code.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("+")
                Log.i(TAG, "retro_cheat_set($i, \"$code\")")
                view.setCheat(i, true, code, false)
            }
        }.onFailure { Log.e(TAG, "applyCheats 失敗", it) }
    }

    val cheatsSupported: Boolean get() = identity.system != GameSystem.N3DS

    // ---------- 內建 3DS 核心資料鏡像 ----------

    private val mirrorManifest get() = File(coreDir, ".mirror.json")
    private val mirrorSkip = Regex("""(^|/)(shader|shaders|cache|log|dump|load)(/|$)""", RegexOption.IGNORE_CASE)

    /** 把 citra 的資料（含 SD 卡上的存檔）鏡像到使用者資料夾 3ds/builtin/，只寫有變動的檔案 */
    private fun mirrorBuiltin3ds() {
        val known = runCatching { JSONObject(mirrorManifest.readText()) }.getOrDefault(JSONObject())
        coreDir.walkTopDown().filter { it.isFile && it.name != mirrorManifest.name }.forEach { f ->
            val rel = f.relativeTo(coreDir).invariantSeparatorsPath
            if (mirrorSkip.containsMatchIn(rel) || f.length() > 64L * 1024 * 1024) return@forEach
            val stamp = "${f.length()}:${f.lastModified()}"
            if (known.optString(rel) == stamp) return@forEach
            tree.openWrite("${StorageLayout.BUILTIN_3DS}/$rel").use { out -> f.inputStream().use { it.copyTo(out) } }
            known.put(rel, stamp)
        }
        mirrorManifest.writeText(known.toString())
    }

    /** 重新安裝 App 後，內部資料是空的 → 從使用者資料夾的鏡像還原 */
    private fun restoreBuiltin3dsIfEmpty() {
        val hasData = coreDir.walkTopDown().any { it.isFile }
        if (hasData || usingInternalStorage) return
        tree.walkFiles(StorageLayout.BUILTIN_3DS).forEach { path ->
            val rel = path.removePrefix("${StorageLayout.BUILTIN_3DS}/")
            val f = File(coreDir, rel).canonicalFile
            if (!f.path.startsWith(coreDir.canonicalPath)) return@forEach
            f.parentFile?.mkdirs()
            tree.openRead(path).use { input -> f.outputStream().use { input.copyTo(it) } }
        }
    }

    fun close() {
        runCatching { pfd?.close() }
        pfd = null
    }
}
