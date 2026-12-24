package app.pocketemu.core

import app.pocketemu.core.cheats.CheatFinder
import app.pocketemu.core.gpu.Channel
import app.pocketemu.core.gpu.DriverCatalog
import app.pocketemu.core.gpu.DriverChoice
import app.pocketemu.core.gpu.TurnipTarget
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.net.UrlConnectionHttpClient
import app.pocketemu.core.rom.GameIdentity
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

/** 實際連線 GitHub 的整合測試。執行：POCKETEMU_LIVE=1 ./gradlew :core:test --tests '*LiveNetworkTest*' */
class LiveNetworkTest {
    private val live = System.getenv("POCKETEMU_LIVE") == "1"
    private val http = UrlConnectionHttpClient()

    @Test fun gbaCheatsFromLibretro() {
        assumeTrue(live)
        // 007 - Everything or Nothing (USA, Europe)，CRC 取自 No-Intro DAT
        val id = GameIdentity(GameSystem.GBA, "007 EON", "BJBE", null, 0x9D4F1E18L, true)
        val finder = CheatFinder(http)
        val c = finder.findCandidates(id)
        println("GBA 候選：" + c.take(3))
        assertTrue(c.isNotEmpty())
        val cheats = finder.download(c.first())
        println("下載 ${cheats.size} 筆，例：${cheats.firstOrNull()}")
        assertTrue(cheats.isNotEmpty())
    }

    @Test fun gameCubeAndWiiCheatsFromWiird() {
        assumeTrue(live)
        val finder = CheatFinder(http)
        for ((sys, code) in listOf(GameSystem.WII to "RMCE01", GameSystem.GC to "GALE01")) {
            val list = finder.download(finder.findCandidates(GameIdentity(sys, "x", code, null, null, true)).single())
            println("$code：${list.size} 個，例：${list.firstOrNull()}")
            assertTrue(list.size >= 4)
        }
    }

    @Test fun threeDsCheatsFromCtrpf() {
        assumeTrue(live)
        val id = GameIdentity(GameSystem.N3DS, "x", null, "000400000008FE00", null, true)
        val finder = CheatFinder(http)
        val c = finder.findCandidates(id)
        println("3DS 候選：$c")
        assertTrue(c.isNotEmpty())
        assertTrue(finder.download(c.first()).isNotEmpty())
    }

    @Test fun driverCatalog() {
        assumeTrue(live)
        val catalog = DriverCatalog(http)
        val pkgs = catalog.fetch()
        println("驅動包 ${pkgs.size} 個，來源：" + pkgs.groupingBy { it.source.repo }.eachCount())
        println("Adreno 740 穩定：" + catalog.pickBest(pkgs, DriverChoice.Turnip(TurnipTarget.A7XX, Channel.STABLE), 740)?.let { "${it.source.repo} ${it.releaseTag} ${it.assetName}" })
        println("三星 740：" + catalog.pickBest(pkgs, DriverChoice.Turnip(TurnipTarget.A7XX, Channel.STABLE), 740, isSamsung = true)?.assetName)
        println("A8xx 實驗：" + catalog.pickBest(pkgs, DriverChoice.Turnip(TurnipTarget.A8XX, Channel.EXPERIMENTAL), 830)?.let { "${it.source.repo} ${it.releaseTag} ${it.assetName}" })
        assertTrue(pkgs.isNotEmpty())
    }
}
