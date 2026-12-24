package app.pocketemu.core.rom

import app.pocketemu.core.model.GameSystem

/** GameCube / Wii 光碟映像的檔頭（只讀前幾 KB，不解壓縮） */
data class DiscHeader(val system: GameSystem, val gameId: String?, val title: String) {
    companion object {
        private const val WII_MAGIC = 0x5D1C9EA3L
        private const val GC_MAGIC = 0xC2339F3DL

        fun read(rom: RomSource): DiscHeader? {
            val h = rom.read(0, 0x100)
            if (h.size < 0x80) return null
            return when {
                h.startsWith("RVZ\u0001") || h.startsWith("WIA\u0001") -> {
                    // wia_file_head_t 長 0x48，後面接 wia_disc_t：disc_type(u32 BE)…，光碟檔頭前 0x80 bytes 放在 0x58
                    val sys = when (h.u32be(0x48)) { 1L -> GameSystem.GC; 2L -> GameSystem.WII; else -> return null }
                    parse(h.copyOfRange(0x58, 0xD8)) ?: DiscHeader(sys, null, "")
                }
                h.startsWith("CISO") -> parse(rom.read(0x8000, 0x80))
                h.startsWith("WBFS") -> {
                    val shift = h.u8(8)
                    if (shift !in 9..15) null else parse(rom.read(1L shl shift, 0x80))
                }
                // GCZ：資料整塊壓縮，只能從 sub_type 分辨主機
                h.u32le(0) == 0xB10BC001L -> DiscHeader(if (h.u32le(4) == 1L) GameSystem.WII else GameSystem.GC, null, "")
                else -> parse(h)
            }
        }

        private fun parse(h: ByteArray): DiscHeader? {
            if (h.size < 0x60) return null
            val sys = when {
                h.u32be(0x18) == WII_MAGIC -> GameSystem.WII
                h.u32be(0x1C) == GC_MAGIC -> GameSystem.GC
                else -> return null
            }
            return DiscHeader(sys, h.ascii(0, 6).takeIf { it.length == 6 }, h.ascii(0x20, minOf(0x60, h.size - 0x20)))
        }
    }
}

/** Nintendo Switch 檔案。內容有加密，這裡只看不需要金鑰的部分（容器檔頭、檔名）。 */
object SwitchFile {
    private val TITLE_ID = Regex("""(?<![0-9A-Fa-f])(01[0-9A-Fa-f]{14})(?![0-9A-Fa-f])""")
    private val UPDATE_TAG = Regex("""[\[(](UPD|UPDATE|DLC|PATCH)\b""", RegexOption.IGNORE_CASE)

    fun titleIdFromName(name: String): String? = TITLE_ID.find(name)?.groupValues[1]?.uppercase()

    /** 主程式的 Title ID 以 000 結尾；更新檔是 800，其餘是 DLC。更新與 DLC 要在 Eden 裡安裝，不列進遊戲庫 */
    fun isBaseGame(name: String): Boolean {
        titleIdFromName(name)?.let { return it.endsWith("000") }
        return !UPDATE_TAG.containsMatchIn(name)
    }

    fun identify(rom: RomSource): GameIdentity? {
        val h = rom.read(0, 0x200)
        val ok = when {
            h.size < 0x20 -> false
            h.startsWith("PFS0") -> true
            h.size >= 0x104 && h.ascii(0x100, 4) == "HEAD" -> true
            h.ascii(0x10, 4) == "NRO0" -> true
            else -> false
        }
        if (!ok) return null
        val title = rom.fileName.substringBeforeLast('.')
        val id = titleIdFromName(title) ?: if (h.startsWith("PFS0")) titleIdFromPfs0(rom, h) else null
        return GameIdentity(GameSystem.SWITCH, title.replace(Regex("""\s*\[[^]]*]"""), "").trim().ifEmpty { title }, null, id, null, headerValid = true)
    }

    /** NSP（PFS0）的檔名表沒有加密；票證檔名 <RightsId>.tik 的前 16 碼就是 Title ID */
    private fun titleIdFromPfs0(rom: RomSource, h: ByteArray): String? {
        val count = h.u32le(4); val strSize = h.u32le(8)
        if (count !in 1..512 || strSize !in 1..0x10000) return null
        val names = rom.read(0x10 + count * 0x18, strSize.toInt()).toString(Charsets.ISO_8859_1).split('\u0000')
        return names.firstOrNull { it.endsWith(".tik") && it.length >= 36 }?.take(16)?.uppercase()?.takeIf { it.startsWith("01") }
    }
}

internal fun ByteArray.startsWith(s: String): Boolean = size >= s.length && s.indices.all { u8(it) == s[it].code }
internal fun ByteArray.u32be(i: Int): Long =
    (u8(i).toLong() shl 24) or (u8(i + 1).toLong() shl 16) or (u8(i + 2).toLong() shl 8) or u8(i + 3).toLong()
