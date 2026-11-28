package app.pocketemu.external

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import app.pocketemu.core.net.HttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 外部 Azahar（3DS，Vulkan + Turnip）。
 * Azahar 的 EmulationActivity 接受 ACTION_VIEW + content:// + application/octet-stream，
 * 所以可以直接把遊戲庫的 ROM URI（附讀取權限）交給它。
 */
object AzaharLauncher {
    const val PACKAGE = "org.azahar_emu.azahar"
    private const val EMULATION_ACTIVITY = "org.citra.citra_emu.activities.EmulationActivity"
    private const val RELEASES_API = "https://api.github.com/repos/azahar-emu/azahar/releases/latest"

    fun isInstalled(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

    fun installedVersion(context: Context): String? =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0).versionName }.getOrNull()

    /** @return false 表示沒有安裝或無法啟動 */
    fun launch(context: Context, rom: Uri): Boolean {
        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(rom, "application/octet-stream")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val attempts = listOf(
            Intent(base).setClassName(PACKAGE, EMULATION_ACTIVITY),
            Intent(base).setPackage(PACKAGE),
        )
        for (i in attempts) {
            try { context.startActivity(i); return true } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
        }
        return false
    }

    fun openApp(context: Context): Boolean {
        val i = context.packageManager.getLaunchIntentForPackage(PACKAGE) ?: return false
        context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    data class Release(val tag: String, val apkName: String, val url: String, val size: Long)

    /** 官方 GitHub 最新版（vanilla 版：功能完整，非 Google Play 版） */
    fun latestRelease(http: HttpClient): Release {
        val json = JSONObject(http.getText(RELEASES_API))
        val assets: JSONArray = json.getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.getString("name")
            if (name.startsWith("azahar-android-vanilla") && name.endsWith(".apk")) {
                return Release(json.getString("tag_name"), name, a.getString("browser_download_url"), a.optLong("size"))
            }
        }
        error("最新版（${json.optString("tag_name")}）沒有 Android vanilla APK")
    }

    /** 下載到快取（IO 執行緒） */
    fun download(context: Context, http: HttpClient, release: Release, progress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "apk").apply { mkdirs() }
        val target = File(dir, release.apkName)
        if (target.length() == release.size && release.size > 0) return target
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
