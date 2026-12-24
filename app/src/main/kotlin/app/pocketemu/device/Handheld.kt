package app.pocketemu.device

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

/** 內建實體按鍵的掌機。目前針對 AYN Thor（上 1920×1080、下 1240×1080 雙螢幕，Snapdragon 8 Gen 2） */
object Handheld {
    val isAynThor: Boolean =
        Build.MANUFACTURER.equals("AYN", ignoreCase = true) && Build.MODEL.contains("Thor", ignoreCase = true) ||
            Build.MODEL.equals("AYN Thor", ignoreCase = true)

    val isDualScreenHandheld: Boolean get() = isAynThor

    /**
     * 第二螢幕。接了 HDMI 時會有不只一個 presentation 螢幕，
     * 掌機的下螢幕接近方形，所以挑長寬比最接近 1 的。
     */
    fun secondDisplay(context: Context, currentDisplayId: Int): Display? =
        context.getSystemService(DisplayManager::class.java)
            .getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .filter { it.displayId != currentDisplayId && it.state != Display.STATE_OFF }
            .minByOrNull { d -> d.mode.let { maxOf(it.physicalWidth, it.physicalHeight).toFloat() / minOf(it.physicalWidth, it.physicalHeight) } }
}
