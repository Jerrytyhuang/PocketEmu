package app.pocketemu.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import app.pocketemu.core.storage.StorageEntry
import app.pocketemu.core.storage.StorageTree
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * 以 Storage Access Framework 實作的 StorageTree。根目錄是使用者自己選的資料夾（例如 Documents/PocketEmu），
 * 解除安裝 App 也不會消失，用電腦或檔案管理員都能直接存取。
 *
 * 效能：DocumentFile.findFile 每次都會列出整個目錄。存檔量大時可改用
 * DocumentsContract.buildChildDocumentsUriUsingTree 自己查詢並快取 documentId。
 */
class SafStorageTree(private val context: Context, treeUri: Uri) : StorageTree {
    private val root: DocumentFile = DocumentFile.fromTreeUri(context, treeUri)
        ?: throw IOException("無法開啟資料夾：$treeUri")
    private val resolver get() = context.contentResolver

    private fun segments(path: String) = path.split('/').filter { it.isNotEmpty() }

    private fun resolve(path: String): DocumentFile? {
        var cur = root
        for (seg in segments(path)) cur = cur.findFile(seg) ?: return null
        return cur
    }

    private fun ensureDir(segs: List<String>): DocumentFile {
        var cur = root
        for (seg in segs) {
            val existing = cur.findFile(seg)
            cur = when {
                existing == null -> cur.createDirectory(seg) ?: throw IOException("無法建立資料夾 $seg")
                existing.isDirectory -> existing
                else -> throw IOException("$seg 不是資料夾")
            }
        }
        return cur
    }

    override fun exists(path: String) = resolve(path) != null

    override fun list(path: String): List<StorageEntry> =
        resolve(path)?.listFiles()?.map {
            StorageEntry(it.name.orEmpty(), it.isDirectory, it.length(), it.lastModified())
        }.orEmpty()

    override fun openRead(path: String): InputStream {
        val f = resolve(path)?.takeIf { it.isFile } ?: throw FileNotFoundException(path)
        return resolver.openInputStream(f.uri) ?: throw FileNotFoundException(path)
    }

    override fun openWrite(path: String): OutputStream {
        val segs = segments(path)
        require(segs.isNotEmpty())
        val dir = ensureDir(segs.dropLast(1))
        val name = segs.last()
        // 用 octet-stream 建檔，避免 provider 自動加上副檔名（例如 .sav 變成 .sav.bin）
        val file = dir.findFile(name) ?: dir.createFile("application/octet-stream", name)
            ?: throw IOException("無法建立 $path")
        return resolver.openOutputStream(file.uri, "wt") ?: throw IOException("無法寫入 $path")
    }

    override fun delete(path: String) = resolve(path)?.delete() ?: false

    override fun renameInPlace(path: String, newName: String): Boolean {
        require('/' !in newName)
        val f = resolve(path) ?: return false
        // 目標已存在時，部分 provider 會自動改名成 "name (1)"，所以先刪除
        f.parentFile?.findFile(newName)?.delete()
        return f.renameTo(newName)
    }

    override fun mkdirs(path: String) { ensureDir(segments(path)) }
}
