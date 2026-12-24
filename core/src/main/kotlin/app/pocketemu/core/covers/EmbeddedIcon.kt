package app.pocketemu.core.covers

import app.pocketemu.core.rom.RomSource
import app.pocketemu.core.rom.ascii
import app.pocketemu.core.rom.u16le
import app.pocketemu.core.rom.u32le
import app.pocketemu.core.rom.u8

/** 遊戲檔裡內嵌的圖示：離線、檔名是中文也能用。加密的檔案讀不到，回傳 null */
sealed interface EmbeddedIcon {
    class Pixels(val width: Int, val height: Int, val argb: IntArray) : EmbeddedIcon
    class Encoded(val bytes: ByteArray) : EmbeddedIcon

    companion object {
        fun nds(rom: RomSource): Pixels? {
            val h = rom.read(0x68, 4)
            if (h.size < 4) return null
            val off = h.u32le(0)
            if (off == 0L) return null
            val b = rom.read(off, 0x240)
            if (b.size < 0x240 || b.u16le(0) !in setOf(1, 2, 3, 0x103)) return null
            // 0x20：32×32、4bpp、8×8 tile；0x220：16 色 BGR555，第 0 色透明
            val pal = IntArray(16) { i -> if (i == 0) 0 else bgr555(b.u16le(0x220 + i * 2)) }
            val px = IntArray(32 * 32)
            for (i in px.indices) {
                val tile = i / 64; val x = (tile % 4) * 8 + i % 8; val y = (tile / 4) * 8 + (i % 64) / 8
                val v = b.u8(0x20 + i / 2)
                px[y * 32 + x] = pal[if (i and 1 == 0) v and 0xF else v shr 4]
            }
            return Pixels(32, 32, px)
        }

        /** 3DS：NCCH → ExeFS → icon（SMDH）裡的 48×48 圖示 */
        fun n3ds(rom: RomSource): Pixels? {
            val head = rom.read(0, 0x200)
            if (head.size < 0x200) return null
            val ncchOff = when (head.ascii(0x100, 4)) { "NCSD" -> head.u32le(0x120) * 0x200; "NCCH" -> 0L; else -> return null }
            val n = if (ncchOff == 0L) head else rom.read(ncchOff, 0x200)
            if (n.size < 0x200 || n.ascii(0x100, 4) != "NCCH") return null
            val exefs = ncchOff + n.u32le(0x1A0) * 0x200
            val dir = rom.read(exefs, 0xA0)
            if (dir.size < 0xA0) return null
            val e = (0 until 10).firstOrNull { dir.ascii(it * 16, 8) == "icon" } ?: return null
            val smdh = rom.read(exefs + 0x200 + dir.u32le(e * 16 + 8), 0x36C0)
            if (smdh.size < 0x36C0 || smdh.ascii(0, 4) != "SMDH") return null
            val px = IntArray(48 * 48)
            for (i in px.indices) {
                val tile = i / 64; val m = i % 64
                val x = (tile % 6) * 8 + ((m and 1) or ((m shr 1) and 2) or ((m shr 2) and 4))
                val y = (tile / 6) * 8 + (((m shr 1) and 1) or ((m shr 2) and 2) or ((m shr 3) and 4))
                val c = smdh.u16le(0x24C0 + i * 2)
                px[y * 48 + x] = argb((c shr 11 and 31) * 255 / 31, (c shr 5 and 63) * 255 / 63, (c and 31) * 255 / 31)
            }
            return Pixels(48, 48, px)
        }

        /** Switch 自製軟體（.nro）：檔尾 ASET 區塊的 JPEG。商業遊戲有加密，讀不到 */
        fun nro(rom: RomSource): Encoded? {
            val h = rom.read(0, 0x20)
            if (h.size < 0x20 || h.ascii(0x10, 4) != "NRO0") return null
            val base = h.u32le(0x18)
            val a = rom.read(base, 0x18)
            if (a.size < 0x18 || a.ascii(0, 4) != "ASET") return null
            val size = a.u32le(0x10)
            if (size !in 1..0x200000) return null
            return Encoded(rom.read(base + a.u32le(8), size.toInt()))
        }

        private fun bgr555(c: Int) = argb((c and 31) * 255 / 31, (c shr 5 and 31) * 255 / 31, (c shr 10 and 31) * 255 / 31)
        private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
