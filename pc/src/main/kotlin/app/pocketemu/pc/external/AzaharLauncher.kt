package app.pocketemu.pc.external

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketemu.core.net.UrlConnectionHttpClient
import app.pocketemu.core.rom.GameIdentity
import app.pocketemu.core.storage.StorageLayout
import app.pocketemu.core.storage.StorageTree
import app.pocketemu.core.storage.readBytes
import app.pocketemu.pc.Os
import app.pocketemu.pc.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.util.logging.Logger
import java.util.prefs.Preferences
import java.util.zip.ZipInputStream

private val log = Logger.getLogger("azahar")

/**
 * 3DS 交給 Azahar（開源 3DS 模擬器）執行，與 Android / Mac 版的做法相同：
 * 偵測已安裝的 Azahar、從 GitHub Releases 下載官方版、帶 ROM 開啟、同步金手指。
 */
class AzaharLauncher {
    private val prefs = Preferences.userRoot().node("app/pocketemu/pc/azahar")
    private val http = UrlConnectionHttpClient(userAgent = "PocketEmu-PC")
    private val scope = MainScope()

    var downloading by mutableStateOf(false); private set
    var progress by mutableStateOf(""); private set
    /** 尚未安裝時，等使用者確認要下載的遊戲 */
    var pendingInstall by mutableStateOf<Pending?>(null); private set
    /** 用來觸發 UI 重新讀取 [installed] */
    var revision by mutableStateOf(0); private set

    class Pending(val rom: File, val identity: GameIdentity, val tree: StorageTree, val onError: (String?) -> Unit)

    /** PocketEmu 自己下載的 Azahar 放在這裡 */
    private val managedDir = File(Platform.appData, "azahar")

    /** 使用者在設定裡手動指定的執行檔 */
    var customPath: String?
        get() = prefs.get("path", null)
        set(v) { if (v == null) prefs.remove("path") else prefs.put("path", v); revision++ }

    /** 找到的 Azahar 執行檔（Windows：azahar.exe；macOS：Azahar.app；Linux：AppImage 或 azahar） */
    val installed: File?
        get() {
            customPath?.let(::File)?.takeIf { it.exists() }?.let { return it }
            val home = System.getProperty("user.home")
            val candidates = when (Platform.os) {
                Os.WINDOWS -> listOfNotNull(
                    findExe(managedDir),
                    System.getenv("ProgramFiles")?.let { File(it, "Azahar/azahar.exe") },
                    System.getenv("LOCALAPPDATA")?.let { File(it, "Programs/Azahar/azahar.exe") },
                    System.getenv("LOCALAPPDATA")?.let { File(it, "Azahar/azahar.exe") },
                )
                Os.MAC -> listOf(File("/Applications/Azahar.app"), File(home, "Applications/Azahar.app"), File(managedDir, "Azahar.app"))
                Os.LINUX -> listOf(File(managedDir, "azahar.AppImage"), File("/usr/bin/azahar"), File("/usr/local/bin/azahar"))
            }
            return candidates.firstOrNull { it.exists() }
        }

    private fun findExe(dir: File): File? =
        dir.takeIf { it.isDirectory }?.walkTopDown()?.maxDepth(3)?.firstOrNull { it.isFile && it.name.equals("azahar.exe", true) }

    /** Azahar 的使用者資料夾（金手指放在 cheats/<TitleID>.txt） */
    fun userDirectory(): File {
        val home = System.getProperty("user.home")
        return when (Platform.os) {
            Os.WINDOWS -> {
                // 可攜模式：執行檔旁邊有 user/ 資料夾
                installed?.parentFile?.let { File(it, "user") }?.takeIf { it.isDirectory }
                    ?: File(System.getenv("APPDATA") ?: "$home/AppData/Roaming", "Azahar")
            }
            Os.MAC -> File(home, "Library/Application Support/Azahar")
            Os.LINUX -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "azahar-emu")
        }
    }

    fun launch(rom: File, identity: GameIdentity, tree: StorageTree, onError: (String?) -> Unit) {
        val app = installed ?: run {
            pendingInstall = Pending(rom, identity, tree, onError)
            return
        }
        syncCheats(identity, tree)
        try {
            val cmd = when (Platform.os) {
                Os.MAC -> listOf("open", "-a", app.path, "--args", rom.path)
                else -> listOf(app.path, rom.path)
            }
            ProcessBuilder(cmd).directory(app.parentFile).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            onError(null)
        } catch (e: Exception) {
            onError("無法開啟 Azahar：${e.message}")
        }
    }

    fun cancelInstall() { pendingInstall = null }

    /** 使用者同意下載：安裝完成後繼續開啟遊戲 */
    fun confirmInstall() {
        val p = pendingInstall ?: return
        pendingInstall = null
        scope.launch {
            try {
                install()
                launch(p.rom, p.identity, p.tree, p.onError)
            } catch (e: Exception) {
                log.warning("Azahar 安裝失敗：$e")
                p.onError("Azahar 安裝失敗：${e.message}")
            }
        }
    }

    /** PocketEmu 的 3ds/cheats/<TitleID>.txt → Azahar 的 cheats/（格式相同，都是 Gateway） */
    private fun syncCheats(identity: GameIdentity, tree: StorageTree) {
        val titleId = identity.titleId ?: return
        val path = StorageLayout.cheatFile(identity)
        if (!tree.exists(path)) return
        runCatching {
            val dir = File(userDirectory(), "cheats").apply { mkdirs() }
            File(dir, "$titleId.txt").writeBytes(tree.readBytes(path))
        }.onFailure { log.warning("金手指同步失敗：$it") }
    }

    /** 從 GitHub Releases 下載官方最新版 */
    suspend fun install(): File {
        downloading = true
        try {
            progress = "查詢最新版本…"
            val (tag, name, url) = withContext(Dispatchers.IO) { pickAsset() }
            progress = "下載 Azahar $tag…"
            log.info("下載 $name")
            val result = withContext(Dispatchers.IO) {
                val tmp = Files.createTempFile("azahar", name.substringAfterLast('.', "bin")).toFile()
                try {
                    http.download(url) { input -> tmp.outputStream().use { input.copyTo(it) } }
                    withContext(Dispatchers.Main) { progress = "安裝中…" }
                    installFrom(tmp, name)
                } finally {
                    tmp.delete()
                }
            }
            revision++
            log.info("Azahar 已安裝：$result")
            return result
        } finally {
            downloading = false
            progress = ""
        }
    }

    private fun pickAsset(): Triple<String, String, String> {
        val release = Json.parseToJsonElement(http.getText(RELEASES_API)).jsonObject
        val tag = release["tag_name"]?.jsonPrimitive?.content ?: "?"
        val assets = release["assets"]?.jsonArray.orEmpty().map {
            val o = it.jsonObject
            o["name"]!!.jsonPrimitive.content to o["browser_download_url"]!!.jsonPrimitive.content
        }
        val wanted: (String) -> Boolean = when (Platform.os) {
            // 可攜式 zip（不需要系統管理員權限）；不要 libretro 版
            Os.WINDOWS -> { n -> n.startsWith("azahar-windows-msvc") && n.endsWith(".zip") }
            Os.MAC -> { n -> n.startsWith("azahar-macos-universal") && n.endsWith(".zip") }
            Os.LINUX -> { n -> n.endsWith(".AppImage") }
        }
        val (name, url) = assets.firstOrNull { wanted(it.first) } ?: error("最新版（$tag）沒有這個平台的版本")
        return Triple(tag, name, url)
    }

    private fun installFrom(download: File, name: String): File {
        managedDir.mkdirs()
        return when (Platform.os) {
            Os.LINUX -> File(managedDir, "azahar.AppImage").also { download.copyTo(it, overwrite = true); it.setExecutable(true) }
            Os.WINDOWS -> {
                val dest = File(managedDir, name.removeSuffix(".zip"))
                dest.deleteRecursively()
                unzipSafely(download, dest)
                findExe(dest) ?: error("壓縮檔裡找不到 azahar.exe")
            }
            Os.MAC -> {
                val work = Files.createTempDirectory("azahar").toFile()
                try {
                    // ditto 會保留 .app 的權限與符號連結
                    val p = ProcessBuilder("/usr/bin/ditto", "-x", "-k", download.path, work.path).start()
                    check(p.waitFor() == 0) { "解壓縮失敗" }
                    val app = work.walkTopDown().firstOrNull { it.isDirectory && it.name.endsWith(".app") && it.name.contains("azahar", true) }
                        ?: error("壓縮檔裡找不到 Azahar.app")
                    val dest = File(managedDir, "Azahar.app")
                    dest.deleteRecursively()
                    check(app.renameTo(dest) || run { app.copyRecursively(dest); true })
                    dest
                } finally {
                    work.deleteRecursively()
                }
            }
        }
    }

    companion object {
        private const val RELEASES_API = "https://api.github.com/repos/azahar-emu/azahar/releases/latest"

        /** 解壓縮並拒絕跳出目的資料夾的路徑（zip slip） */
        fun unzipSafely(zip: File, dest: File) {
            val root = dest.canonicalFile
            ZipInputStream(zip.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val out = File(root, e.name).canonicalFile
                    require(out.path == root.path || out.path.startsWith(root.path + File.separator)) { "壓縮檔含有不安全的路徑：${e.name}" }
                    if (e.isDirectory) out.mkdirs()
                    else { out.parentFile.mkdirs(); out.outputStream().use { z.copyTo(it) } }
                }
            }
        }
    }
}
