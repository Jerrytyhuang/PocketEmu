package app.pocketemu.core

import app.pocketemu.core.layout.GameLayoutCalculator
import app.pocketemu.core.layout.Hinge
import app.pocketemu.core.layout.LayoutMode
import app.pocketemu.core.layout.PxRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GameLayoutTest {
    // Galaxy Z Flip 主螢幕：1080×2640，約 2.625 density（420dpi）
    private val d = 2.625f
    private val hingeMid = PxRect(0, 1318, 1080, 1322)

    @Test fun flexModeSplitsAtHinge() {
        val s = GameLayoutCalculator.compute(1080, 2640, d, Hinge(hingeMid, horizontal = true, halfOpened = true))
        assertEquals(LayoutMode.TABLETOP, s.mode)
        assertEquals(PxRect(0, 0, 1080, 1318), s.game)
        assertEquals(PxRect(0, 1322, 1080, 2640), s.pad)
    }

    @Test fun flatFlipIsTallPortrait() {
        val s = GameLayoutCalculator.compute(1080, 2640, d, Hinge(hingeMid, horizontal = true, halfOpened = false))
        assertEquals(LayoutMode.PORTRAIT, s.mode)
        // 22:9 長螢幕：手把區上限 420dp，其餘給遊戲
        assertTrue(kotlin.math.abs(s.pad.height - 420 * d) <= 1f, "手把區應封頂 420dp，實際 ${s.pad.height}px")
        assertTrue(s.game.height > s.pad.height)
    }

    @Test fun verticalHingeIsIgnored() {
        val s = GameLayoutCalculator.compute(2640, 1080, d, Hinge(PxRect(1318, 0, 1322, 1080), horizontal = false, halfOpened = true))
        assertEquals(LayoutMode.LANDSCAPE, s.mode)
    }

    @Test fun coverScreenIsCompact() {
        // Flip5 封面 720×748 @ ~1.9；Flip7 封面 948×1048 @ 2.3
        assertEquals(LayoutMode.COMPACT, GameLayoutCalculator.compute(720, 748, 1.9f, null).mode)
        assertEquals(LayoutMode.COMPACT, GameLayoutCalculator.compute(948, 1048, 2.3f, null).mode)
        assertTrue(GameLayoutCalculator.compute(720, 748, 1.9f, null).padScale < 1f)
    }

    @Test fun normalPhonePortraitAndLandscape() {
        val p = GameLayoutCalculator.compute(1080, 2400, d, null)
        assertEquals(LayoutMode.PORTRAIT, p.mode)
        assertEquals(2400, p.game.height + p.pad.height)
        assertEquals(LayoutMode.LANDSCAPE, GameLayoutCalculator.compute(2400, 1080, d, null).mode)
    }

    @Test fun cameraCutoutIsAvoided() {
        val s = GameLayoutCalculator.compute(1080, 2640, d, Hinge(hingeMid, horizontal = true, halfOpened = true), topInset = 110)
        assertEquals(PxRect(0, 110, 1080, 1318), s.game)
        // 橫向時挖孔在側邊，遊戲畫面置中，不需要內縮
        assertEquals(0, GameLayoutCalculator.compute(2640, 1080, d, null, topInset = 110).game.top)
    }

    @Test fun hingeNearEdgeIsIgnored() {
        val s = GameLayoutCalculator.compute(1080, 2640, d, Hinge(PxRect(0, 100, 1080, 104), horizontal = true, halfOpened = true))
        assertEquals(LayoutMode.PORTRAIT, s.mode)
    }
}
