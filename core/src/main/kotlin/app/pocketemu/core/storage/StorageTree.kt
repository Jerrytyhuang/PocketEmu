package app.pocketemu.core.storage

import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

data class StorageEntry(val name: String, val isDirectory: Boolean, val size: Long, val lastModified: Long)

/**
 * 以「/」分隔相對路徑操作的檔案樹。
 * Android 上由 SafStorageTree（Storage Access Framework）實作，使用者選擇的資料夾就是根目錄，
 * 所以存檔可以直接用檔案管理員、電腦 USB、Syncthing 讀取。
 *
 * 注意：SAF 的 rename 只能改「同一資料夾內」的名稱，因此介面刻意只提供 [renameInPlace]。
 */
interface StorageTree {
    fun exists(path: String): Boolean
    fun list(path: String): List<StorageEntry>
    fun openRead(path: String): InputStream
    /** 會自動建立上層資料夾，並覆寫既有檔案 */
    fun openWrite(path: String): OutputStream
    fun delete(path: String): Boolean
    fun renameInPlace(path: String, newName: String): Boolean
    fun mkdirs(path: String)
}

/** java.io.File 實作：用於 App 內部儲存與單元測試 */
class LocalStorageTree(private val root: File) : StorageTree {
    private fun f(path: String): File {
        val file = File(root, path).canonicalFile
        require(file.path.startsWith(root.canonicalPath)) { "路徑超出根目錄：$path" }
        return file
    }

    override fun exists(path: String) = f(path).exists()

    override fun list(path: String): List<StorageEntry> =
        f(path).listFiles()?.map { StorageEntry(it.name, it.isDirectory, it.length(), it.lastModified()) }.orEmpty()

    override fun openRead(path: String): InputStream {
        val file = f(path)
        if (!file.isFile) throw FileNotFoundException(path)
        return file.inputStream()
    }

    override fun openWrite(path: String): OutputStream {
        val file = f(path)
        file.parentFile?.mkdirs()
        return file.outputStream()
    }

    override fun delete(path: String) = f(path).let { if (it.isDirectory) it.deleteRecursively() else it.delete() }

    override fun renameInPlace(path: String, newName: String): Boolean {
        require('/' !in newName)
        val src = f(path)
        val dst = File(src.parentFile, newName)
        if (dst.exists()) dst.delete()
        return src.renameTo(dst)
    }

    override fun mkdirs(path: String) { f(path).mkdirs() }
}

fun StorageTree.readBytes(path: String): ByteArray = openRead(path).use { it.readBytes() }
fun StorageTree.writeBytes(path: String, data: ByteArray) = openWrite(path).use { it.write(data) }
fun StorageTree.readText(path: String): String = readBytes(path).toString(Charsets.UTF_8)
fun StorageTree.writeText(path: String, text: String) = writeBytes(path, text.toByteArray(Charsets.UTF_8))

/** 遞迴列出所有檔案的相對路徑 */
fun StorageTree.walkFiles(path: String): List<String> =
    if (!exists(path)) emptyList()
    else list(path).flatMap { e ->
        val p = if (path.isEmpty()) e.name else "$path/${e.name}"
        if (e.isDirectory) walkFiles(p) else listOf(p)
    }
