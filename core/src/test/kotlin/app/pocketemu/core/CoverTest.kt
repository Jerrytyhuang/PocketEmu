package app.pocketemu.core

import app.pocketemu.core.cheats.DatIndex
import app.pocketemu.core.covers.*
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.net.UrlConnectionHttpClient
import app.pocketemu.core.rom.ByteArrayRomSource
import app.pocketemu.core.rom.GameIdentity
import org.junit.Assume.assumeTrue
import kotlin.test.*

class CoverTest {
    private val index = CoverIndex(listOf(
        "Legend of Zelda, The - The Minish Cap (Europe)", "Legend of Zelda, The - The Minish Cap (USA)",
        "Pokemon - Emerald Version (USA, Europe)", "Mario _ Luigi - Superstar Saga (USA)", "Metroid Fusion (USA) (Beta)", "Metroid Fusion (Japan)",
    ))

    private object NoCache : CoverCache { override fun read(key: String): String? = null; override fun write(key: String, text: String) {} }

    @Test fun matching() {
        assertEquals("Mario _ Luigi - Superstar Saga (USA)", index.match(listOf("Mario & Luigi - Superstar Saga (USA)")))
        assertEquals("Legend of Zelda, The - The Minish Cap (Europe)", index.match(listOf("The Legend of Zelda - The Minish Cap (Europe)")))
        assertEquals("Metroid Fusion (Japan)", index.match(listOf("Metroid Fusion")), "不該挑到 Beta")
        assertNull(index.match(listOf("Pokemon"))); assertNull(index.match(listOf("寶可夢 綠寶石")))
    }

    @Test fun gameCodesFromPrefixedSerials() {
        val dat = DatIndex.parse("game (\n name \"EON (USA)\"\n rom ( name \"x\" crc 6C5E9AC5 serial \"DL-DOL-GENE-USA\" )\n)\n".reader())
        assertEquals(listOf("EON (USA)"), dat.namesForGameCode("GENE"))
        assertEquals("BTVJ", CoverFinder.gameCode4(GameIdentity(GameSystem.N3DS, "", "CTR-P-BTVJ", null, null, true)))
        assertEquals("GALE", CoverFinder.gameCode4(GameIdentity(GameSystem.GC, "", "GALE01", null, null, true)))
    }

    @Test fun romIsOnlyReadWhenFileNameFails() {
        val api = "https://api.github.com/repos/libretro-thumbnails/Nintendo_-_Game_Boy_Advance/git/trees/master:Named_Boxarts"
        val finder = CoverFinder(FakeHttp(mapOf(api to """{"tree":[{"path":"Metroid Fusion (USA).png"}]}""")), NoCache)
        assertEquals("Metroid Fusion (USA)", finder.find(GameSystem.GBA, "Metroid Fusion") { fail("不該讀 ROM") })
        assertNull(finder.find(GameSystem.GBA, "未知") { null })
    }

    @Test fun ndsIcon() {
        val r = ByteArray(0x1000); r[0x69] = 0x02 // banner 在 0x200
        r[0x200] = 1
        r[0x220] = 0x01                              // 第一個像素：色 1
        r[0x222 + 0x200] = 0x1F                      // 色 1 = 純紅
        val i = EmbeddedIcon.nds(ByteArrayRomSource("a.nds", r))!!
        assertEquals(0xFFFF0000.toInt(), i.argb[0]); assertEquals(0, i.argb[1])
        assertNull(EmbeddedIcon.nds(ByteArrayRomSource("a.nds", ByteArray(0x1000))))
    }

    /** 每個主機都實際連線查一次。執行：POCKETEMU_LIVE=1 */
    @Test fun liveCovers() {
        assumeTrue(System.getenv("POCKETEMU_LIVE") == "1")
        val f = CoverFinder(UrlConnectionHttpClient(), NoCache)
        mapOf(
            GameSystem.NES to "Super Mario Bros.", GameSystem.SNES to "Super Metroid", GameSystem.GB to "Tetris",
            GameSystem.GBC to "Pokemon - Crystal Version", GameSystem.GBA to "Metroid Fusion", GameSystem.NDS to "Mario Kart DS",
            GameSystem.N3DS to "Mario Kart 7", GameSystem.GC to "Super Mario Sunshine", GameSystem.WII to "Mario Kart Wii",
        ).entries.parallelStream().forEach { (s, t) ->
            val n = f.find(s, t) { null }
            println("$s → $n")
            assertTrue(f.download(s, assertNotNull(n, "$s $t"))!!.size > 1000)
        }
        // 中文檔名：靠遊戲代碼（DAT 序號）
        listOf(
            GameIdentity(GameSystem.GBA, "x", "AMTE", null, null, true), GameIdentity(GameSystem.GC, "x", "GENE01", null, null, true),
            GameIdentity(GameSystem.WII, "x", "SOIE01", null, null, true), GameIdentity(GameSystem.N3DS, "x", "CTR-P-BTVJ", null, null, true),
        ).forEach { id -> println("${id.gameCode} → " + assertNotNull(f.find(id.system, "中文檔名") { id }, id.gameCode)) }
    }
}
