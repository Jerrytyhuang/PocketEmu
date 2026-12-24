package app.pocketemu.external

import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.app.Presentation
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.View
import android.view.WindowManager
import app.pocketemu.device.Handheld
import java.io.File

/**
 * 內建 Eden 的專注模式：遊戲畫面在前景時開啟勿擾、把下螢幕變黑，離開就還原。
 *
 * 這個 provider 不提供資料，只是借用「行程啟動時會先建立 provider」的特性，在 :eden 行程掛上監聽，
 * 不必修改 Eden。沒有內建 Eden 的版本不會有 :eden 行程，也就不會執行。
 * 按一次返回在 Eden 是開啟選單而不是離開，所以不需要另外防誤觸。
 */
class EdenFocusProvider : ContentProvider(), Application.ActivityLifecycleCallbacks {
    private var blank: Presentation? = null

    override fun onCreate(): Boolean {
        (context?.applicationContext as? Application)?.registerActivityLifecycleCallbacks(this)
        return true
    }

    private fun isGame(a: Activity) = a.javaClass.name == ExternalEmulator.EDEN.activity && a.intent.getBooleanExtra(EXTRA_FOCUS, false)

    override fun onActivityStarted(a: Activity) {
        if (!isGame(a)) return
        EdenFocus.enter(a)
        val here = a.window.decorView.display?.displayId ?: Display.DEFAULT_DISPLAY
        val second = if (Handheld.isDualScreenHandheld) Handheld.secondDisplay(a, here) else null
        if (second != null) runCatching {
            blank = Presentation(a, second, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
                setCancelable(false)
                window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                setContentView(View(a).apply { setBackgroundColor(Color.BLACK) })
                show()
            }
        }.onFailure { Log.w("PocketEmu", "下螢幕無法變黑", it) }
        Log.i("PocketEmu", "Eden 專注模式：下螢幕 ${if (blank != null) "已變黑" else "無"}")
    }

    override fun onActivityStopped(a: Activity) {
        if (!isGame(a)) return
        runCatching { blank?.dismiss() }
        blank = null
        EdenFocus.restore(a)
    }

    override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
    override fun onActivityResumed(a: Activity) = Unit
    override fun onActivityPaused(a: Activity) = Unit
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
    override fun onActivityDestroyed(a: Activity) = Unit

    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object { const val EXTRA_FOCUS = "app.pocketemu.FOCUS" }
}

/** 勿擾狀態記在獨立檔案：SharedPreferences 不能跨行程共用，會互相蓋掉設定 */
object EdenFocus {
    private fun mark(c: Context) = File(c.filesDir, "eden-dnd-before")
    private fun nm(c: Context) = c.getSystemService(NotificationManager::class.java)

    fun enter(c: Context) {
        if (!nm(c).isNotificationPolicyAccessGranted || mark(c).exists()) return
        val before = nm(c).currentInterruptionFilter
        if (before != NotificationManager.INTERRUPTION_FILTER_ALL) return // 使用者自己已經開了勿擾
        mark(c).writeText(before.toString())
        nm(c).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
    }

    /** PocketEmu 回到前景時也會呼叫：Eden 閃退沒還原的話在這裡補 */
    fun restore(c: Context) {
        val before = runCatching { mark(c).readText().toInt() }.getOrNull() ?: return
        if (nm(c).isNotificationPolicyAccessGranted) runCatching { nm(c).setInterruptionFilter(before) }
        mark(c).delete()
    }
}
