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
import app.pocketemu.core.cheats.CheatFile
import app.pocketemu.core.cheats.CheatFinder
import app.pocketemu.core.cheats.DolphinCheats
import app.pocketemu.core.emulation.CoreDescriptor
import app.pocketemu.core.emulation.CoreRegistry
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.GameIdentity
import app.pocketemu.core.storage.SaveManager
import app.pocketemu.core.storage.SaveStateMeta
import app.pocketemu.core.storage.StorageLayout
import app.pocketemu.core.storage.StateCompression
import app.pocketemu.core.storage.StorageTree
import app.pocketemu.core.storage.readText
import app.pocketemu.core.storage.walkFiles
import app.pocketemu.core.storage.writeText
import app.pocketemu.library.IdentityCache
import app.pocketemu.settings.AppSettings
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
    private var gamePath = ""
    val isDolphin: Boolean get() = identity.system.discBased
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
        coreDir = File(ctx.filesDir, "cores/${if (isDolphin) "dolphin" else identity.system.folderName}")
        val systemDir = File(coreDir, "system").apply { mkdirs() }
        val savesDir = File(coreDir, "saves").apply { mkdirs() }

        if (identity.system == GameSystem.N3DS) {
            progress("還原 3DS 資料…")
            restoreMirrorIfEmpty()
        }
        if (isDolphin) {
            progress("準備 Dolphin…")
            installDolphinSys(systemDir)
            restoreMirrorIfEmpty()
        }
        saves.beginSession(identity)
        val sram = saves.readBatterySave(identity)
        // melonDS 在 JIT 模式下不會執行 Action Replay（ARM7 VBlank 中斷不經過 AREngine），
        // 所以有啟用金手指時改用直譯器；沒有金手指時保留 JIT 的效能
        ndsInterpreterForCheats = identity.system == GameSystem.NDS && loadCheats().any { it.enabled }

        progress("準備 ROM…")
        val path = prepareRomPath(progress)
        gamePath = path

        return GLRetroViewData(ctx).apply {
            coreFilePath = core.libraryName
            gameFilePath = path
            systemDirectory = systemDir.absolutePath
            savesDirectory = savesDir.absolutePath
            saveRAMState = sram?.takeIf { it.isNotEmpty() }
            variables = coreVariables()
            shader = when (identity.system) {
                GameSystem.NES, GameSystem.SNES, GameSystem.GB, GameSystem.GBC, GameSystem.GBA -> ShaderConfig.Sharp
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
        GameSystem.GC, GameSystem.WII -> dolphinVariables()
        else -> emptyArray()
    }

    /** 核心的輸出尺寸在開機時就固定，遊玩中改解析度要下次開啟才生效 */
    private val scaleAtStart by lazy { AppSettings.get(ctx).dolphinScale.value }

    fun dolphinVariables(): Array<Variable> = AppSettings.get(ctx).let {
        arrayOf(
            Variable("dolphin_efb_scale", scaleAtStart.toString()),
            // 開機時就要開啟，遊玩中才能加金手指；沒有啟用任何代碼時不影響遊戲
            Variable("dolphin_cheats_enabled", "enabled"),
            Variable("dolphin_wiimote_default_device", it.wiiController.value.value),
            // 右搖桿 / 下螢幕觸控 = 指標的絕對位置
            Variable("dolphin_ir_mode", "1"),
        )
    }

    /** Dolphin 必要的 Sys 資料夾（隨 App 打包）。App 更新後重新解壓縮 */
    private fun installDolphinSys(systemDir: File) {
        val stamp = File(systemDir, ".sys-version")
        val pkg = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val want = "$appVersion/${pkg.lastUpdateTime}"
        if (runCatching { stamp.readText() }.getOrNull() == want) return
        File(systemDir, "dolphin-emu/Sys").deleteRecursively()
        java.util.zip.ZipInputStream(ctx.assets.open("dolphin-sys.zip").buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val f = File(systemDir, e.name).canonicalFile
                check(f.path.startsWith(systemDir.canonicalPath + File.separator))
                f.parentFile?.mkdirs()
                f.outputStream().use { zip.copyTo(it) }
            }
        }
        stamp.writeText(want)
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

    /** 使用者看得懂的名稱（檔名） */
    val fileName: String by lazy { displayName() }
    val fileTitle: String get() = fileName.substringBeforeLast('.')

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
                if (mirrorRoot != null) runCatching { mirrorCoreData() }
            }
        }
    }

    // ---------- 即時存檔 ----------

    fun listStates(): List<SaveStateMeta> = saves.listStates(identity)

    fun thumbnail(slot: Int): Bitmap? = runCatching {
        tree.openRead(StorageLayout.stateThumb(identity, slot)).use { android.graphics.BitmapFactory.decodeStream(it) }
    }.getOrNull()

    /** Dolphin 的即時存檔會讀 GPU 上的畫面緩衝，必須在 GL 執行緒執行，而且很大（多半是空白），所以壓縮後再存 */
    fun serialize(view: GLRetroView): ByteArray =
        if (isDolphin) StateCompression.pack(view.serializeState(true)) else view.serializeState(false)

    suspend fun saveState(view: GLRetroView, slot: Int, thumb: Bitmap?) =
        saveStateData(slot, serialize(view), thumb)

    suspend fun saveStateData(slot: Int, data: ByteArray, thumb: Bitmap?) {
        val png = thumb?.let { b ->
            ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        writeLock.withLock { saves.writeState(identity, slot, data, png, core.id, coreVersion) }
    }

    /** @return null = 成功；否則為錯誤訊息 */
    suspend fun loadState(view: GLRetroView, slot: Int): String? {
        val data = writeLock.withLock { saves.readState(identity, slot) } ?: return "這個存檔槽是空的"
        val ok = if (isDolphin) StateCompression.unpack(data)?.let { view.unserializeState(it, true) } == true else view.unserializeState(data, false)
        return if (ok) null else "讀取失敗（可能是不同版本核心建立的即時存檔）"
    }

    fun isStateCompatible(meta: SaveStateMeta) = saves.isStateCompatible(meta, core.id, coreVersion)

    // ---------- 金手指 ----------

    private val cheatPath get() = StorageLayout.cheatFile(identity)

    fun loadCheats(): List<Cheat> = runCatching {
        if (!tree.exists(cheatPath)) return emptyList()
        val text = tree.readText(cheatPath)
        CheatFile.parse(identity.system, text)
    }.getOrDefault(emptyList())

    suspend fun saveCheats(cheats: List<Cheat>) = writeLock.withLock {
        tree.writeText(cheatPath, CheatFile.write(identity.system, cheats))
    }

    /** 透過 retro_cheat_set 交給核心（mGBA：GameShark/AR/CodeBreaker；melonDS DS：Action Replay） */
    fun applyCheats(view: GLRetroView, cheats: List<Cheat>) {
        if (isDolphin) { applyDolphinCheats(view, cheats); return }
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

    /** 執行中的遊戲代碼。GCZ 讀不到檔頭，所以改讀主機記憶體開頭（光碟檔頭會留在那裡） */
    private fun dolphinGameId(view: GLRetroView): Pair<String, Int> {
        val head = view.peekMemory(GLRetroView.MEMORY_SYSTEM_RAM, 0, 8)
        val id = identity.gameCode?.takeIf { it.length == 6 }
            ?: head.take(6).map { it.toInt().toChar() }.takeIf { c -> c.size == 6 && c.all { it in 'A'..'Z' || it in '0'..'9' } }?.joinToString("")
            ?: "ID-${File(gamePath).nameWithoutExtension}" // .dol：Dolphin 用檔名當代碼
        return id to (head.getOrNull(7)?.toInt()?.and(0xFF) ?: 0)
    }

    private val dolphinCheatLock = Any()

    /**
     * Dolphin 只認得遊戲設定檔裡的代碼，所以先寫檔，再用 retro_cheat_reset 重新讀取，
     * 最後的 retro_cheat_set 只是觸發「套用目前所有代碼」。會等 CPU 執行緒，不可在主執行緒呼叫。
     */
    private fun applyDolphinCheats(view: GLRetroView, cheats: List<Cheat>) {
        AppScope.launch {
            synchronized(dolphinCheatLock) {
                runCatching {
                    if (!view.isReady) return@runCatching
                    val ini = File(coreDir, "saves/User/GameSettings/${dolphinGameId(view).first}.ini")
                    if (cheats.isEmpty() && !ini.exists()) return@runCatching
                    ini.parentFile?.mkdirs()
                    ini.writeText(DolphinCheats.writeForCore(cheats))
                    LibretroDroid.resetCheat()
                    LibretroDroid.setCheat(0, false, "")
                    Log.i(TAG, "Dolphin 金手指：${cheats.count { it.enabled }} / ${cheats.size} 啟用（${ini.name}）")
                }.onFailure { Log.e(TAG, "Dolphin 金手指套用失敗", it) }
            }
        }
    }

    /** 搜尋金手指。GC/Wii 會合併 Dolphin 隨附的代碼（不需要網路）與線上資料庫。@return 來源說明與清單；找不到為 null */
    fun searchCheats(view: GLRetroView, finder: CheatFinder): Pair<String, List<Cheat>>? {
        if (!isDolphin) {
            val best = finder.findCandidates(identity).firstOrNull() ?: return null
            return "「${best.displayName}」（相符度 ${best.score}）" to finder.download(best)
        }
        val (id, rev) = dolphinGameId(view)
        val dir = File(coreDir, "system/dolphin-emu/Sys/GameSettings")
        val local = DolphinCheats.iniNames(id, rev).map { File(dir, "$it.ini") }.filter { it.isFile }
            .flatMap { DolphinCheats.parseIni(it.readText()) }.map { it.copy(enabled = false) }
        val online = runCatching {
            finder.findCandidates(identity.copy(gameCode = id)).firstOrNull()?.let(finder::download).orEmpty()
        }.onFailure { if (local.isEmpty()) throw it }.getOrDefault(emptyList())
        val all = (local + online).distinctBy { it.code }
        return if (all.isEmpty()) null else "Dolphin 隨附 ${local.size} 個、WiiRD ${online.size} 個（$id）" to all
    }

    val cheatsSupported: Boolean get() = identity.system.hasCheatTools && identity.system != GameSystem.N3DS

    // ---------- 內建 3DS / Dolphin 核心資料鏡像 ----------

    private val mirrorRoot: String? get() = when {
        identity.system == GameSystem.N3DS -> StorageLayout.BUILTIN_3DS
        isDolphin -> StorageLayout.BUILTIN_DOLPHIN
        else -> null
    }

    /** Dolphin 只鏡像存檔（記憶卡、Wii 內部空間），不含隨 App 打包的 Sys 與快取 */
    private fun mirrored(rel: String) = if (isDolphin) rel.startsWith("saves/User/GC/") || rel.startsWith("saves/User/Wii/")
        else !mirrorSkip.containsMatchIn(rel)

    /** Dolphin 在核心關閉時才會寫完記憶卡，所以結束後再鏡像一次 */
    fun mirrorAfterExit() {
        if (!::identity.isInitialized || !::coreDir.isInitialized || !isDolphin) return
        AppScope.launch { writeLock.withLock { runCatching { mirrorCoreData() }.onFailure { Log.w(TAG, "存檔鏡像失敗", it) } } }
    }

    private val mirrorManifest get() = File(coreDir, ".mirror.json")
    private val mirrorSkip = Regex("""(^|/)(shader|shaders|cache|log|dump|load)(/|$)""", RegexOption.IGNORE_CASE)

    /** 把核心自己管理的存檔鏡像到使用者資料夾（3ds/builtin/ 或 dolphin/），只寫有變動的檔案 */
    private fun mirrorCoreData() {
        val root = mirrorRoot ?: return
        val known = runCatching { JSONObject(mirrorManifest.readText()) }.getOrDefault(JSONObject())
        coreDir.walkTopDown().filter { it.isFile && it.name != mirrorManifest.name }.forEach { f ->
            val rel = f.relativeTo(coreDir).invariantSeparatorsPath
            if (!mirrored(rel) || f.length() > 64L * 1024 * 1024) return@forEach
            val stamp = "${f.length()}:${f.lastModified()}"
            if (known.optString(rel) == stamp) return@forEach
            tree.openWrite("$root/$rel").use { out -> f.inputStream().use { it.copyTo(out) } }
            known.put(rel, stamp)
        }
        mirrorManifest.writeText(known.toString())
    }

    /** 重新安裝 App 後，內部資料是空的 → 從使用者資料夾的鏡像還原 */
    private fun restoreMirrorIfEmpty() {
        val root = mirrorRoot ?: return
        val hasData = coreDir.walkTopDown().any { it.isFile && (!isDolphin || mirrored(it.relativeTo(coreDir).invariantSeparatorsPath)) }
        if (hasData || usingInternalStorage) return
        tree.walkFiles(root).forEach { path ->
            val rel = path.removePrefix("$root/")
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
