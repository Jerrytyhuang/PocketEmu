package app.pocketemu.core.gpu

import app.pocketemu.core.model.GameSystem

enum class GraphicsApi(val label: String) { VULKAN("Vulkan"), OPENGL_ES("OpenGL ES"), SOFTWARE("軟體渲染") }

sealed interface DriverChoice {
    val label: String

    data object System : DriverChoice {
        override val label = "系統內建驅動"
    }

    /** Mesa Turnip（開源 Adreno Vulkan 驅動），透過 libadrenotools 在 App 行程內載入 */
    data class Turnip(val target: TurnipTarget, val channel: Channel) : DriverChoice {
        override val label get() = "Turnip（${target.label}，${channel.label}）"
    }
}

enum class TurnipTarget(val label: String) { A6XX("A6xx"), A7XX("A7xx"), A8XX("A8xx") }
enum class Channel(val label: String) { STABLE("穩定"), EXPERIMENTAL("實驗性") }
enum class Confidence { HIGH, MEDIUM, LOW }

data class DriverRecommendation(
    val system: GameSystem,
    val api: GraphicsApi,
    val driver: DriverChoice,
    val confidence: Confidence,
    val reasons: List<String>,
    /** 自動測試失敗時要退回的設定 */
    val fallbackApi: GraphicsApi,
    /** 只有選項、不會預設啟用的進階建議（例如 8 Elite 的實驗性 Turnip） */
    val optional: DriverChoice? = null,
)

/**
 * 依 GPU 家族 + 主機給出建議。規則集中在這裡，之後根據實機回報調整表格即可。
 *
 * 規則依據（2026-11）：
 *  - Turnip 只支援 A6xx 以上；Mesa 26.0 起正式納入 A8xx，但社群包仍標示為實驗性
 *  - Azahar 2127 起允許非 Snapdragon 載入自訂驅動，但 Mali 回報不穩，因此不預設
 *  - Qualcomm 原廠驅動不可重新散布，App 只內建 / 下載 Turnip（MIT 授權）
 */
object DriverRecommender {

    /** Mesa 上游已穩定支援、社群回報良好的 Adreno 型號 */
    private val TURNIP_STABLE = setOf(
        615, 616, 618, 619, 620, 630, 640, 642, 643, 644, 650, 660, 663, 680, 690,
        725, 730, 740, 750,
    )

    /** 有 Turnip 包但驗證不足（低階 A6xx、A7xx 中低階如 710/720/722/732/735） */
    private val TURNIP_EXPERIMENTAL = setOf(605, 608, 610, 612, 613, 710, 720, 722, 732, 735)

    /**
     * NDS 用 melonDS 軟體渲染（多執行緒）或 OpenGL 渲染。推薦畫面與實際開遊戲共用這個判斷。
     * 記憶體門檻 3500 MB：標示 4 GB 的手機實際回報約 3.7～3.9 GB。
     */
    fun ndsPrefersSoftware(cpuCores: Int, totalRamMb: Long): Boolean = cpuCores >= 6 && totalRamMb >= 3500

    fun recommendAll(info: GpuInfo): List<DriverRecommendation> =
        GameSystem.entries.filter { it != GameSystem.GBC }.map { recommend(info, it) }

    fun recommend(info: GpuInfo, system: GameSystem): DriverRecommendation {
        val family = GpuFamily.parse(info.glRenderer)
        return when (system) {
            GameSystem.NES, GameSystem.SNES, GameSystem.GB, GameSystem.GBC, GameSystem.GBA -> DriverRecommendation(
                system, GraphicsApi.OPENGL_ES, DriverChoice.System, Confidence.HIGH,
                listOf("2D 主機由 CPU 模擬，GPU 只負責輸出畫面與濾鏡，系統 OpenGL ES 驅動最穩定。"),
                fallbackApi = GraphicsApi.OPENGL_ES,
            )
            GameSystem.NDS -> recommendNds(info, family)
            GameSystem.N3DS -> recommend3ds(info, family)
            GameSystem.GC, GameSystem.WII -> DriverRecommendation(
                system, GraphicsApi.OPENGL_ES, DriverChoice.System, Confidence.MEDIUM,
                listOf("內建 Dolphin 使用系統的 OpenGL ES 驅動。太慢時先降低內部解析度，或改用外部 Dolphin（支援 Vulkan）。"),
                fallbackApi = GraphicsApi.VULKAN,
            )
            GameSystem.SWITCH -> recommendExternal(info, family, system)
        }
    }

    /** Eden：驅動要在 Eden 裡選，這裡沿用 3DS 的 GPU 判斷給出建議 */
    private fun recommendExternal(info: GpuInfo, family: GpuFamily, system: GameSystem): DriverRecommendation {
        val base = recommend3ds(info, family)
        val turnip = base.driver is DriverChoice.Turnip
        val reasons = mutableListOf<String>()
        reasons += "由 Eden 執行，只支援 Vulkan。"
        if (info.totalRamMb in 1 until 7000) reasons += "記憶體 ${info.totalRamMb} MB，Switch 遊戲建議 8 GB 以上。"
        reasons += if (turnip) "${family.label} 可用下方下載的 Turnip 驅動；先試系統驅動，畫面有錯再換。" else "${family.label} 先使用系統驅動。"
        return base.copy(
            system = system,
            api = GraphicsApi.VULKAN,
            confidence = if (base.confidence == Confidence.LOW) Confidence.LOW else Confidence.MEDIUM,
            reasons = reasons,
            fallbackApi = GraphicsApi.VULKAN,
        )
    }

    private fun recommendNds(info: GpuInfo, family: GpuFamily): DriverRecommendation {
        // melonDS 的軟體渲染器精準度最高，多執行緒在 6 核以上很順；GL 渲染器可提高解析度
        val strongCpu = ndsPrefersSoftware(info.cpuCores, info.totalRamMb)
        val reasons = mutableListOf<String>()
        val api = if (strongCpu) {
            reasons += "CPU ${info.cpuCores} 核、記憶體 ${info.totalRamMb} MB，建議 melonDS 軟體渲染（多執行緒），相容性最佳。"
            reasons += "想要高解析度 3D 可改用 OpenGL 渲染器並提高內部解析度。"
            GraphicsApi.SOFTWARE
        } else {
            reasons += "裝置效能較弱，建議 melonDS OpenGL 渲染器，把 3D 工作交給 GPU。"
            GraphicsApi.OPENGL_ES
        }
        if (family is GpuFamily.PowerVR) reasons += "PowerVR 的 GLES 驅動品質不一，遇到畫面錯誤請切回軟體渲染。"
        return DriverRecommendation(
            GameSystem.NDS, api, DriverChoice.System, Confidence.HIGH, reasons,
            fallbackApi = if (api == GraphicsApi.SOFTWARE) GraphicsApi.OPENGL_ES else GraphicsApi.SOFTWARE,
        )
    }

    private fun recommend3ds(info: GpuInfo, family: GpuFamily): DriverRecommendation {
        val sys = GameSystem.N3DS
        val reasons = mutableListOf<String>()
        if (info.androidApi < 29) {
            return DriverRecommendation(
                sys, GraphicsApi.OPENGL_ES, DriverChoice.System, Confidence.LOW,
                listOf("Android 版本低於 10，新版 Azahar 不支援，只能使用 OpenGL ES 舊路線。"),
                fallbackApi = GraphicsApi.OPENGL_ES,
            )
        }
        if (info.totalRamMb in 1 until 3000) reasons += "記憶體不足 3 GB，3DS 遊戲可能會卡頓或閃退。"
        val vulkanOk = info.hasVulkanAtLeast(1, 1)

        return when (family) {
            is GpuFamily.Adreno -> recommendAdreno3ds(family, vulkanOk, reasons)

            is GpuFamily.Mali -> when (family.architecture) {
                MaliArch.VALHALL, MaliArch.FIFTH_GEN -> DriverRecommendation(
                    sys, if (vulkanOk) GraphicsApi.VULKAN else GraphicsApi.OPENGL_ES, DriverChoice.System, Confidence.MEDIUM,
                    reasons + listOf(
                        "${family.label} 的系統 Vulkan 驅動成熟度足夠。",
                        "Mali 可以載入自訂驅動，但社群回報不穩，所以不預設啟用。",
                    ),
                    fallbackApi = GraphicsApi.OPENGL_ES,
                )
                else -> DriverRecommendation(
                    sys, GraphicsApi.OPENGL_ES, DriverChoice.System, Confidence.MEDIUM,
                    reasons + "${family.label} 的 Vulkan 驅動常有問題，OpenGL ES 較穩定。",
                    fallbackApi = GraphicsApi.OPENGL_ES,
                )
            }

            is GpuFamily.Xclipse -> DriverRecommendation(
                sys, GraphicsApi.VULKAN, DriverChoice.System, Confidence.MEDIUM,
                reasons + "Xclipse（RDNA）的 Vulkan 驅動比 OpenGL ES 好，建議 Vulkan + 系統驅動。",
                fallbackApi = GraphicsApi.OPENGL_ES,
            )

            is GpuFamily.PowerVR -> DriverRecommendation(
                sys, GraphicsApi.OPENGL_ES, DriverChoice.System, Confidence.LOW,
                reasons + "PowerVR 在 3DS 模擬上相容性較差，建議 OpenGL ES，並調低內部解析度。",
                fallbackApi = GraphicsApi.OPENGL_ES,
            )

            is GpuFamily.Unknown -> DriverRecommendation(
                sys, if (vulkanOk) GraphicsApi.VULKAN else GraphicsApi.OPENGL_ES, DriverChoice.System, Confidence.LOW,
                reasons + "無法辨識 GPU（${family.label}），使用保守設定；請執行驅動自動測試。",
                fallbackApi = GraphicsApi.OPENGL_ES,
            )
        }
    }

    private fun recommendAdreno3ds(
        family: GpuFamily.Adreno,
        vulkanOk: Boolean,
        reasons: MutableList<String>,
    ): DriverRecommendation {
        val sys = GameSystem.N3DS
        val target = when (family.generation) {
            6 -> TurnipTarget.A6XX
            7 -> TurnipTarget.A7XX
            8 -> TurnipTarget.A8XX
            else -> null
        }
        if (target == null || !vulkanOk) {
            return DriverRecommendation(
                sys, GraphicsApi.OPENGL_ES, DriverChoice.System, Confidence.MEDIUM,
                reasons + "${family.label} 不支援 Turnip（需要 A6xx 以上），Vulkan 也不穩，建議 OpenGL ES。",
                fallbackApi = GraphicsApi.OPENGL_ES,
            )
        }
        return when {
            target == TurnipTarget.A8XX -> DriverRecommendation(
                sys, GraphicsApi.VULKAN, DriverChoice.System, Confidence.MEDIUM,
                reasons + listOf(
                    "${family.label}（Snapdragon 8 Elite 系列）：Mesa 26.0 起正式支援，但社群 Turnip 包仍為實驗性。",
                    "預設使用系統 Vulkan 驅動；遇到畫面錯誤可在進階選項嘗試 A8xx Turnip。",
                ),
                fallbackApi = GraphicsApi.OPENGL_ES,
                optional = DriverChoice.Turnip(TurnipTarget.A8XX, Channel.EXPERIMENTAL),
            )
            family.model in TURNIP_STABLE -> DriverRecommendation(
                sys, GraphicsApi.VULKAN, DriverChoice.Turnip(target, Channel.STABLE), Confidence.HIGH,
                reasons + listOf(
                    "${family.label} 由 Mesa Turnip 完整支援；它修正了不少原廠驅動在模擬器上的畫面錯誤與效能問題。",
                    "首次啟用會自動跑 10 秒測試，失敗會退回系統驅動。",
                ),
                fallbackApi = GraphicsApi.VULKAN,
            )
            family.model in TURNIP_EXPERIMENTAL -> DriverRecommendation(
                sys, GraphicsApi.VULKAN, DriverChoice.System, Confidence.MEDIUM,
                reasons + "${family.label} 的 Turnip 支援驗證不足，預設用系統驅動，Turnip 列為選項。",
                fallbackApi = GraphicsApi.OPENGL_ES,
                optional = DriverChoice.Turnip(target, Channel.EXPERIMENTAL),
            )
            else -> DriverRecommendation(
                sys, GraphicsApi.VULKAN, DriverChoice.System, Confidence.LOW,
                reasons + "${family.label} 不在已知清單中，使用系統 Vulkan 驅動，建議執行驅動自動測試。",
                fallbackApi = GraphicsApi.OPENGL_ES,
                optional = DriverChoice.Turnip(target, Channel.EXPERIMENTAL),
            )
        }
    }
}
