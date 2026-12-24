package app.pocketemu.core.cheats

import java.io.Reader

/**
 * 解析 libretro-database 的 No-Intro clrmamepro DAT，建立 CRC32 / 序號 → 標準遊戲名稱的對照。
 * 例如 CRC 9D4F1E18 → "007 - Everything or Nothing (USA, Europe) (En,Fr,De)"
 */
class DatIndex private constructor(
    private val byCrc: Map<String, String>,
    private val bySerial: Map<String, List<String>>,
) {
    val size: Int get() = byCrc.size

    fun nameForCrc(crc32Hex: String): String? = byCrc[crc32Hex.uppercase()]

    /** 同一序號可能有多個版本（Rev 1、不同語言），回傳全部 */
    fun namesForSerial(serial: String): List<String> = bySerial[serial.uppercase()].orEmpty()

    /**
     * 以 4 碼遊戲代碼找名稱。DAT 的序號可能帶前後綴：
     * GBA/NDS "AXVE"、3DS "CTR-P-BTVJ"、GC "DL-DOL-GENE-USA"、Wii "RVL-SOIE-USA-B0"
     */
    fun namesForGameCode(code4: String): List<String> = byCode[code4.uppercase()].orEmpty()

    private val byCode: Map<String, List<String>> by lazy {
        val m = HashMap<String, MutableList<String>>()
        bySerial.forEach { (serial, names) ->
            serial.split('-').filter { it.length == 4 }.forEach { m.getOrPut(it) { mutableListOf() }.addAll(names) }
        }
        m.mapValues { it.value.distinct() }
    }

    companion object {
        private val GAME_NAME = Regex("""^\s*name\s+"(.*)"\s*$""")
        private val ROM_CRC = Regex("""\bcrc\s+([0-9A-Fa-f]{8})\b""")
        private val ROM_SERIAL = Regex("""\bserial\s+"([^"]+)"""")
        private val GAME_SERIAL = Regex("""^\s*serial\s+"([^"]+)"\s*$""")

        fun parse(reader: Reader): DatIndex {
            val byCrc = HashMap<String, String>()
            val bySerial = HashMap<String, MutableList<String>>()
            var inGame = false
            var current: String? = null

            reader.buffered().useLines { lines ->
                for (line in lines) {
                    val t = line.trim()
                    when {
                        t.startsWith("game (") || t == "game(" -> { inGame = true; current = null }
                        !inGame -> continue
                        t == ")" -> { inGame = false; current = null }
                        current == null && GAME_NAME.matches(t) -> current = GAME_NAME.find(t)!!.groupValues[1]
                        t.startsWith("rom (") || t.startsWith("rom(") -> {
                            val name = current ?: continue
                            ROM_CRC.find(t)?.let { byCrc[it.groupValues[1].uppercase()] = name }
                            ROM_SERIAL.find(t)?.let { addSerial(bySerial, it.groupValues[1], name) }
                        }
                        GAME_SERIAL.matches(t) -> current?.let { addSerial(bySerial, GAME_SERIAL.find(t)!!.groupValues[1], it) }
                    }
                }
            }
            return DatIndex(byCrc, bySerial.mapValues { it.value.distinct() })
        }

        private fun addSerial(map: HashMap<String, MutableList<String>>, serial: String, name: String) {
            // DAT 中多序號以逗號分隔，例如 "AXVE, AXVP"
            serial.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
                .forEach { map.getOrPut(it) { mutableListOf() }.add(name) }
        }
    }
}
