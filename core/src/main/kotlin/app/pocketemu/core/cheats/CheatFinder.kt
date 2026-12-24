package app.pocketemu.core.cheats

import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.net.HttpClient
import app.pocketemu.core.net.encodePath
import app.pocketemu.core.rom.GameIdentity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 一個可下載的金手指檔候選 */
data class CheatCandidate(
    val displayName: String,
    val url: String,
    val format: CheatFormat,
    /** 0–100，越高越可能是同一遊戲同一版本 */
    val score: Int,
)

/**
 * 金手指自動搜尋：
 *  - GB/GBC/GBA/NDS：ROM CRC32 → No-Intro DAT 名稱 → libretro-database/cht 目錄模糊比對
 *  - 3DS：Title ID → CTRPF-AR-CHEAT-CODES 樹狀索引（Cheats/<遊戲名>/<TitleID>.txt）
 *  - GC/Wii：6 碼遊戲代碼 → WiiRD（Gecko）資料庫
 *
 * GitHub 的 contents API 每個目錄最多回傳 1000 筆，cht 目錄會超過，所以改用 git trees API。
 * 索引很大，呼叫端應快取 [CheatIndexCache]（建議放在 App 內部儲存，每 7 天更新一次）。
 */
class CheatFinder(
    private val http: HttpClient,
    private val cache: CheatIndexCache = CheatIndexCache.InMemory(),
) {
    companion object {
        const val LIBRETRO_DB = "libretro/libretro-database"
        const val CTRPF_DB = "iSharingan/CTRPF-AR-CHEAT-CODES"
        /** Dolphin 內建的「下載代碼」用的同一個資料庫 */
        const val GECKO_DB = "https://codes.rc24.xyz/txt.php?txt="
        private const val RAW = "https://raw.githubusercontent.com"
        private val json = Json { ignoreUnknownKeys = true }

        fun datUrl(system: GameSystem) =
            "$RAW/$LIBRETRO_DB/master/" + encodePath("metadat/${if (system.externalOnly || system.discBased) "redump" else "no-intro"}/${system.datName}.dat")

        /** 去掉括號標籤後的主標題，並正規化大小寫與標點 */
        fun baseTitle(name: String): String =
            name.substringBefore(" (").substringBefore(" [")
                .lowercase()
                .replace(Regex("""[^a-z0-9]+"""), " ")
                .trim()

        private fun tags(name: String): Set<String> =
            Regex("""\(([^)]*)\)""").findAll(name)
                .flatMap { m -> m.groupValues[1].split(',').map { it.trim().lowercase() } }
                .toSet()

        /** 對 libretro cht 檔名打分。檔名形如 "Game (USA, Europe) (Code Breaker).cht" */
        fun score(gameName: String, chtFile: String): Int {
            val chtName = chtFile.removeSuffix(".cht")
            if (baseTitle(gameName) != baseTitle(chtName)) return 0
            val gameTags = tags(gameName)
            val chtTags = tags(chtName) - setOf("code breaker", "action replay", "gameshark", "gameshark sp", "codebreaker")
            if (chtName.substringBefore(" (Code Breaker)").substringBefore(" (Action Replay)")
                    .substringBefore(" (GameShark)") == gameName) return 100
            var s = 60
            val regionOverlap = gameTags intersect chtTags
            s += minOf(30, regionOverlap.size * 10)
            if ("world" in chtTags) s += 5
            return minOf(s, 99)
        }
    }

    /** 主要入口：依遊戲身分回傳排序後的候選清單 */
    fun findCandidates(id: GameIdentity): List<CheatCandidate> = when (id.system) {
        GameSystem.N3DS -> find3ds(id)
        GameSystem.GC, GameSystem.WII -> id.gameCode?.takeIf { it.length == 6 }?.let {
            listOf(CheatCandidate("WiiRD $it", "$GECKO_DB${encodePath(it)}", CheatFormat.GECKO, 100))
        }.orEmpty()
        // Eden 沒有可靠的公開資料庫，由使用者自己匯入
        GameSystem.SWITCH -> emptyList()
        else -> findLibretro(id)
    }

    fun download(candidate: CheatCandidate): List<Cheat> {
        val text = http.getText(candidate.url)
        return when (candidate.format) {
            CheatFormat.GATEWAY_AR -> GatewayFormat.parse(text)
            CheatFormat.GECKO -> DolphinCheats.parseGeckoText(text)
            else -> ChtFormat.parse(text)
        }
    }

    // ---------- GB / GBC / GBA / NDS ----------

    fun resolveGameNames(id: GameIdentity): List<String> {
        val dat = cache.dat(id.system) ?: DatIndex.parse(http.getText(datUrl(id.system)).reader())
            .also { cache.putDat(id.system, it) }
        id.crc32Hex?.let { crc -> dat.nameForCrc(crc)?.let { return listOf(it) } }
        // CRC 對不到（改過的 ROM / 修正檔）→ 以遊戲代碼找所有版本
        id.gameCode?.let { code -> dat.namesForSerial(code).takeIf { it.isNotEmpty() }?.let { return it } }
        return listOfNotNull(id.internalTitle.takeIf { it.isNotBlank() })
    }

    private fun findLibretro(id: GameIdentity): List<CheatCandidate> {
        val names = resolveGameNames(id)
        val files = libretroChtFiles(id.system)
        return names.flatMap { name ->
            files.map { f -> f to score(name, f) }
        }
            .filter { it.second > 0 }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
            .map { (file, s) ->
                CheatCandidate(
                    displayName = file.removeSuffix(".cht"),
                    url = "$RAW/$LIBRETRO_DB/master/" + encodePath("cht/${id.system.datName}/$file"),
                    format = CheatFormat.LIBRETRO_CHT,
                    score = s,
                )
            }
            .sortedByDescending { it.score }
    }

    @Serializable private data class Tree(val tree: List<TreeEntry> = emptyList(), val truncated: Boolean = false)
    @Serializable private data class TreeEntry(val path: String, val type: String, val sha: String)

    private fun libretroChtFiles(system: GameSystem): List<String> {
        cache.fileList("cht/${system.datName}")?.let { return it }
        val root = json.decodeFromString<Tree>(http.getText("https://api.github.com/repos/$LIBRETRO_DB/git/trees/master"))
        val chtSha = root.tree.first { it.path == "cht" && it.type == "tree" }.sha
        val cht = json.decodeFromString<Tree>(http.getText("https://api.github.com/repos/$LIBRETRO_DB/git/trees/$chtSha"))
        val sysSha = cht.tree.firstOrNull { it.path == system.datName && it.type == "tree" }?.sha
            ?: return emptyList<String>().also { cache.putFileList("cht/${system.datName}", it) }
        val dir = json.decodeFromString<Tree>(http.getText("https://api.github.com/repos/$LIBRETRO_DB/git/trees/$sysSha"))
        val list = dir.tree.filter { it.type == "blob" && it.path.endsWith(".cht") }.map { it.path }
        cache.putFileList("cht/${system.datName}", list)
        return list
    }

    // ---------- 3DS ----------

    private fun find3ds(id: GameIdentity): List<CheatCandidate> {
        val titleId = id.titleId?.uppercase() ?: return emptyList()
        val paths = cache.fileList("ctrpf") ?: run {
            val t = json.decodeFromString<Tree>(http.getText("https://api.github.com/repos/$CTRPF_DB/git/trees/master?recursive=1"))
            t.tree.filter { it.type == "blob" && it.path.startsWith("Cheats/") && it.path.endsWith(".txt") }
                .map { it.path }
                .also { cache.putFileList("ctrpf", it) }
        }
        return paths
            .filter { it.substringAfterLast('/').removeSuffix(".txt").equals(titleId, ignoreCase = true) }
            .map { p ->
                CheatCandidate(
                    displayName = p.split('/').getOrElse(1) { titleId },
                    url = "$RAW/$CTRPF_DB/master/" + encodePath(p),
                    format = CheatFormat.GATEWAY_AR,
                    score = 100,
                )
            }
    }
}

/** 索引快取。App 端可實作成寫入 filesDir 的版本。 */
interface CheatIndexCache {
    fun dat(system: GameSystem): DatIndex?
    fun putDat(system: GameSystem, index: DatIndex)
    fun fileList(key: String): List<String>?
    fun putFileList(key: String, list: List<String>)

    class InMemory : CheatIndexCache {
        private val dats = HashMap<GameSystem, DatIndex>()
        private val lists = HashMap<String, List<String>>()
        override fun dat(system: GameSystem) = dats[system]
        override fun putDat(system: GameSystem, index: DatIndex) { dats[system] = index }
        override fun fileList(key: String) = lists[key]
        override fun putFileList(key: String, list: List<String>) { lists[key] = list }
    }
}
