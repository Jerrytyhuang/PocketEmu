package app.pocketemu.core.cheats

import app.pocketemu.core.model.GameSystem

/** 依主機選擇存檔格式（與 StorageLayout.cheatFile 對應） */
object CheatFile {
    fun parse(system: GameSystem, text: String): List<Cheat> = when {
        system == GameSystem.N3DS -> GatewayFormat.parse(text)
        system.discBased -> DolphinCheats.parseIni(text)
        else -> ChtFormat.parse(text)
    }

    fun write(system: GameSystem, cheats: List<Cheat>): String = when {
        system == GameSystem.N3DS -> GatewayFormat.write(cheats)
        system.discBased -> DolphinCheats.writeIni(cheats)
        else -> ChtFormat.write(cheats)
    }
}

/**
 * libretro .cht 格式：
 * ```
 * cheats = 2
 * cheat0_desc = "Infinite Health"
 * cheat0_code = "3200074A+0008"
 * cheat0_enable = false
 * ```
 */
object ChtFormat {
    private val LINE = Regex("""^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$""")

    fun parse(text: String): List<Cheat> {
        val kv = HashMap<String, String>()
        for (line in text.lineSequence()) {
            val m = LINE.find(line) ?: continue
            kv[m.groupValues[1]] = m.groupValues[2].removeSurrounding("\"")
        }
        val count = kv["cheats"]?.toIntOrNull() ?: return emptyList()
        return (0 until count).mapNotNull { i ->
            val code = kv["cheat${i}_code"] ?: return@mapNotNull null
            Cheat(
                description = kv["cheat${i}_desc"] ?: "Cheat $i",
                code = code.split('+').filter { it.isNotBlank() }.joinToString("\n"),
                enabled = kv["cheat${i}_enable"].equals("true", ignoreCase = true),
                format = CheatFormat.LIBRETRO_CHT,
            )
        }
    }

    fun write(cheats: List<Cheat>): String = buildString {
        append("cheats = ${cheats.size}\n\n")
        cheats.forEachIndexed { i, c ->
            append("cheat${i}_desc = \"${c.description.replace("\"", "'")}\"\n")
            append("cheat${i}_code = \"${c.code.lines().filter { it.isNotBlank() }.joinToString("+")}\"\n")
            append("cheat${i}_enable = ${c.enabled}\n\n")
        }
    }
}

/**
 * 3DS Gateway 格式（CTRPF 資料庫與 Azahar 共用）：
 * ```
 * [Infinite Lives]
 * *citra_enabled
 * 102085B8 000003E9
 * ```
 * `*citra_enabled` 是 Citra / Azahar 用來記錄啟用狀態的標記。
 * 以 '{' 開頭的行是註解（CTRPF 慣例），保留在描述外不輸出。
 */
object GatewayFormat {
    private const val ENABLED_TAG = "*citra_enabled"
    private val CODE_LINE = Regex("""^[0-9A-Fa-f]{8}\s+[0-9A-Fa-f]{8}$""")

    fun parse(text: String): List<Cheat> {
        val out = mutableListOf<Cheat>()
        var name: String? = null
        var enabled = false
        val lines = mutableListOf<String>()

        fun flush() {
            val n = name ?: return
            if (lines.isNotEmpty()) out += Cheat(n, lines.joinToString("\n"), enabled, CheatFormat.GATEWAY_AR)
            name = null; enabled = false; lines.clear()
        }

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("[") && line.endsWith("]") -> { flush(); name = line.substring(1, line.length - 1).trim() }
                line.equals(ENABLED_TAG, ignoreCase = true) -> enabled = true
                CODE_LINE.matches(line) -> lines += line.uppercase().replace(Regex("""\s+"""), " ")
                else -> {} // 空行、註解
            }
        }
        flush()
        return out
    }

    fun write(cheats: List<Cheat>): String = buildString {
        for (c in cheats) {
            append("[${c.description.replace("]", ")")}]\n")
            if (c.enabled) append("$ENABLED_TAG\n")
            c.code.lines().filter { it.isNotBlank() }.forEach { append(it.trim()).append('\n') }
            append('\n')
        }
    }
}
