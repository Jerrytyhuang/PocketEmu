package app.pocketemu.core.rom

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.CRC32

/** 可隨機讀取的 ROM 來源。Android 端可用 ParcelFileDescriptor 實作，JVM 端用 RandomAccessFile。 */
interface RomSource : AutoCloseable {
    val fileName: String
    val size: Long

    /** 讀取 [offset] 起最多 [length] bytes；超出檔尾時回傳較短的陣列。 */
    fun read(offset: Long, length: Int): ByteArray

    /** 從頭串流整個檔案（計算 CRC 用） */
    fun openStream(): InputStream
}

class FileRomSource(private val file: File) : RomSource {
    private val raf = RandomAccessFile(file, "r")
    override val fileName: String get() = file.name
    override val size: Long get() = raf.length()

    override fun read(offset: Long, length: Int): ByteArray {
        if (offset >= size) return ByteArray(0)
        val n = minOf(length.toLong(), size - offset).toInt()
        val buf = ByteArray(n)
        raf.seek(offset)
        raf.readFully(buf)
        return buf
    }

    override fun openStream(): InputStream = file.inputStream().buffered()
    override fun close() = raf.close()
}

class ByteArrayRomSource(override val fileName: String, private val data: ByteArray) : RomSource {
    override val size: Long get() = data.size.toLong()
    override fun read(offset: Long, length: Int): ByteArray {
        if (offset >= data.size) return ByteArray(0)
        val end = minOf(data.size.toLong(), offset + length).toInt()
        return data.copyOfRange(offset.toInt(), end)
    }
    override fun openStream(): InputStream = data.inputStream()
    override fun close() {}
}

object Checksums {
    /** @param skip 略過開頭的 bytes 數（例如 SFC 拷貝機檔頭） */
    fun crc32(stream: InputStream, skip: Long = 0): Long {
        val crc = CRC32()
        val buf = ByteArray(1 shl 16)
        stream.use {
            var left = skip
            while (left > 0) {
                val n = it.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (n < 0) break
                left -= n
            }
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
            }
        }
        return crc.value
    }

    /** NDS header 使用的 CRC-16（多項式 0xA001 反射、初值 0xFFFF，即 CRC-16/MODBUS） */
    fun crc16Modbus(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in from until to) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc and 0xFFFF
    }
}

internal fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF
internal fun ByteArray.u16le(i: Int): Int = u8(i) or (u8(i + 1) shl 8)
internal fun ByteArray.u32le(i: Int): Long =
    (u8(i).toLong()) or (u8(i + 1).toLong() shl 8) or (u8(i + 2).toLong() shl 16) or (u8(i + 3).toLong() shl 24)
internal fun ByteArray.u64le(i: Int): ULong =
    (u32le(i).toULong()) or (u32le(i + 4).toULong() shl 32)

/** 讀取 ASCII 欄位，去掉結尾的 0x00 與空白，非可列印字元以 '?' 取代 */
internal fun ByteArray.ascii(from: Int, len: Int): String {
    if (from + len > size) return ""
    val sb = StringBuilder()
    for (i in from until from + len) {
        val c = u8(i)
        if (c == 0) break
        sb.append(if (c in 0x20..0x7E) c.toChar() else '?')
    }
    return sb.toString().trim()
}
