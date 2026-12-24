package app.pocketemu

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.pocketemu.core.cheats.Cheat
import app.pocketemu.core.cheats.CheatCandidate
import app.pocketemu.core.cheats.CheatFinder
import app.pocketemu.core.cheats.CheatFile
import app.pocketemu.core.gpu.DriverCatalog
import app.pocketemu.core.gpu.DriverChoice
import app.pocketemu.core.gpu.DriverPackage
import app.pocketemu.core.gpu.DriverRecommendation
import app.pocketemu.core.gpu.DriverRecommender
import app.pocketemu.core.gpu.GpuFamily
import app.pocketemu.core.gpu.GpuInfo
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.net.UrlConnectionHttpClient
import app.pocketemu.core.rom.GameIdentifier
import app.pocketemu.core.rom.GameIdentity
import app.pocketemu.core.storage.BackupManager
import app.pocketemu.core.storage.RestoreReport
import app.pocketemu.core.storage.StorageLayout
import app.pocketemu.core.storage.writeText
import app.pocketemu.device.AndroidGpuProbe
import app.pocketemu.external.ExternalEmulator
import app.pocketemu.external.ExternalEmulators
import app.pocketemu.library.RomEntry
import app.pocketemu.library.RomFolderStore
import app.pocketemu.library.RomScanner
import app.pocketemu.rom.UriRomSource
import app.pocketemu.storage.StorageRootStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class DeviceState(
    val info: GpuInfo? = null,
    val recommendations: List<DriverRecommendation> = emptyList(),
    val loadingDrivers: Boolean = false,
    /** 推薦的驅動選擇 → 實際挑到的驅動包 */
    val bestPackages: Map<DriverChoice.Turnip, DriverPackage?> = emptyMap(),
    val installedDrivers: List<String> = emptyList(),
    val message: String? = null,
)

data class LibraryState(
    val folderUri: Uri? = null,
    val roms: List<RomEntry> = emptyList(),
    val scanning: Boolean = false,
    /** 已安裝的外部模擬器 → 版本 */
    val external: Map<ExternalEmulator, String> = emptyMap(),
    /** 下載進度（%）；0 表示大小未知，null 表示沒有在下載 */
    val downloading: Int? = null,
    val externalMessage: String? = null,
    val message: String? = null,
)

data class StorageState(
    val rootUri: Uri? = null,
    val busy: Boolean = false,
    val message: String? = null,
)

data class CheatState(
    val busy: Boolean = false,
    val identity: GameIdentity? = null,
    val candidates: List<CheatCandidate> = emptyList(),
    val cheats: List<Cheat> = emptyList(),
    val message: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val http = UrlConnectionHttpClient(userAgent = "PocketEmu/${BuildConfigCompat.versionName(app)}")
    private val rootStore = StorageRootStore(app)
    private val cheatFinder = CheatFinder(http)
    private val driverCatalog = DriverCatalog(http)
    private val driverDir = File(app.filesDir, "drivers").apply { mkdirs() }

    private val _device = MutableStateFlow(DeviceState())
    val device: StateFlow<DeviceState> = _device
    private val _storage = MutableStateFlow(StorageState(rootUri = rootStore.rootUri))
    val storage: StateFlow<StorageState> = _storage
    private val _cheat = MutableStateFlow(CheatState())
    val cheat: StateFlow<CheatState> = _cheat
    private val romFolderStore = RomFolderStore(app)
    private val _library = MutableStateFlow(LibraryState(folderUri = romFolderStore.folderUri))
    val library: StateFlow<LibraryState> = _library

    init {
        refreshExternal()
        romFolderStore.folderUri?.let { scanRoms() }
        viewModelScope.launch {
            val info = withContext(Dispatchers.Default) { AndroidGpuProbe.probe(getApplication()) }
            _device.update {
                it.copy(
                    info = info,
                    recommendations = DriverRecommender.recommendAll(info),
                    installedDrivers = driverDir.list()?.sorted().orEmpty(),
                )
            }
        }
    }

    // ---------- 驅動 ----------

    /** 所有建議（主要 + 進階選項）中需要的 Turnip 驅動 */
    private fun wantedTurnips(): List<DriverChoice.Turnip> =
        _device.value.recommendations.flatMap { listOfNotNull(it.driver as? DriverChoice.Turnip, it.optional as? DriverChoice.Turnip) }
            .distinct()

    fun refreshDriverCatalog() {
        val info = _device.value.info ?: return
        val adreno = GpuFamily.parse(info.glRenderer) as? GpuFamily.Adreno
        if (adreno == null) {
            _device.update { it.copy(message = "此 GPU 不是 Adreno，不需要 Turnip 驅動，直接使用系統驅動即可。") }
            return
        }
        _device.update { it.copy(loadingDrivers = true, message = null) }
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val pkgs = driverCatalog.fetch()
                    wantedTurnips().associateWith { driverCatalog.pickBest(pkgs, it, adreno.model, AndroidGpuProbe.isSamsung) }
                }
            }
            _device.update {
                result.fold(
                    { best -> it.copy(loadingDrivers = false, bestPackages = best, message = if (best.isEmpty()) "目前的建議不需要自訂驅動。" else null) },
                    { e -> it.copy(loadingDrivers = false, message = "查詢失敗：${e.message}") },
                )
            }
        }
    }

    /**
     * 下載到 App 內部 filesDir/drivers/。libadrenotools 只能從 App 私有目錄載入驅動，
     * 所以驅動不放在使用者資料夾。實際載入由原生層（AzaharCore）處理。
     */
    fun downloadDriver(pkg: DriverPackage) {
        _device.update { it.copy(loadingDrivers = true, message = null) }
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val target = File(driverDir, pkg.assetName)
                    val tmp = File(driverDir, pkg.assetName + ".part")
                    http.download(pkg.downloadUrl) { input -> tmp.outputStream().use { input.copyTo(it) } }
                    check(tmp.renameTo(target)) { "無法儲存驅動" }
                    // 同時複製到使用者資料夾 drivers/，方便在 Azahar 的「GPU 驅動管理」中選取安裝
                    rootStore.openTree()?.let { tree ->
                        runCatching { tree.openWrite("${StorageLayout.DRIVERS}/${pkg.assetName}").use { out -> target.inputStream().use { it.copyTo(out) } } }
                    }
                    target
                }
            }
            _device.update {
                it.copy(
                    loadingDrivers = false,
                    installedDrivers = driverDir.list()?.filterNot { n -> n.endsWith(".part") }?.sorted().orEmpty(),
                    message = result.fold({ f -> "已下載 ${f.name}（${f.length() / 1024} KB）" }, { e -> "下載失敗：${e.message}" }),
                )
            }
        }
    }

    // ---------- 遊戲庫 ----------

    fun onRomFolderPicked(uri: Uri) {
        romFolderStore.setFolder(uri)
        _library.update { it.copy(folderUri = uri) }
        scanRoms()
    }

    fun scanRoms() {
        val folder = romFolderStore.folderUri ?: return
        _library.update { it.copy(scanning = true, message = null) }
        viewModelScope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { RomScanner.scan(getApplication(), folder) } }
            _library.update {
                r.fold({ list -> it.copy(scanning = false, roms = list, message = if (list.isEmpty()) "這個資料夾（含 4 層子資料夾）裡沒有找到 ROM" else null) },
                    { e -> it.copy(scanning = false, message = "掃描失敗：${e.message}") })
            }
        }
    }

    fun refreshExternal() {
        val map = ExternalEmulator.entries.mapNotNull { e -> ExternalEmulators.installedVersion(getApplication(), e)?.let { e to it } }.toMap()
        _library.update { it.copy(external = map) }
    }

    fun launchExternal(e: ExternalEmulator, uri: Uri) {
        if (!ExternalEmulators.launch(getApplication(), e, uri)) _library.update { it.copy(message = "無法啟動 ${e.displayName}，請確認已安裝。") }
    }

    fun installExternal(e: ExternalEmulator) {
        e.website?.let { site ->
            runCatching { getApplication<Application>().startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(site)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return
        }
        _library.update { it.copy(downloading = 0, externalMessage = "查詢 ${e.displayName} 最新版…") }
        viewModelScope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val rel = ExternalEmulators.latestRelease(http, e)!!
                    _library.update { it.copy(externalMessage = "下載 ${e.displayName} ${rel.tag}…") }
                    ExternalEmulators.download(getApplication(), http, rel) { p -> _library.update { it.copy(downloading = p) } } to rel
                }
            }
            r.onSuccess { (apk, rel) ->
                _library.update { it.copy(downloading = null, externalMessage = "${e.displayName} ${rel.tag} 下載完成，請在系統畫面確認安裝。") }
                runCatching { ExternalEmulators.install(getApplication(), apk) }
                    .onFailure { x -> _library.update { it.copy(externalMessage = "無法開啟安裝程式：${x.message}") } }
            }.onFailure { x -> _library.update { it.copy(downloading = null, externalMessage = "下載失敗：${x.message}") } }
        }
    }

    // ---------- 存檔資料夾 ----------

    fun onStorageRootPicked(uri: Uri) = storageTask("資料夾已設定，並建立了 saves/、states/、cheats/、backups/") {
        rootStore.setRoot(uri)
        StorageLayout.initialize(rootStore.openTree()!!)
        _storage.update { it.copy(rootUri = uri) }
    }

    fun backupNow(includeStates: Boolean) {
        storageTask(null) {
            val tree = rootStore.openTree() ?: error("請先選擇存檔資料夾")
            val bm = BackupManager(tree)
            val path = bm.defaultBackupPath(includeStates)
            val manifest = tree.openWrite(path).use { bm.createBackup(it, includeStates) }
            _storage.update { it.copy(message = "已備份 ${manifest.files.size} 個檔案 → $path") }
        }
    }

    fun restoreFrom(zip: Uri) {
        storageTask(null) {
            val tree = rootStore.openTree() ?: error("請先選擇存檔資料夾")
            val report: RestoreReport = getApplication<Application>().contentResolver.openInputStream(zip)!!.use {
                BackupManager(tree).restore(it)
            }
            _storage.update {
                it.copy(message = "還原 ${report.restored.size} 個檔案，略過 ${report.skipped.size} 個（內容相同或已有即時存檔）。若有覆蓋既有存檔，舊版本會保留為 .bak1")
            }
        }
    }

    private fun storageTask(successMessage: String?, block: suspend () -> Unit) {
        _storage.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { block() } }
            _storage.update {
                it.copy(busy = false, message = r.fold({ _ -> successMessage ?: it.message }, { e -> "失敗：${e.message}" }))
            }
        }
    }

    // ---------- 金手指 ----------

    fun onRomPicked(uri: Uri) {
        _cheat.value = CheatState(busy = true, message = "辨識 ROM 中…")
        viewModelScope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val id = UriRomSource(getApplication(), uri).use { GameIdentifier.identify(it) }
                        ?: error("無法辨識這個檔案（支援 .nes/.fds/.sfc/.smc/.gb/.gbc/.gba/.nds/.3ds/.cci/.cxi/.iso/.rvz/.wbfs）")
                    _cheat.update { it.copy(identity = id, message = "搜尋金手指資料庫…") }
                    id to cheatFinder.findCandidates(id)
                }
            }
            _cheat.update {
                r.fold(
                    { (id, c) -> it.copy(busy = false, identity = id, candidates = c, message = if (c.isEmpty()) "資料庫中找不到這款遊戲的金手指，可以改用記憶體搜尋。" else "找到 ${c.size} 個候選") },
                    { e -> it.copy(busy = false, message = "失敗：${e.message}") },
                )
            }
        }
    }

    fun downloadCheats(candidate: CheatCandidate) {
        _cheat.update { it.copy(busy = true, message = "下載中…") }
        viewModelScope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { cheatFinder.download(candidate) } }
            _cheat.update {
                r.fold({ c -> it.copy(busy = false, cheats = c, message = "${c.size} 個金手指，勾選後按「儲存」") },
                    { e -> it.copy(busy = false, message = "下載失敗：${e.message}") })
            }
        }
    }

    fun toggleCheat(index: Int) = _cheat.update { s ->
        s.copy(cheats = s.cheats.mapIndexed { i, c -> if (i == index) c.copy(enabled = !c.enabled) else c })
    }

    fun saveCheats() {
        val s = _cheat.value
        val id = s.identity ?: return
        viewModelScope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val tree = rootStore.openTree() ?: error("請先在「存檔」分頁選擇資料夾")
                    val path = StorageLayout.cheatFile(id)
                    tree.writeText(path, CheatFile.write(id.system, s.cheats))
                    path
                }
            }
            _cheat.update { it.copy(message = r.fold({ p -> "已儲存到 $p" }, { e -> "儲存失敗：${e.message}" })) }
        }
    }
}

private object BuildConfigCompat {
    fun versionName(app: Application): String =
        runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "dev"
}
