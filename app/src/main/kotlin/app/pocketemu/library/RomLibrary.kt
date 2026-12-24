package app.pocketemu.library

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.DiscHeader
import app.pocketemu.core.rom.GameIdentifier
import app.pocketemu.core.rom.SwitchFile
import app.pocketemu.core.rom.GameIdentity
import app.pocketemu.rom.UriRomSource
import org.json.JSONObject

data class RomEntry(val uri: Uri, val name: String, val size: Long, val system: GameSystem) {
    val title: String get() = name.substringBeforeLast('.')
}

/** 遊戲資料夾（唯讀權限即可）。與存檔資料夾分開，ROM 可以放在任何地方。 */
class RomFolderStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    val folderUri: Uri?
        get() = prefs.getString("rom_folder", null)?.let(Uri::parse)?.takeIf { uri ->
            context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        }

    fun setFolder(uri: Uri) {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit { putString("rom_folder", uri.toString()) }
    }
}

object RomScanner {
    /**
     * 直接用 DocumentsContract 查詢（比 DocumentFile.listFiles 快很多）。
     * 最多往下 [maxDepth] 層，例如 ROMs/GBA/xxx.gba。
     */
    fun scan(context: Context, treeUri: Uri, maxDepth: Int = 4): List<RomEntry> {
        val out = mutableListOf<RomEntry>()
        walk(context, treeUri, DocumentsContract.getTreeDocumentId(treeUri), 0, maxDepth, out)
        return out.sortedWith(compareBy<RomEntry> { it.system.ordinal }.thenBy { it.name.lowercase() })
    }

    private fun walk(context: Context, tree: Uri, docId: String, depth: Int, maxDepth: Int, out: MutableList<RomEntry>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        context.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (depth < maxDepth && !name.startsWith(".")) walk(context, tree, id, depth + 1, maxDepth, out)
                    continue
                }
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                val system = classify(context, uri, name) ?: continue
                out += RomEntry(uri, name, c.getLong(3), system)
            }
        }
    }

    /** 多數主機看副檔名就好；GameCube / Wii 共用的光碟格式要讀檔頭，Switch 的更新檔與 DLC 不列出 */
    private fun classify(context: Context, uri: Uri, name: String): GameSystem? {
        val byName = GameSystem.fromFileName(name) ?: return null
        if (byName == GameSystem.SWITCH) return byName.takeIf { SwitchFile.isBaseGame(name) }
        if (!GameSystem.isAmbiguousDisc(name)) return byName
        return runCatching { UriRomSource(context, uri).use { DiscHeader.read(it)?.system } }.getOrNull()
    }
}

/**
 * 快取 ROM 辨識結果（NDS 動輒數百 MB，每次開遊戲都算 CRC 太慢）。以 URI + 檔案大小為鍵。
 */
class IdentityCache(private val context: Context) {
    private val prefs = context.getSharedPreferences("identity_cache", Context.MODE_PRIVATE)

    fun getOrIdentify(uri: Uri): GameIdentity {
        UriRomSource(context, uri).use { rom ->
            // 加上修改時間：同一路徑、同樣大小但內容換過的檔案（例如改版 ROM）要重新辨識
            val modified = runCatching { androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)?.lastModified() }.getOrNull() ?: 0L
            val key = "$uri|${rom.size}|$modified"
            prefs.getString(key, null)?.let { runCatching { return decode(it) } }
            val id = GameIdentifier.identify(rom) ?: error("無法辨識「${rom.fileName}」，請確認檔案完整、未加密，而且是支援的主機")
            prefs.edit { putString(key, encode(id)) }
            return id
        }
    }

    private fun encode(id: GameIdentity) = JSONObject().apply {
        put("system", id.system.name); put("title", id.internalTitle)
        put("code", id.gameCode ?: ""); put("titleId", id.titleId ?: "")
        put("crc", id.crc32 ?: -1L); put("valid", id.headerValid)
    }.toString()

    private fun decode(s: String): GameIdentity {
        val o = JSONObject(s)
        return GameIdentity(
            system = GameSystem.valueOf(o.getString("system")),
            internalTitle = o.getString("title"),
            gameCode = o.getString("code").ifEmpty { null },
            titleId = o.getString("titleId").ifEmpty { null },
            crc32 = o.getLong("crc").takeIf { it >= 0 },
            headerValid = o.getBoolean("valid"),
        )
    }
}
