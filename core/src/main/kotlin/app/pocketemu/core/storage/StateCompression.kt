package app.pocketemu.core.storage

import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * GameCube / Wii 的即時存檔約 100 MB 以上，其中有 64 MB 是核心預留的空白，用最快的等級壓縮即可大幅縮小。
 * 格式：4 bytes 識別碼 + 4 bytes 原始長度（big-endian）+ deflate
 */
object StateCompression {
    private const val MAGIC = 0x50455A31 // "PEZ1"
    private const val MAX_SIZE = 512 * 1024 * 1024

    fun pack(data: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_SPEED)
        try {
            d.setInput(data); d.finish()
            val out = java.io.ByteArrayOutputStream(maxOf(64, data.size / 6))
            out.write(ByteBuffer.allocate(8).putInt(MAGIC).putInt(data.size).array())
            val buf = ByteArray(1 shl 16)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            return out.toByteArray()
        } finally { d.end() }
    }

    /** @return null 表示不是這個格式或內容損毀 */
    fun unpack(data: ByteArray): ByteArray? {
        if (data.size < 8) return null
        val head = ByteBuffer.wrap(data)
        if (head.int != MAGIC) return null
        val size = head.int
        if (size !in 0..MAX_SIZE) return null
        val i = Inflater()
        return try {
            i.setInput(data, 8, data.size - 8)
            val out = ByteArray(size)
            var n = 0
            while (n < size) {
                val r = i.inflate(out, n, size - n)
                if (r == 0 && (i.finished() || i.needsInput() || i.needsDictionary())) return null
                n += r
            }
            out
        } catch (_: java.util.zip.DataFormatException) { null } finally { i.end() }
    }
}
