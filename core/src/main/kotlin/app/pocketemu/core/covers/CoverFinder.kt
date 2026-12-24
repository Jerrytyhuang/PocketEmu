package app.pocketemu.core.covers

import app.pocketemu.core.cheats.CheatFinder
import app.pocketemu.core.cheats.DatIndex
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.net.HttpClient
import app.pocketemu.core.net.encodePath
import app.pocketemu.core.rom.GameIdentity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 某主機在 libretro-thumbnails 上所有盒裝封面的檔名（不含 .png） */
class CoverIndex(val names: List<String>) {
    private val exact = names.toHashSet()
    private val byTitle = names.groupBy { normalize(it) }

    /**
     * 依序嘗試 [candidates]（No-Intro 名稱、檔名…）。先找完全相同，再找主標題相同中最接近的版本。
     * 主標題不同就不猜：顯示錯的封面比沒有封面更糟。
     */
    fun match(candidates: List<String>): String? {
        candidates.forEach { c -> sanitize(c).let { if (it in exact) return it } }
        for (c in candidates) {
            val key = normalize(c)
            if (key.isEmpty()) continue
            val want = tags(c)
            byTitle[key]?.maxWithOrNull(
                compareBy<String> { n -> tags(n).let { t -> 10 * (t intersect want).size - 5 * (t intersect UNWANTED).size + regionBonus(t) } }
                    .thenBy { -it.length }.thenByDescending { it },
            )?.let { return it }
        }
        return null
    }

    companion object {
        private val UNWANTED = setOf("proto", "beta", "demo", "pirate", "hack", "unl", "aftermarket", "sample", "kiosk")
        private val TAG = Regex("""\(([^)]*)\)""")

        private fun regionBonus(t: Set<String>) = when { "usa" in t || "world" in t -> 3; "japan" in t -> 2; "europe" in t -> 1; else -> 0 }

        private fun tags(name: String): Set<String> =
            TAG.findAll(name).flatMap { m -> m.groupValues[1].split(',').map { it.trim().lowercase().substringBefore(' ') } }.toSet()

        /** libretro-thumbnails 的檔名規則：這些字元一律換成底線 */
        fun sanitize(name: String): String = name.replace(Regex("""[&*/:`<>?\\|"]"""), "_")

        /** 去掉括號標籤、標點與冠詞位置差異（"Legend of Zelda, The" = "The Legend of Zelda"） */
        fun normalize(name: String): String {
            val main = name.substringBefore(" (").substringBefore(" [").substringBefore("(").lowercase()
                .replace("'", "").replace("é", "e").replace("ō", "o").replace("ū", "u")
            return main.replace(Regex("""\b(the|a|an)\b"""), " ").replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        }
    }
}

/** 索引與 DAT 的磁碟快取，由 App 實作 */
interface CoverCache {
    /** 沒有快取或已過期時回傳 null */
    fun read(key: String): String?
    fun write(key: String, text: String)
}

class CoverFinder(private val http: HttpClient, private val cache: CoverCache) {
    private val json = Json { ignoreUnknownKeys = true }
    private val indexes = HashMap<GameSystem, CoverIndex?>()
    private val dats = HashMap<GameSystem, DatIndex>()

    @Serializable private data class Tree(val tree: List<Entry> = emptyList())
    @Serializable private data class Entry(val path: String)

    private fun repo(system: GameSystem) = system.datName.replace(' ', '_')

    /** null：這個主機沒有線上封面（Switch） */
    @Synchronized fun index(system: GameSystem): CoverIndex? {
        if (system == GameSystem.SWITCH) return null
        return indexes.getOrPut(system) {
            val key = "covers-${system.folderName}.txt"
            val text = cache.read(key) ?: json.decodeFromString<Tree>(
                http.getText("https://api.github.com/repos/libretro-thumbnails/${repo(system)}/git/trees/master:$FOLDER"),
            ).tree.filter { it.path.endsWith(".png") }.joinToString("\n") { it.path.removeSuffix(".png") }.also { cache.write(key, it) }
            CoverIndex(text.lines().filter { it.isNotEmpty() })
        }
    }

    @Synchronized private fun dat(system: GameSystem): DatIndex = dats.getOrPut(system) {
        val key = "dat-${system.folderName}.dat"
        val text = cache.read(key) ?: http.getText(CheatFinder.datUrl(system)).also { cache.write(key, it) }
        DatIndex.parse(text.reader())
    }

    /**
     * 找出封面名稱。[identify] 只在檔名對不到時才呼叫（要讀 ROM），
     * 所以整理過檔名的遊戲庫不必逐一讀檔。
     */
    fun find(system: GameSystem, fileTitle: String, identify: () -> GameIdentity?): String? {
        val idx = index(system) ?: return null
        idx.match(listOf(fileTitle))?.let { return it }
        val id = identify() ?: return null
        val d = dat(id.system)
        val names = buildList {
            id.crc32Hex?.let { d.nameForCrc(it) }?.let(::add)
            gameCode4(id)?.let { addAll(d.namesForGameCode(it)) }
            add(id.internalTitle)
        }
        val target = if (id.system == system) idx else index(id.system) ?: return null
        return target.match(names)
    }

    /** 下載 PNG。repo 裡有些檔案是符號連結，raw 內容只是目標檔名，要再抓一次 */
    fun download(system: GameSystem, name: String): ByteArray? {
        var file = "$name.png"
        repeat(3) {
            var data = ByteArray(0)
            http.download("https://raw.githubusercontent.com/libretro-thumbnails/${repo(system)}/master/" + encodePath("$FOLDER/$file")) { data = it.readBytes() }
            if (data.size > 8 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte()) return data
            if (data.size > 512) return null
            file = data.toString(Charsets.UTF_8).trim().substringAfterLast('/')
            if (!file.endsWith(".png")) return null
        }
        return null
    }

    companion object {
        private const val FOLDER = "Named_Boxarts"

        /** "BPEE" → BPEE、"CTR-P-BTVJ" → BTVJ、"GALE01" → GALE */
        fun gameCode4(id: GameIdentity): String? {
            val c = id.gameCode ?: return null
            return if ('-' in c) c.substringAfterLast('-').takeIf { it.length == 4 } else c.take(4).takeIf { it.length == 4 }
        }
    }
}
