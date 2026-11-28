package app.pocketemu.core

import app.pocketemu.core.gpu.*
import app.pocketemu.core.model.GameSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GpuTest {
    private fun info(renderer: String, vk: Int? = VkVersion.make(1, 3), api: Int = 34, ram: Long = 8000, cores: Int = 8) =
        GpuInfo(glRenderer = renderer, vulkanApiVersion = vk, androidApi = api, totalRamMb = ram, cpuCores = cores)

    @Test fun parsesFamilies() {
        assertEquals(GpuFamily.Adreno(740), GpuFamily.parse("Adreno (TM) 740"))
        assertEquals(GpuFamily.Adreno(830), GpuFamily.parse("Adreno (TM) 830"))
        val mali = GpuFamily.parse("Mali-G715-Immortalis MC11")
        assertIs<GpuFamily.Mali>(mali); assertEquals(MaliArch.FIFTH_GEN, mali.architecture)
        val immortalis = GpuFamily.parse("Immortalis-G720 MC12")
        assertIs<GpuFamily.Mali>(immortalis); assertEquals("G720", immortalis.series)
        assertEquals(MaliArch.BIFROST, (GpuFamily.parse("Mali-G52 MC2") as GpuFamily.Mali).architecture)
        assertEquals(GpuFamily.Xclipse(940), GpuFamily.parse("Samsung Xclipse 940"))
        assertIs<GpuFamily.PowerVR>(GpuFamily.parse("PowerVR Rogue GE8320"))
        assertIs<GpuFamily.Unknown>(GpuFamily.parse("llvmpipe"))
    }

    @Test fun vulkanVersionPacking() {
        val i = info("x", VkVersion.make(1, 1, 128))
        assertEquals("1.1.128", i.vulkanVersionString)
        assertTrue(i.hasVulkanAtLeast(1, 1))
        assertTrue(!i.hasVulkanAtLeast(1, 3))
    }

    @Test fun adreno740GetsStableTurnip() {
        val r = DriverRecommender.recommend(info("Adreno (TM) 740"), GameSystem.N3DS)
        assertEquals(GraphicsApi.VULKAN, r.api)
        assertEquals(DriverChoice.Turnip(TurnipTarget.A7XX, Channel.STABLE), r.driver)
        assertEquals(Confidence.HIGH, r.confidence)
    }

    @Test fun adreno8EliteDefaultsToSystemWithOptionalTurnip() {
        val r = DriverRecommender.recommend(info("Adreno (TM) 830"), GameSystem.N3DS)
        assertEquals(DriverChoice.System, r.driver)
        assertEquals(DriverChoice.Turnip(TurnipTarget.A8XX, Channel.EXPERIMENTAL), r.optional)
    }

    /** Galaxy Z Flip 各代的建議（Flip5：8 Gen 2 / Adreno 740；Flip6：8 Gen 3 / Adreno 750；Flip7：Exynos 2500 / Xclipse 950） */
    @Test fun galaxyZFlipGenerations() {
        val flip5 = DriverRecommender.recommend(info("Adreno (TM) 740"), GameSystem.N3DS)
        assertEquals(DriverChoice.Turnip(TurnipTarget.A7XX, Channel.STABLE), flip5.driver)
        val flip6 = DriverRecommender.recommend(info("Adreno (TM) 750"), GameSystem.N3DS)
        assertEquals(DriverChoice.Turnip(TurnipTarget.A7XX, Channel.STABLE), flip6.driver)
        val flip7 = DriverRecommender.recommend(info("Samsung Xclipse 950"), GameSystem.N3DS)
        assertEquals(GraphicsApi.VULKAN, flip7.api); assertEquals(DriverChoice.System, flip7.driver)
    }

    @Test fun oldAdrenoUsesGles() {
        val r = DriverRecommender.recommend(info("Adreno (TM) 540"), GameSystem.N3DS)
        assertEquals(GraphicsApi.OPENGL_ES, r.api); assertEquals(DriverChoice.System, r.driver)
    }

    @Test fun maliRules() {
        assertEquals(GraphicsApi.VULKAN, DriverRecommender.recommend(info("Mali-G710 MC10"), GameSystem.N3DS).api)
        assertEquals(GraphicsApi.OPENGL_ES, DriverRecommender.recommend(info("Mali-G52 MC2"), GameSystem.N3DS).api)
        assertEquals(GraphicsApi.OPENGL_ES, DriverRecommender.recommend(info("Mali-G710", vk = null), GameSystem.N3DS).api)
    }

    @Test fun oldAndroidIsLowConfidence() {
        val r = DriverRecommender.recommend(info("Adreno (TM) 740", api = 28), GameSystem.N3DS)
        assertEquals(Confidence.LOW, r.confidence)
    }

    @Test fun twoDSystemsAlwaysGles() {
        DriverRecommender.recommendAll(info("Adreno (TM) 740")).filter { it.system in setOf(GameSystem.GB, GameSystem.GBA) }
            .forEach { assertEquals(GraphicsApi.OPENGL_ES, it.api) }
    }

    @Test fun ndsDependsOnCpu() {
        assertEquals(GraphicsApi.SOFTWARE, DriverRecommender.recommend(info("Mali-G57", cores = 8), GameSystem.NDS).api)
        assertEquals(GraphicsApi.OPENGL_ES, DriverRecommender.recommend(info("Mali-G57", cores = 4, ram = 3000), GameSystem.NDS).api)
    }

    @Test fun catalogClassifies() {
        assertEquals(setOf(TurnipTarget.A8XX), DriverCatalog.classify("Turnip-v27.0.0-20261128-A8xx.zip"))
        assertEquals(setOf(TurnipTarget.A8XX), DriverCatalog.classify("turnip_a8xx.zip"))
        assertEquals(setOf(TurnipTarget.A6XX, TurnipTarget.A7XX), DriverCatalog.classify("Turnip-v27.0.0-20261128.zip"))
        assertEquals(setOf(TurnipTarget.A7XX), DriverCatalog.classify("Turnip-v27.0.0-20261128-710-720-Test.zip"))
        assertEquals(setOf(710, 720), DriverCatalog.modelsIn("Turnip-v27.0.0-20261128-710-720-Test.zip"))
        assertEquals(emptySet(), DriverCatalog.modelsIn("Turnip_v26.0.0_R8.zip"))
        assertEquals(emptySet(), DriverCatalog.classify("readme.zip"))
        assertTrue(!DriverCatalog.isUsableOnAndroid("Turnip-v27.0.0-20261128-Linux.zip"))
        assertTrue(!DriverCatalog.isUsableOnAndroid("Turnip-v27.0.0-20261128-Wayland.zip"))
        assertTrue(!DriverCatalog.isUsableOnAndroid("Qualcomm_840_adpkg.zip"))
        assertTrue(!DriverCatalog.isUsableOnAndroid("symbols-1dfe.tsv.gz"))
    }

    private val releases = """
    [
      {"tag_name":"v27","published_at":"2026-11-28T00:00:00Z","prerelease":false,
       "assets":[
         {"name":"Turnip-v27-710-720-Test.zip","browser_download_url":"https://x/710.zip"},
         {"name":"Turnip-v27-710-720-Test-Linux.zip","browser_download_url":"https://x/710linux.zip"},
         {"name":"Turnip-v27-8G2-OneUI.zip","browser_download_url":"https://x/oneui.zip"},
         {"name":"Turnip-v27-A8xx.zip","browser_download_url":"https://x/a8.zip"},
         {"name":"Turnip-v27-Linux.zip","browser_download_url":"https://x/linux.zip"},
         {"name":"Turnip-v27.zip","browser_download_url":"https://x/v27.zip"}]},
      {"tag_name":"v26","published_at":"2026-08-01T00:00:00Z","prerelease":false,
       "assets":[
         {"name":"Turnip_v26_Gmem.zip","browser_download_url":"https://x/v26gmem.zip"},
         {"name":"Turnip_v26.zip","browser_download_url":"https://x/v26.zip"},
         {"name":"Qualcomm_819.zip","browser_download_url":"https://x/q.zip"}]}
    ]""".trimIndent()

    @Test fun catalogPicksRightPackageForDevice() {
        val pkgs = DriverCatalog.parseReleases(DriverCatalog.DEFAULT_SOURCES[1], releases)
        assertEquals(6, pkgs.size) // Linux 版與原廠封裝被排除
        val c = DriverCatalog(FakeHttp(emptyMap()))
        val a7Stable = DriverChoice.Turnip(TurnipTarget.A7XX, Channel.STABLE)
        val a7Exp = DriverChoice.Turnip(TurnipTarget.A7XX, Channel.EXPERIMENTAL)

        // 一般 Adreno 740：最新的通用標準版，不會拿到 710-720 測試包或 OneUI 特化版
        assertEquals("https://x/v27.zip", c.pickBest(pkgs, a7Stable, 740)?.downloadUrl)
        // 三星 Adreno 740：OneUI 8G2 特化版
        assertEquals("https://x/oneui.zip", c.pickBest(pkgs, a7Stable, 740, isSamsung = true)?.downloadUrl)
        // Adreno 720 穩定頻道：測試包被排除 → 通用版；實驗頻道 → 指定型號測試包
        assertEquals("https://x/v27.zip", c.pickBest(pkgs, a7Stable, 720)?.downloadUrl)
        assertEquals("https://x/710.zip", c.pickBest(pkgs, a7Exp, 720)?.downloadUrl)
        // Adreno 830：只拿 A8xx 包
        assertEquals("https://x/a8.zip", c.pickBest(pkgs, DriverChoice.Turnip(TurnipTarget.A8XX, Channel.EXPERIMENTAL), 830)?.downloadUrl)
        // 只剩 v26 時，標準版優先於 Gmem
        val v26 = pkgs.filter { it.releaseTag == "v26" }
        assertEquals("https://x/v26.zip", c.pickBest(v26, a7Stable, 650)?.downloadUrl)
        assertNotNull(c.pickBest(pkgs, DriverChoice.Turnip(TurnipTarget.A6XX, Channel.STABLE), 650))
    }
}
