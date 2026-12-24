package app.pocketemu.core.layout

import app.pocketemu.core.model.GameSystem

/** 像素座標的矩形（與 Android Rect 相同：右、下不含） */
data class PxRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * 摺疊螢幕的摺痕（Jetpack WindowManager 的 FoldingFeature 轉換而來）。
 * Galaxy Z Flip 直拿時摺痕是水平的（[horizontal] = true）。
 */
data class Hinge(val bounds: PxRect, val horizontal: Boolean, val halfOpened: Boolean)

enum class LayoutMode {
    /** 一般直向：遊戲在上、手把在下 */
    PORTRAIT,
    /** 橫向：遊戲全畫面，手把疊在左右兩側 */
    LANDSCAPE,
    /** Flex 模式（半摺疊、摺痕水平）：遊戲在摺痕上方、手把在下方，像掌機一樣 */
    TABLETOP,
    /** 小螢幕（Flip 封面螢幕）：遊戲全畫面，手把縮小疊在上面 */
    COMPACT,
}

data class GameLayoutSpec(
    val mode: LayoutMode,
    val game: PxRect,
    val pad: PxRect,
    /** 手把縮放比例（以 density 覆寫實作） */
    val padScale: Float,
    /** 手把是否疊在遊戲畫面上（決定 Select/Start 放角落還是中間） */
    val padOverlay: Boolean,
)

object GameLayoutCalculator {

    /** 封面螢幕判斷：短邊 < 480dp 且長邊 < 600dp（Flip5 封面約 375×390dp、Flip7 約 412×456dp） */
    private const val COMPACT_SHORT_DP = 480f
    private const val COMPACT_LONG_DP = 600f

    /** 直向手把區高度範圍：太矮按不到，太高會壓縮遊戲畫面（22:9 長螢幕尤其明顯） */
    private const val PAD_MIN_DP = 300f
    private const val PAD_MAX_DP = 420f

    /**
     * @param topInset 頂端挖孔（前鏡頭）高度。直向與 Flex 模式下遊戲畫面從挖孔下方開始，避免被鏡頭擋住
     */
    fun compute(width: Int, height: Int, density: Float, hinge: Hinge?, topInset: Int = 0): GameLayoutSpec {
        val full = PxRect(0, 0, width, height)
        val wDp = width / density
        val hDp = height / density

        // Flex 模式：摺痕水平且半摺疊，摺痕要真的切過畫面中段才採用
        if (hinge != null && hinge.halfOpened && hinge.horizontal &&
            hinge.bounds.top > height * 0.25f && hinge.bounds.bottom < height * 0.75f
        ) {
            return GameLayoutSpec(
                LayoutMode.TABLETOP,
                game = PxRect(0, topInset, width, hinge.bounds.top),
                pad = PxRect(0, hinge.bounds.bottom, width, height),
                padScale = 1f,
                padOverlay = false,
            )
        }

        if (minOf(wDp, hDp) < COMPACT_SHORT_DP && maxOf(wDp, hDp) < COMPACT_LONG_DP) {
            return GameLayoutSpec(LayoutMode.COMPACT, full, full, padScale = 0.72f, padOverlay = true)
        }

        if (width > height) {
            return GameLayoutSpec(LayoutMode.LANDSCAPE, full, full, padScale = 1f, padOverlay = true)
        }

        val padHeight = (hDp * 0.45f).coerceIn(PAD_MIN_DP, PAD_MAX_DP) * density
        val split = (height - padHeight).toInt()
        return GameLayoutSpec(
            LayoutMode.PORTRAIT,
            game = PxRect(0, topInset, width, split),
            pad = PxRect(0, split, width, height),
            padScale = 1f,
            padOverlay = false,
        )
    }
}

/** 畫面中的一塊（0～1，原點左上） */
data class CropRect(val x: Float, val y: Float, val width: Float, val height: Float)

/**
 * 雙螢幕掌機（AYN Thor 等）：核心輸出的是上下兩個畫面疊在一起的一張圖，
 * 把上半部放到主螢幕、下半部放到第二螢幕。
 */
data class DualScreenSplit(val main: CropRect, val second: CropRect) {
    companion object {
        fun forSystem(system: GameSystem): DualScreenSplit? = when (system) {
            // 256×192 ×2
            GameSystem.NDS -> DualScreenSplit(CropRect(0f, 0f, 1f, 0.5f), CropRect(0f, 0.5f, 1f, 0.5f))
            // 上 400×240；下 320×240 置中，左右各留 40
            GameSystem.N3DS -> DualScreenSplit(CropRect(0f, 0f, 1f, 0.5f), CropRect(0.1f, 0.5f, 0.8f, 0.5f))
            else -> null
        }
    }
}
