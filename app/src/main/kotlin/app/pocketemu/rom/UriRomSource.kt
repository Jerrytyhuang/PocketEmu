package app.pocketemu.rom

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.documentfile.provider.DocumentFile
import app.pocketemu.core.rom.RomSource
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.ByteBuffer

/** 透過 content:// URI 隨機讀取 ROM（不需要複製到 App 內部，3DS 大檔也沒問題） */
class UriRomSource(private val context: Context, private val uri: Uri) : RomSource {
    private val pfd: ParcelFileDescriptor =
        context.contentResolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())
    private val channel = FileInputStream(pfd.fileDescriptor).channel

    override val fileName: String =
        DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment.orEmpty()

    override val size: Long get() = pfd.statSize

    override fun read(offset: Long, length: Int): ByteArray {
        if (offset >= size) return ByteArray(0)
        val n = minOf(length.toLong(), size - offset).toInt()
        val buf = ByteBuffer.allocate(n)
        var pos = offset
        while (buf.hasRemaining()) {
            val r = channel.read(buf, pos)
            if (r <= 0) break
            pos += r
        }
        return buf.array().copyOf(buf.position())
    }

    override fun openStream(): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())

    override fun close() {
        channel.close()
        pfd.close()
    }
}
