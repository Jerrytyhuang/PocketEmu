package app.pocketemu.pc.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.FileRomSource
import app.pocketemu.core.rom.GameIdentifier
import app.pocketemu.core.rom.GameIdentity
import app.pocketemu.core.storage.BackupManager
import app.pocketemu.core.storage.LocalStorageTree
import app.pocketemu.core.storage.StorageLayout
import app.pocketemu.core.storage.StorageTree
import app.pocketemu.pc.Platform
import app.pocketemu.pc.external.AzaharLauncher
import app.pocketemu.pc.game.GameSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.awt.Desktop
import java.io.File
import java.util.logging.Logger
import java.util.prefs.Preferences

private val log = Logger.getLogger("library")

/** java.io.File 存檔樹，並能把相對路徑轉成實際檔案（顯示截圖、在檔案總管中開啟） */
class FileStorageTree(val root: File) : StorageTree by LocalStorageTree(root) {
    fun file(path: String) = File(root, path)
}

data class GameEntry(val file: File, val identity: GameIdentity) {
    val title: String get() = file.nameWithoutExtension
}

/** ROM 辨識結果快取：以「路徑 + 大小 + 修改時間」為鍵，避免每次啟動都重算 CRC */
class IdentityCache(private val file: File = File(Platform.cacheDir, "identities.json")) {
    @Serializable
    private data class Id(
        val system: String, val internalTitle: String, val gameCode: String?, val titleId: String?,
        val crc32: Long?, val headerValid: Boolean,
    )

    @Serializable
    private data class Entry(val size: Long, val mtime: Long, val id: Id)

    private val json = Json { ignoreUnknownKeys = true }
    private val entries: MutableMap<String, Entry> = runCatching {
        json.decodeFromString<Map<String, Entry>>(file.readText()).toMutableMap()
    }.getOrDefault(mutableMapOf())

    @Synchronized
    fun identify(f: File): GameIdentity? {
        val size = f.length(); val mtime = f.lastModified()
        entries[f.absolutePath]?.takeIf { it.size == size && it.mtime == mtime }?.let { e ->
            runCatching { GameSystem.valueOf(e.id.system) }.getOrNull()?.let { sys ->
                return GameIdentity(sys, e.id.internalTitle, e.id.gameCode, e.id.titleId, e.id.crc32, e.id.headerValid)
            }
        }
        val system = GameSystem.fromFileName(f.name)
        val id = runCatching { FileRomSource(f).use { GameIdentifier.identify(it, computeCrc = system != GameSystem.N3DS) } }.getOrNull() ?: return null
        entries[f.absolutePath] = Entry(size, mtime, Id(id.system.name, id.internalTitle, id.gameCode, id.titleId, id.crc32, id.headerValid))
        return id
    }

    @Synchronized
    fun save() {
        runCatching { file.parentFile.mkdirs(); file.writeText(json.encodeToString(entries.toMap())) }
    }
}

class AppModel {
    private val prefs: Preferences = Preferences.userRoot().node("app/pocketemu/pc")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val identities = IdentityCache()

    val romFolders = mutableStateListOf<File>().apply {
        addAll(prefs.get("romFolders", "").split('\n').filter { it.isNotBlank() }.map(::File))
    }
    /** 開發測試用：POCKETEMU_STORAGE 環境變數可以暫時指定存檔資料夾 */
    var storageRoot by mutableStateOf(File(System.getenv("POCKETEMU_STORAGE") ?: prefs.get("storageRoot", Platform.defaultStorageRoot.path))); private set
    var tree by mutableStateOf(FileStorageTree(storageRoot)); private set
    var games by mutableStateOf<List<GameEntry>>(emptyList()); private set
    var scanning by mutableStateOf(false); private set
    var scanProgress by mutableStateOf(""); private set
    var session by mutableStateOf<GameSession?>(null); private set
    var alert by mutableStateOf<String?>(null)
    var integerScaling by mutableStateOf(prefs.getBoolean("integerScaling", false))
        private set
    var smoothing by mutableStateOf(prefs.getBoolean("smoothing", false))
        private set

    val azahar = AzaharLauncher()

    init { setupTree() }

    private fun setupTree() {
        log.info("存檔資料夾：$storageRoot")
        storageRoot.mkdirs()
        tree = FileStorageTree(storageRoot)
        runCatching { StorageLayout.initialize(tree) }.onFailure { alert = "無法使用存檔資料夾 $storageRoot：${it.message}" }
    }

    fun changeStorageRoot(dir: File) {
        storageRoot = dir
        prefs.put("storageRoot", dir.path)
        setupTree()
    }

    fun changeIntegerScaling(on: Boolean) { integerScaling = on; prefs.putBoolean("integerScaling", on) }
    fun changeSmoothing(on: Boolean) { smoothing = on; prefs.putBoolean("smoothing", on) }

    // ---------- 遊戲庫 ----------

    private fun saveFolders() = prefs.put("romFolders", romFolders.joinToString("\n") { it.path })

    fun addFolders(dirs: List<File>) {
        dirs.filter { it !in romFolders }.forEach { romFolders += it }
        saveFolders()
        rescan()
    }

    fun removeFolder(dir: File) {
        romFolders.remove(dir)
        saveFolders()
        rescan()
    }

    fun rescan() {
        if (scanning) return
        scanning = true
        scanProgress = "掃描中…"
        val folders = romFolders.toList()
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                val files = folders.flatMap { root ->
                    root.walkTopDown().onEnter { !it.name.startsWith(".") }
                        .filter { it.isFile && GameSystem.fromFileName(it.name) != null }.toList()
                }
                val out = ArrayList<GameEntry>()
                files.forEachIndexed { i, f ->
                    if (i % 5 == 0) withContext(Dispatchers.Main) { scanProgress = "辨識遊戲 ${i + 1}/${files.size}…" }
                    identities.identify(f)?.let { out += GameEntry(f, it) }
                }
                identities.save()
                out.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            }
            games = found
            scanning = false
            scanProgress = ""
            log.info("遊戲庫：${found.size} 個遊戲")
        }
    }

    // ---------- 開始遊戲 ----------

    fun play(file: File) {
        val id = identities.identify(file) ?: run { alert = "無法辨識這個檔案：${file.name}"; return }
        identities.save()
        play(GameEntry(file, id))
    }

    fun play(game: GameEntry) {
        if (game.identity.system == GameSystem.N3DS && app.pocketemu.pc.CoreLocator.coreFor(GameSystem.N3DS).backend == app.pocketemu.core.emulation.CoreBackend.EXTERNAL_APP) {
            azahar.launch(game.file, game.identity, tree) { err -> if (err != null) alert = err }
            return
        }
        session?.let {
            if (it.romFile == game.file) return
            it.close()
            session = null
        }
        val s = GameSession(game.file, game.identity, tree)
        if (!s.start()) {
            alert = s.errorMessage ?: "無法開始遊戲"
            return
        }
        session = s
    }

    fun closeSession() {
        session?.close()
        session = null
    }

    // ---------- 備份 ----------

    fun backup(includeStates: Boolean) {
        val bm = BackupManager(tree)
        val path = bm.defaultBackupPath(includeStates)
        runCatching { tree.openWrite(path).use { bm.createBackup(it, includeStates) } }
            .onSuccess { m ->
                alert = "已備份 ${m.files.size} 個檔案到\n$path"
                reveal(tree.file(path).parentFile)
            }
            .onFailure { alert = "備份失敗：${it.message}" }
    }

    fun restore(zip: File) {
        runCatching { zip.inputStream().use { BackupManager(tree).restore(it) } }
            .onSuccess { r -> alert = "還原 ${r.restored.size} 個檔案，略過 ${r.skipped.size} 個（相同或不允許的路徑）。\n被覆蓋的遊戲內存檔已保留為 .bak1。" }
            .onFailure { alert = "還原失敗：${it.message}" }
    }

    fun reveal(dir: File) {
        runCatching { Desktop.getDesktop().open(dir) }.onFailure { alert = "無法開啟資料夾：${it.message}" }
    }

    /** 程式結束前呼叫：寫入存檔 */
    @Synchronized
    fun shutdown() {
        closeSession()
        identities.save()
    }
}
