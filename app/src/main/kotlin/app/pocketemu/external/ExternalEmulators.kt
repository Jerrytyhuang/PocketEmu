package app.pocketemu.external

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.net.HttpClient
import app.pocketemu.core.cheats.SwitchCheats
import app.pocketemu.settings.AppSettings
import org.json.JSONObject
import java.io.File

/**
 * 外部模擬器。都能直接接收遊戲庫的 content:// URI（附讀取權限）：
 *  - Azahar / Eden：EmulationActivity + ACTION_VIEW + application/octet-stream
 *  - Dolphin：MainActivity 讀取 intent.data
 */
enum class ExternalEmulator(
    val displayName: String,
    val systems: Set<GameSystem>,
    /** 依優先順序；同一個 App 的不同版本 */
    val packages: List<String>,
    val activity: String,
    val description: String,
    /** App 內不提供下載時的官方網站 */
    val website: String? = null,
) {
    AZAHAR(
        "Azahar", setOf(GameSystem.N3DS), listOf("org.azahar_emu.azahar"),
        "org.citra.citra_emu.activities.EmulationActivity", "3DS，支援 Vulkan 與 Turnip，效能通常比內建核心好很多。",
    ),
    DOLPHIN(
        "Dolphin", setOf(GameSystem.GC, GameSystem.WII), listOf("org.dolphinemu.dolphinemu"),
        "org.dolphinemu.dolphinemu.ui.main.MainActivity", "GameCube / Wii 已有內建核心；內建太慢或畫面有錯時，可改用獨立版（支援 Vulkan）。",
    ),
    EDEN(
        "Eden", setOf(GameSystem.SWITCH),
        listOf("dev.eden.eden_emulator", "dev.eden.eden_emulator.nightly", "dev.legacy.eden_emulator", "com.miHoYo.Yuanshen"),
        "org.yuzu.yuzu_emu.activities.EmulationActivity",
        "Nintendo Switch。請自行從官方網站安裝，並在 Eden 裡匯入你自己主機的金鑰與韌體。",
        website = "https://eden-emu.dev",
    );

    companion object {
        fun forSystem(s: GameSystem): ExternalEmulator? = entries.firstOrNull { s in it.systems }
    }
}

object ExternalEmulators {
    /** 私人版本把 Eden 編進 App（以 :eden 行程執行），這時不需要另外安裝 */
    val embeddedEdenVersion: String? by lazy {
        runCatching { Class.forName("org.yuzu.yuzu_emu.BuildConfig").getField("VERSION_NAME").get(null) as String }.getOrNull()
    }

    fun isEmbedded(e: ExternalEmulator) = e == ExternalEmulator.EDEN && embeddedEdenVersion != null

    /** 內建 Eden 的主畫面：安裝金鑰、韌體、GPU 驅動與調整設定 */
    fun openEmbeddedEden(c: Context) {
        c.startActivity(Intent().setClassName(c.packageName, "org.yuzu.yuzu_emu.ui.main.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---------- 內建 Eden 的金手指 ----------

    private fun edenCheatFile(c: Context, titleId: String) = File(checkNotNull(c.getExternalFilesDir(null)), SwitchCheats.relativePath(titleId))

    fun readEdenCheats(c: Context, titleId: String): String = runCatching { edenCheatFile(c, titleId).readText() }.getOrDefault("")

    /** 空白 = 移除 */
    fun writeEdenCheats(c: Context, titleId: String, text: String) {
        val f = edenCheatFile(c, titleId)
        if (text.isBlank()) { f.delete(); return }
        f.parentFile?.mkdirs()
        f.writeText(text.replace("\r", "").trim() + "\n")
    }

    /** 檢查 Activity 而不只是套件：com.miHoYo.Yuanshen 也是原神的套件名稱，不能誤認 */
    private fun installedPackage(c: Context, e: ExternalEmulator): String? = if (isEmbedded(e)) c.packageName else e.packages.firstOrNull {
        runCatching { c.packageManager.getActivityInfo(ComponentName(it, e.activity), 0) }.isSuccess
    }

    fun installedVersion(c: Context, e: ExternalEmulator): String? = if (isEmbedded(e)) "內建 $embeddedEdenVersion" else installedPackage(c, e)?.let {
        runCatching { c.packageManager.getPackageInfo(it, 0).versionName }.getOrNull() ?: "?"
    }

    /** @return false 表示沒有安裝或無法啟動 */
    fun launch(c: Context, e: ExternalEmulator, rom: Uri): Boolean {
        val pkg = installedPackage(c, e) ?: return false
        // Dolphin 的 MainActivity 會馬上結束，跟著 intent 給的權限可能一起失效，所以另外明確授權
        runCatching { c.grantUriPermission(pkg, rom, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val i = Intent(Intent.ACTION_VIEW).setClassName(pkg, e.activity)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (e == ExternalEmulator.DOLPHIN) i.setData(rom).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        else i.setDataAndType(rom, "application/octet-stream")
        if (isEmbedded(e)) i.putExtra(EdenFocusProvider.EXTRA_FOCUS, AppSettings.get(c).focusMode.value)
        return runCatching { c.startActivity(i) }.isSuccess
    }

    data class Release(val tag: String, val apkName: String, val url: String, val size: Long)

    /** 官方最新版；null 表示這個模擬器只能從官方網站安裝 */
    fun latestRelease(http: HttpClient, e: ExternalEmulator): Release? = when (e) {
        ExternalEmulator.AZAHAR -> {
            val json = JSONObject(http.getText("https://api.github.com/repos/azahar-emu/azahar/releases/latest"))
            val assets = json.getJSONArray("assets")
            (0 until assets.length()).map(assets::getJSONObject)
                .firstOrNull { it.getString("name").let { n -> n.startsWith("azahar-android-vanilla") && n.endsWith(".apk") } }
                ?.let { Release(json.getString("tag_name"), it.getString("name"), it.getString("browser_download_url"), it.optLong("size")) }
                ?: error("最新版（${json.optString("tag_name")}）沒有 Android vanilla APK")
        }
        ExternalEmulator.DOLPHIN -> {
            val json = JSONObject(http.getText("https://dolphin-emu.org/update/latest/beta/"))
            val a = json.getJSONArray("artifacts")
            val url = (0 until a.length()).map(a::getJSONObject).firstOrNull { it.getString("system") == "Android" }?.getString("url")
                ?: error("最新版沒有 Android APK")
            check(url.startsWith("https://dl.dolphin-emu.org/")) { "下載網址不是官方網域：$url" }
            Release(json.getString("shortrev"), url.substringAfterLast('/'), url, 0)
        }
        ExternalEmulator.EDEN -> null
    }

    /** 下載到快取（IO 執行緒） */
    fun download(context: Context, http: HttpClient, release: Release, progress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "apk").apply { mkdirs() }
        val target = File(dir, release.apkName)
        if (target.isFile && (release.size == 0L || target.length() == release.size)) return target
        dir.listFiles()?.forEach { it.delete() }
        val tmp = File(dir, release.apkName + ".part")
        http.download(release.url) { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (release.size > 0) progress((done * 100 / release.size).toInt())
                }
            }
        }
        check(tmp.renameTo(target)) { "無法儲存 APK" }
        return target
    }

    /** 交給系統安裝程式（第一次會要求允許「安裝不明來源應用程式」） */
    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
