package app.pocketemu.core.rom

import app.pocketemu.core.model.GameSystem

/**
 * 辨識結果。金手指搜尋與存檔命名都依賴它：
 *  - GB/GBC/GBA/NDS：以 [crc32] 對 No-Intro DAT 找出標準名稱，或以 [gameCode] 對序號
 *  - 3DS：以 [titleId] 直接對 CTRPF / Azahar 的金手指檔
 */
data class GameIdentity(
    val system: GameSystem,
    val internalTitle: String,
    /** GBA/NDS 的 4 碼遊戲代碼（例如 "BPEE"）；3DS 為產品代碼（例如 "CTR-P-ECDA"） */
    val gameCode: String?,
    val titleId: String?,
    val crc32: Long?,
    val headerValid: Boolean,
) {
    val crc32Hex: String? get() = crc32?.let { "%08X".format(it) }

    /** 穩定的檔名鍵：存檔、即時存檔、金手指都用它當檔名 */
    val storageKey: String
        get() = when {
            titleId != null -> titleId
            gameCode != null && crc32Hex != null -> "${gameCode}_$crc32Hex"
            crc32Hex != null -> "${sanitize(internalTitle)}_$crc32Hex"
            else -> sanitize(internalTitle)
        }

    companion object {
        fun sanitize(s: String): String =
            s.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), "_").trim().ifEmpty { "unknown" }
    }
}

object GameIdentifier {

    private val GB_LOGO = intArrayOf(
        0xCE, 0xED, 0x66, 0x66, 0xCC, 0x0D, 0x00, 0x0B, 0x03, 0x73, 0x00, 0x83, 0x00, 0x0C, 0x00, 0x0D,
        0x00, 0x08, 0x11, 0x1F, 0x88, 0x89, 0x00, 0x0E, 0xDC, 0xCC, 0x6E, 0xE6, 0xDD, 0xDD, 0xD9, 0x99,
        0xBB, 0xBB, 0x67, 0x63, 0x6E, 0x0E, 0xEC, 0xCC, 0xDD, 0xDC, 0x99, 0x9F, 0xBB, 0xB9, 0x33, 0x3E,
    )

    /**
     * @param computeCrc 3DS 檔案常有數 GB，預設不算 CRC（3DS 用 Title ID 就夠了）
     */
    fun identify(rom: RomSource, computeCrc: Boolean = true): GameIdentity? {
        val head = rom.read(0, 0x400)
        val byExt = GameSystem.fromFileName(rom.fileName)

        // 依副檔名優先，再以 magic 判斷，讓改錯副檔名的檔案也能辨識
        val candidates = listOfNotNull(byExt) + GameSystem.entries.filter { it != byExt }
        for (sys in candidates) {
            val id = when (sys) {
                GameSystem.GB, GameSystem.GBC -> identifyGb(head)
                GameSystem.GBA -> identifyGba(head)
                GameSystem.NDS -> identifyNds(head)
                GameSystem.N3DS -> identify3ds(rom, head)
            } ?: continue
            // 副檔名不符但 header 也無效時，不要冒然認定
            if (!id.headerValid && sys != byExt) continue
            val crc = id.crc32 ?: if (computeCrc && id.system != GameSystem.N3DS) Checksums.crc32(rom.openStream()) else null
            return id.copy(crc32 = crc)
        }
        return null
    }

    internal fun identifyGb(h: ByteArray): GameIdentity? {
        if (h.size < 0x150) return null
        val logoOk = GB_LOGO.indices.all { h.u8(0x104 + it) == GB_LOGO[it] }
        var x = 0
        for (i in 0x134..0x14C) x = (x - h.u8(i) - 1) and 0xFF
        val checksumOk = x == h.u8(0x14D)
        val cgbFlag = h.u8(0x143)
        val isCgb = cgbFlag == 0x80 || cgbFlag == 0xC0
        // CGB 卡帶的標題只有 15 bytes（最後一 byte 是 CGB flag）
        val title = h.ascii(0x134, if (isCgb) 15 else 16)
        return GameIdentity(
            system = if (isCgb) GameSystem.GBC else GameSystem.GB,
            internalTitle = title,
            gameCode = null,
            titleId = null,
            crc32 = null,
            headerValid = logoOk && checksumOk,
        )
    }

    internal fun identifyGba(h: ByteArray): GameIdentity? {
        if (h.size < 0xC0) return null
        var chk = 0
        for (i in 0xA0..0xBC) chk -= h.u8(i)
        chk = (chk - 0x19) and 0xFF
        val valid = h.u8(0xB2) == 0x96 && chk == h.u8(0xBD)
        return GameIdentity(
            system = GameSystem.GBA,
            internalTitle = h.ascii(0xA0, 12),
            gameCode = h.ascii(0xAC, 4).takeIf { it.length == 4 },
            titleId = null,
            crc32 = null,
            headerValid = valid,
        )
    }

    internal fun identifyNds(h: ByteArray): GameIdentity? {
        if (h.size < 0x160) return null
        val headerCrc = Checksums.crc16Modbus(h, 0, 0x15E)
        val valid = headerCrc == h.u16le(0x15E)
        return GameIdentity(
            system = GameSystem.NDS,
            internalTitle = h.ascii(0x00, 12),
            gameCode = h.ascii(0x0C, 4).takeIf { it.length == 4 },
            titleId = null,
            crc32 = null,
            headerValid = valid,
        )
    }

    /**
     * 支援 NCSD（.3ds/.cci 卡帶映像）、NCCH（.cxi/.app）與 3DSX 自製軟體。
     * CIA 需要解析 TMD，目前回傳 null。
     */
    internal fun identify3ds(rom: RomSource, h: ByteArray): GameIdentity? {
        // 3DSX 自製軟體：沒有 Title ID，以檔名 + CRC 當存檔鍵
        if (h.size >= 4 && h.ascii(0, 4) == "3DSX") {
            val name = rom.fileName.substringBeforeLast('.')
            return GameIdentity(GameSystem.N3DS, name, null, null, Checksums.crc32(rom.openStream()), headerValid = true)
        }
        if (h.size < 0x200) return null
        val magic = h.ascii(0x100, 4)
        return when (magic) {
            "NCSD" -> {
                val titleId = "%016X".format(h.u64le(0x108).toLong())
                // 第一個分區（主程式 NCCH）的位移，單位為 media unit（0x200）
                val part0 = h.u32le(0x120) * 0x200
                val ncch = rom.read(part0, 0x200)
                val product = if (ncch.size >= 0x160 && ncch.ascii(0x100, 4) == "NCCH") ncch.ascii(0x150, 16) else null
                GameIdentity(GameSystem.N3DS, product ?: titleId, product, titleId, null, headerValid = true)
            }
            "NCCH" -> {
                val titleId = "%016X".format(h.u64le(0x118).toLong())
                val product = h.ascii(0x150, 16)
                GameIdentity(GameSystem.N3DS, product.ifEmpty { titleId }, product.ifEmpty { null }, titleId, null, headerValid = true)
            }
            else -> null
        }
    }
}
