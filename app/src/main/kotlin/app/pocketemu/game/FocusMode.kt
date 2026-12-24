package app.pocketemu.game

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import app.pocketemu.settings.AppSettings

/**
 * 專注模式的「勿擾」部分。只在遊戲畫面在前景時開啟，離開就還原成原本的設定。
 * 需要使用者在系統設定授權「勿擾模式存取權」；沒授權時其他專注功能照常運作。
 */
object FocusMode {
    private fun nm(c: Context) = c.getSystemService(NotificationManager::class.java)

    fun hasAccess(c: Context): Boolean = nm(c).isNotificationPolicyAccessGranted

    fun accessIntent() = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

    fun enter(c: Context) {
        val s = AppSettings.get(c)
        if (!hasAccess(c) || s.savedInterruptionFilter != null) return
        val before = nm(c).currentInterruptionFilter
        // 使用者自己已經開了勿擾：不動它，也就不需要還原
        if (before != NotificationManager.INTERRUPTION_FILTER_ALL) return
        s.savedInterruptionFilter = before
        nm(c).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
    }

    /** 也在 App 啟動時呼叫：上次閃退沒還原的話在這裡補 */
    fun restore(c: Context) {
        val s = AppSettings.get(c)
        val before = s.savedInterruptionFilter ?: return
        if (hasAccess(c)) runCatching { nm(c).setInterruptionFilter(before) }
        s.savedInterruptionFilter = null
    }
}
