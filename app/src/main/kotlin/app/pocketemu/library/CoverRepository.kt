package app.pocketemu.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.util.LruCache
import app.pocketemu.core.covers.CoverCache
import app.pocketemu.core.covers.CoverFinder
import app.pocketemu.core.covers.EmbeddedIcon
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.net.UrlConnectionHttpClient
import app.pocketemu.core.rom.GameIdentifier
import app.pocketemu.rom.UriRomSource
import app.pocketemu.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 遊戲封面。優先順序：使用者自選 → 已下載 → libretro-thumbnails 線上封面 → 遊戲檔內嵌圖示。
 * 都縮成小圖存在 App 內部，離線時也看得到。
 */
class CoverRepository private constructor(private val context: Context) {
    private val dir = File(context.filesDir, "covers").apply { mkdirs() }
    private val memory = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val gate = Semaphore(3)
    private val _version = MutableStateFlow(0)
    /** 自訂封面變更時遞增，讓畫面重新載入 */
    val version: StateFlow<Int> = _version

    private val finder = CoverFinder(UrlConnectionHttpClient(), object : CoverCache {
        private val d = File(context.cacheDir, "cover-index").apply { mkdirs() }
        override fun read(key: String): String? = File(d, key)
            .takeIf { it.isFile && System.currentTimeMillis() - it.lastModified() < TimeUnit.DAYS.toMillis(30) }?.readText()
        override fun write(key: String, text: String) {
            val tmp = File(d, "$key.part"); tmp.writeText(text); tmp.renameTo(File(d, key))
        }
    })

    private fun key(rom: RomEntry) = MessageDigest.getInstance("SHA-1").digest(rom.uri.toString().toByteArray())
        .joinToString("") { "%02x".format(it) }

    suspend fun load(rom: RomEntry): Bitmap? {
        val k = key(rom)
        memory.get(k)?.let { return it }
        return withContext(Dispatchers.IO) {
            listOf("$k.custom", k).firstNotNullOfOrNull { decode(File(dir, it)) }?.also { memory.put(k, it) }
                ?: gate.withPermit { fetch(rom, k) }
        }
    }

    private fun decode(f: File): Bitmap? = if (f.isFile) BitmapFactory.decodeFile(f.path) else null

    private fun fetch(rom: RomEntry, k: String): Bitmap? {
        val miss = File(dir, "$k.none")
        val recentlyMissed = miss.exists() && System.currentTimeMillis() - miss.lastModified() < TimeUnit.DAYS.toMillis(7)
        if (AppSettings.get(context).onlineCovers.value && !recentlyMissed) {
            runCatching {
                finder.find(rom.system, rom.title) {
                    // NDS / 3DS / 光碟靠檔頭的遊戲代碼就夠，不為了封面讀完整個大檔
                    val small = rom.system.ordinal <= GameSystem.GBA.ordinal
                    UriRomSource(context, rom.uri).use { GameIdentifier.identify(it, computeCrc = small) }
                }?.let { finder.download(rom.system, it) }
            }.onSuccess { png ->
                val bmp = png?.let(::decodeSmall)
                if (bmp != null) return store(bmp, k)
                miss.writeText("")
            }.onFailure { Log.w("PocketEmu", "封面下載失敗：${it.message}") } // 網路問題不記為「沒有封面」
        }
        val icon = runCatching { embedded(rom) }.getOrNull() ?: return null
        memory.put(k, icon) // 內嵌圖示只放記憶體，之後連上網仍會換成封面
        return icon
    }

    private fun embedded(rom: RomEntry): Bitmap? {
        if (rom.system !in setOf(GameSystem.NDS, GameSystem.N3DS, GameSystem.SWITCH)) return null
        val icon = UriRomSource(context, rom.uri).use {
            when (rom.system) { GameSystem.NDS -> EmbeddedIcon.nds(it); GameSystem.N3DS -> EmbeddedIcon.n3ds(it); else -> EmbeddedIcon.nro(it) }
        }
        return when (icon) {
            is EmbeddedIcon.Pixels -> Bitmap.createBitmap(icon.argb, icon.width, icon.height, Bitmap.Config.ARGB_8888)
                .let { Bitmap.createScaledBitmap(it, icon.width * 4, icon.height * 4, false) }
            is EmbeddedIcon.Encoded -> decodeSmall(icon.bytes)
            null -> null
        }
    }

    private fun decodeSmall(data: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        if (o.outWidth <= 0) return null
        var sample = 1
        while (o.outWidth / (sample * 2) >= WIDTH) sample *= 2
        val b = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return if (b.width <= WIDTH) b else Bitmap.createScaledBitmap(b, WIDTH, maxOf(1, b.height * WIDTH / b.width), true)
    }

    private fun store(b: Bitmap, name: String): Bitmap {
        val tmp = File(dir, "$name.part")
        tmp.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        tmp.renameTo(File(dir, name))
        memory.put(name.removeSuffix(".custom"), b)
        return b
    }

    suspend fun setCustom(rom: RomEntry, image: Uri): Boolean = withContext(Dispatchers.IO) {
        val data = runCatching { context.contentResolver.openInputStream(image)?.use { it.readBytes() } }.getOrNull()
        val bmp = data?.let(::decodeSmall) ?: return@withContext false
        store(bmp, key(rom) + ".custom")
        _version.update { it + 1 }
        true
    }

    companion object {
        private const val WIDTH = 256
        @Volatile private var instance: CoverRepository? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: CoverRepository(context.applicationContext).also { instance = it } }
    }
}
