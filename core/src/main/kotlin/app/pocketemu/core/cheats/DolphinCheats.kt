package app.pocketemu.core.cheats

/**
 * GameCube / Wii 金手指，使用 Dolphin 的遊戲設定檔（GameSettings/<遊戲代碼>.ini）格式：
 * ```
 * [ActionReplay]
 * $Max Health
 * 043C4C08 00000050
 * [ActionReplay_Enabled]
 * $Max Health
 * ```
 * Gecko 代碼在 [Gecko] 區段，其他相同。
 */
object DolphinCheats {
    private val HEX = Regex("""^[0-9A-Fa-f]{8}\s+[0-9A-Fa-f]{8}$""")
    /** 加密的 Action Replay 代碼，Dolphin 會自己解密 */
    private val AR_ENCRYPTED = Regex("""^[0-9A-Za-z]{4}-[0-9A-Za-z]{4}-[0-9A-Za-z]{5}$""")
    /** 需要使用者自己填數字的代碼，例如 2834XXXX YYYYZZZZ */
    private val PLACEHOLDER = Regex("""^[0-9A-Fa-fX-Zx-z?]{8}\s+[0-9A-Fa-fX-Zx-z?]{8}$""")

    private fun isCode(line: String, f: CheatFormat) =
        HEX.matches(line) || (f == CheatFormat.ACTION_REPLAY && AR_ENCRYPTED.matches(line))

    private fun normalize(line: String) = line.trim().uppercase().replace(Regex("""\s+"""), " ")

    fun parseIni(text: String): List<Cheat> {
        val out = mutableListOf<Cheat>()
        val enabled = HashSet<Pair<CheatFormat, String>>()
        var format: CheatFormat? = null; var enabledSection = false
        var name: String? = null; val lines = mutableListOf<String>()
        fun flush() {
            val n = name; val f = format
            if (n != null && f != null && lines.isNotEmpty()) out += Cheat(n, lines.joinToString("\n"), false, f)
            name = null; lines.clear()
        }
        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("[") && line.endsWith("]") -> {
                    flush()
                    val s = line.substring(1, line.length - 1)
                    enabledSection = s.endsWith("_Enabled")
                    format = when (s.removeSuffix("_Enabled")) {
                        "ActionReplay" -> CheatFormat.ACTION_REPLAY
                        "Gecko" -> CheatFormat.GECKO
                        else -> null
                    }
                }
                format == null || line.isEmpty() || line.startsWith("#") || line.startsWith("*") -> {}
                line.startsWith("$") -> if (enabledSection) enabled += format!! to line.drop(1).trim() else { flush(); name = line.drop(1).trim() }
                !enabledSection && name != null && isCode(line, format!!) -> lines += normalize(line)
            }
        }
        flush()
        return out.map { it.copy(enabled = (it.format to it.description) in enabled) }
    }

    /** 名稱只留一行，且不含 [ ]：Dolphin 會把 [ 之後當成作者 */
    private fun clean(name: String) = name.replace(Regex("""\s+"""), " ").replace('[', '(').replace(']', ')').trim().ifEmpty { "Cheat" }

    fun writeIni(cheats: List<Cheat>): String = write(cheats.map { clean(it.description) to it })

    /** 給核心讀的版本：名稱加上編號，避免跟 Dolphin 內建的同名代碼互相影響 */
    fun writeForCore(cheats: List<Cheat>): String = write(cheats.mapIndexed { i, c -> "PocketEmu $i ${clean(c.description)}" to c })

    private fun write(named: List<Pair<String, Cheat>>) = buildString {
        for ((format, section) in listOf(CheatFormat.ACTION_REPLAY to "ActionReplay", CheatFormat.GECKO to "Gecko")) {
            val list = named.filter { it.second.format == format }
            append("[$section]\n")
            list.forEach { (n, c) -> append("$$n\n"); c.code.lines().filter { it.isNotBlank() }.forEach { append(it.trim()).append('\n') } }
            append("[${section}_Enabled]\n")
            list.filter { it.second.enabled }.forEach { append("$${it.first}\n") }
        }
    }

    /**
     * codes.rc24.xyz（Dolphin 內建下載器用的 WiiRD 資料庫）的文字格式：
     * 前兩行是遊戲代碼與名稱，之後每段是「名稱、代碼、說明」，以空行分隔。
     */
    fun parseGeckoText(text: String): List<Cheat> {
        val blocks = text.replace("\r", "").split(Regex("""\n[ \t]*\n"""))
        var version = "" // 「Version 1.1」這種單獨一行的標題：之後的代碼只適用該版本
        return blocks.drop(1).mapNotNull { b ->
            val l = b.lines().map { it.trim() }.filter { it.isNotEmpty() }
            l.singleOrNull()?.let { if (it.startsWith("Version", ignoreCase = true)) version = "（$it）" }
            if (l.size < 2) return@mapNotNull null
            val code = l.drop(1).takeWhile { PLACEHOLDER.matches(it) }
            if (code.isEmpty() || !code.all(HEX::matches)) null
            else Cheat(clean(l[0]) + version, code.joinToString("\n", transform = ::normalize), false, CheatFormat.GECKO)
        }
    }

    /** 使用者手動貼上的代碼。@return null 表示有任何一行格式不對 */
    fun fromPaste(name: String, text: String, format: CheatFormat): Cheat? {
        val l = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (l.isEmpty() || !l.all { isCode(it, format) }) return null
        return Cheat(clean(name), l.joinToString("\n", transform = ::normalize), true, format)
    }

    /** Dolphin 依序合併的內建設定檔名稱 */
    fun iniNames(gameId: String, revision: Int): List<String> =
        (if (gameId.length == 6) listOf(gameId.take(1), gameId.take(3)) else emptyList()) + listOf(gameId, "${gameId}r$revision")
}

/** Switch：Eden 讀取 load/<Title ID>/cheat_*.txt（Atmosphère 格式） */
object SwitchCheats {
    private val TITLE_ID = Regex("""^01[0-9A-Fa-f]{14}$""")
    private val WORDS = Regex("""^[0-9A-Fa-f]{8}(\s+[0-9A-Fa-f]{8})*$""")
    const val FILE_NAME = "cheat_pocketemu.txt"

    /** @return 正規化的 Title ID；更新檔或格式不對回傳 null */
    fun titleId(s: String): String? = s.trim().uppercase().takeIf { TITLE_ID.matches(it) && !it.endsWith("800") }

    fun relativePath(titleId: String) = "load/$titleId/$FILE_NAME"

    data class Check(val count: Int, val error: String?)

    /** Eden 遇到格式錯誤會整個檔案都不載入，而且不提示，所以先在這裡檢查 */
    fun check(text: String): Check {
        var count = 0; var inEntry = false
        text.lineSequence().forEachIndexed { i, raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> {}
                (line.startsWith("[") && line.endsWith("]")) || (line.startsWith("{") && line.endsWith("}")) -> {
                    if (line.length <= 2) return Check(count, "第 ${i + 1} 行沒有名稱")
                    if (!line.startsWith("[--")) count++
                    inEntry = true
                }
                !inEntry -> return Check(count, "第 ${i + 1} 行：代碼前面要先有 [名稱]")
                !WORDS.matches(line) -> return Check(count, "第 ${i + 1} 行不是有效的代碼：${line.take(30)}")
            }
        }
        return Check(count, if (count == 0) "沒有找到任何金手指" else null)
    }
}
