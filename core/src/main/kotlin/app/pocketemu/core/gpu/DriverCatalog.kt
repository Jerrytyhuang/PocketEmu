package app.pocketemu.core.gpu

import app.pocketemu.core.net.HttpClient
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 社群驅動來源（GitHub Releases）。可在 App 設定中新增 / 停用。 */
data class DriverSource(val owner: String, val repo: String, val note: String) {
    val releasesApi get() = "https://api.github.com/repos/$owner/$repo/releases?per_page=30"
}

data class DriverPackage(
    val source: DriverSource,
    val releaseTag: String,
    val releaseName: String,
    val publishedAt: String,
    val prerelease: Boolean,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val targets: Set<TurnipTarget>,
    /** 檔名指定的型號（例如 "710-720-Test" → {710, 720}）；空集合代表通用 */
    val forModels: Set<Int> = emptySet(),
    /** 三星 One UI + Snapdragon 8 Gen 2（Adreno 740）特化版 */
    val oneUi8Gen2: Boolean = false,
    /** 檔名標示 Test / experimental，或 GitHub 標為 prerelease */
    val experimental: Boolean = false,
    /** Gmem / Sysmem / patched / AIO 等變體；null 為標準版 */
    val variant: String? = null,
)

@Serializable
internal data class GhRelease(
    @SerialName("tag_name") val tagName: String,
    val name: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    val assets: List<GhAsset> = emptyList(),
)

@Serializable
internal data class GhAsset(
    val name: String,
    @SerialName("browser_download_url") val downloadUrl: String,
    val size: Long = 0,
)

class DriverCatalog(private val http: HttpClient) {

    companion object {
        val DEFAULT_SOURCES = listOf(
            DriverSource("K11MCH1", "AdrenoToolsDrivers", "整理多種 Turnip / 原廠封裝，最常被推薦"),
            DriverSource("The412Banner", "Banners-Turnip", "有 A8xx（Snapdragon 8 Elite）實驗性版本"),
            DriverSource("Weab-chan", "freedreno_turnip-CI", "Mesa 主線自動建置"),
        )

        private val json = Json { ignoreUnknownKeys = true }

        /** 由檔名推測驅動適用的 GPU 世代 */
        fun classify(assetName: String): Set<TurnipTarget> {
            val n = assetName.lowercase()
            val out = mutableSetOf<TurnipTarget>()
            if (Regex("""a8xx|gen8|8[_\-\s]?elite""").containsMatchIn(n)) out += TurnipTarget.A8XX
            if ("a7xx" in n) out += TurnipTarget.A7XX
            if ("a6xx" in n) out += TurnipTarget.A6XX
            modelsIn(assetName).forEach { m ->
                when (m / 100) { 6 -> out += TurnipTarget.A6XX; 7 -> out += TurnipTarget.A7XX; 8 -> out += TurnipTarget.A8XX }
            }
            // 8G2 = Snapdragon 8 Gen 2 = Adreno 740
            if (Regex("""8g2|8gen2""").containsMatchIn(n)) out += TurnipTarget.A7XX
            // 沒標註世代的一般 Turnip 包，通常同時支援 A6xx / A7xx
            if (out.isEmpty() && "turnip" in n) out += setOf(TurnipTarget.A6XX, TurnipTarget.A7XX)
            return out
        }

        /** 檔名中獨立的三位數 Adreno 型號，排除版本號與日期（如 v27.0.0-20261128） */
        fun modelsIn(assetName: String): Set<Int> =
            Regex("""(?<![\d.])([678]\d\d)(?![\d.])""").findAll(assetName.substringBeforeLast('.'))
                .map { it.groupValues[1].toInt() }.toSet()

        /** 桌面 Linux / Wayland 版、除錯符號、Qualcomm 原廠封裝（不可重新散布）都不是 App 能用的 */
        fun isUsableOnAndroid(assetName: String): Boolean {
            val n = assetName.lowercase()
            if (!n.endsWith(".zip")) return false
            if (Regex("""linux|wayland|symbols|qualcomm|\bqcom\b|official|stock""").containsMatchIn(n)) return false
            return true
        }

        private fun variantOf(n: String): String? = listOf("gmem", "sysmem", "patched", "aio", "ui_glitch")
            .firstOrNull { it in n.lowercase() }

        internal fun parseReleases(source: DriverSource, body: String): List<DriverPackage> =
            json.decodeFromString<List<GhRelease>>(body)
                .filter { !it.draft }
                .flatMap { rel ->
                    rel.assets
                        .filter { isUsableOnAndroid(it.name) }
                        .mapNotNull { asset ->
                            val targets = classify(asset.name)
                            if (targets.isEmpty()) return@mapNotNull null
                            val n = asset.name.lowercase()
                            DriverPackage(
                                source, rel.tagName, rel.name ?: rel.tagName, rel.publishedAt ?: "",
                                rel.prerelease, asset.name, asset.downloadUrl, asset.size, targets,
                                forModels = modelsIn(asset.name),
                                oneUi8Gen2 = Regex("""8g2|8gen2""").containsMatchIn(n) && Regex("""oneui""").containsMatchIn(n),
                                experimental = rel.prerelease || Regex("""test|experimental""").containsMatchIn(n),
                                variant = variantOf(n),
                            )
                        }
                }
    }

    fun fetch(sources: List<DriverSource> = DEFAULT_SOURCES): List<DriverPackage> =
        sources.flatMap { src ->
            runCatching { parseReleases(src, http.getText(src.releasesApi)) }.getOrDefault(emptyList())
        }

    /**
     * 依推薦結果與實際裝置挑出最適合的驅動包。
     *  1. 世代符合；指定型號的包只給該型號；One UI 8G2 特化版只給三星 Adreno 740
     *  2. 穩定頻道排除 Test / experimental / prerelease
     *  3. 排序：指定型號完全符合 > 發布時間新 > 標準版（非 Gmem/Sysmem/patched）
     */
    fun pickBest(
        packages: List<DriverPackage>,
        choice: DriverChoice.Turnip,
        adrenoModel: Int,
        isSamsung: Boolean = false,
    ): DriverPackage? {
        val wantOneUi = isSamsung && adrenoModel == 740
        return packages
            .asSequence()
            .filter { choice.target in it.targets }
            .filter { it.forModels.isEmpty() || adrenoModel in it.forModels }
            .filter { !it.oneUi8Gen2 || wantOneUi }
            .filter { choice.channel == Channel.EXPERIMENTAL || !it.experimental }
            .maxWithOrNull(
                compareBy<DriverPackage> { adrenoModel in it.forModels || (wantOneUi && it.oneUi8Gen2) }
                    .thenBy { it.publishedAt }
                    .thenBy { it.variant == null },
            )
    }
}
