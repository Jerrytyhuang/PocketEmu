package app.pocketemu.game

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.util.Log
import android.view.Display
import androidx.annotation.RequiresApi
import kotlinx.coroutines.delay
import kotlin.math.abs

private const val TAG = "PocketEmu"

/**
 * 螢幕更新率：Galaxy Z Flip 等 120Hz 手機上，LibretroDroid 只有在「螢幕更新率 ≈ 遊戲幀率」時才用垂直同步，
 * 否則改用軟體計時（畫面容易抖、也更耗電）。所以遊戲時把螢幕切到最接近 60Hz 的模式。
 */
object RefreshRateTuning {
    private fun display(activity: Activity): Display? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.display
        else @Suppress("DEPRECATION") activity.windowManager.defaultDisplay

    /** @return 要求的更新率；沒有更適合的模式時回傳 null */
    fun request60Hz(activity: Activity): Float? {
        val d = display(activity) ?: return null
        val cur = d.mode
        val target = d.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .minByOrNull { abs(it.refreshRate - 60f) } ?: return null
        if (abs(target.refreshRate - 60f) > 1.5f) return null // 沒有 60Hz 模式（例如 90Hz 固定）就不動
        if (target.modeId != cur.modeId) {
            activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = target.modeId }
            Log.i(TAG, "螢幕更新率 ${cur.refreshRate}Hz → 要求 ${target.refreshRate}Hz")
        }
        return target.refreshRate
    }

    /** 等待切換生效（LibretroDroid 在建立核心時讀取一次更新率），最多 [timeoutMs] */
    suspend fun await(activity: Activity, target: Float, timeoutMs: Long = 1200) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            val rate = display(activity)?.refreshRate ?: return
            if (abs(rate - target) < 1f) return
            delay(50)
        }
        Log.w(TAG, "螢幕未切換到 ${target}Hz（目前 ${display(activity)?.refreshRate}Hz），改用軟體計時")
    }
}

/**
 * ADPF 效能提示（Android 12+）：每幀回報模擬耗時，讓系統排程器（三星 GOS 也會參考）
 * 及早把模擬執行緒放到大核、提高時脈，減少掉幀；不需要時也會降頻省電。
 */
class FrameHint(private val context: Context, private val targetFps: Float = 60f) {
    private var session: Any? = null
    private var failed = false

    /** 在 GL 執行緒呼叫 */
    fun report(durationNanos: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || failed) return
        reportS(durationNanos)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun reportS(durationNanos: Long) {
        val s = (session as? PerformanceHintManager.Session) ?: create() ?: return
        if (durationNanos > 0) runCatching { s.reportActualWorkDuration(durationNanos) }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun create(): PerformanceHintManager.Session? {
        val mgr = context.getSystemService(PerformanceHintManager::class.java)
        val target = (1_000_000_000L / targetFps).toLong()
        val s = mgr?.createHintSession(intArrayOf(Process.myTid()), target)
        if (s == null) { failed = true; Log.i(TAG, "此裝置不支援 ADPF 效能提示"); return null }
        Log.i(TAG, "ADPF 效能提示已啟用（目標 ${target / 1000}µs/幀）")
        session = s
        return s
    }

    fun close() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) (session as? PerformanceHintManager.Session)?.close()
        session = null
    }
}
