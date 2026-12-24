package app.pocketemu

import android.app.ActivityManager
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pocketemu.external.ExternalEmulator
import app.pocketemu.external.ExternalEmulators
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 私人版本：從遊戲庫的同一條路徑啟動內建 Eden，執行不需要金鑰的自製 NRO */
@RunWith(AndroidJUnit4::class)
class EmbeddedEdenTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun edenPid(): Int? = ctx.getSystemService(ActivityManager::class.java).runningAppProcesses
        ?.firstOrNull { it.processName.endsWith(":eden") }?.pid

    private fun aliveLines(): Int = ProcessBuilder("logcat", "-d", "-s", "YuzuNative:V").start().inputStream.bufferedReader()
        .useLines { l -> l.count { "POCKETEMU-NRO-ALIVE" in it } }

    @Test fun runsHomebrewInItsOwnProcess() {
        assumeTrue("這個版本沒有內建 Eden", ExternalEmulators.isEmbedded(ExternalEmulator.EDEN))
        val settings = app.pocketemu.settings.AppSettings.get(ctx); val focus = settings.focusMode.value
        val dir = ctx.getExternalFilesDir(null)!! // Eden DocumentsProvider 的根目錄
        val rom = File(dir, "itest.nro")
        inst.context.assets.open("test.nro").use { i -> rom.outputStream().use { i.copyTo(it) } }
        try {
            ProcessBuilder("logcat", "-c").start().waitFor()
            // 跟選資料夾後的遊戲一樣是文件 URI；FileProvider 不提供 Eden 需要的 document_id 欄位
            val uri = DocumentsContract.buildDocumentUri("${ctx.packageName}.user", "root/${rom.name}")
            val nm = ctx.getSystemService(android.app.NotificationManager::class.java); val dnd = nm.currentInterruptionFilter
            settings.setFocusMode(true)
            assertTrue(ExternalEmulators.launch(ctx, ExternalEmulator.EDEN, uri))
            val end = SystemClock.uptimeMillis() + 30_000
            while (SystemClock.uptimeMillis() < end && aliveLines() < 10) Thread.sleep(500)
            val n = aliveLines()
            Log.i("PocketEmuTest", "Eden pid=${edenPid()}，主行程 pid=${android.os.Process.myPid()}，NRO 輸出 $n 行")
            assertTrue("NRO 應持續輸出，實際 $n 行", n >= 10)
            assertNotNull(edenPid()); assertNotEquals(android.os.Process.myPid(), edenPid())
            if (nm.isNotificationPolicyAccessGranted) {
                assertEquals("遊戲中應開啟勿擾", android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY, nm.currentInterruptionFilter)
                // 離開遊戲畫面 → 還原
                ctx.startActivity(android.content.Intent(ctx, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                val until = SystemClock.uptimeMillis() + 5000
                while (SystemClock.uptimeMillis() < until && nm.currentInterruptionFilter != dnd) Thread.sleep(100)
                assertEquals("離開後應還原勿擾", dnd, nm.currentInterruptionFilter)
            } else Log.w("PocketEmuTest", "沒有勿擾授權，略過勿擾檢查")
        } finally {
            settings.setFocusMode(focus)
            edenPid()?.let(android.os.Process::killProcess)
            rom.delete()
        }
    }

    /** 「金鑰與設定」畫面能開啟且不當掉 */
    @Test fun opensKeysAndSettings() {
        assumeTrue("這個版本沒有內建 Eden", ExternalEmulators.isEmbedded(ExternalEmulator.EDEN))
        ExternalEmulators.openEmbeddedEden(ctx)
        Thread.sleep(6000)
        val pid = edenPid()
        inst.uiAutomation.takeScreenshot()?.let { b ->
            File(ctx.getExternalFilesDir(null), "itest-eden.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) }
        }
        val am = ctx.getSystemService(ActivityManager::class.java)
        val top = am.appTasks.mapNotNull { it.taskInfo.topActivity?.className }
        Log.i("PocketEmuTest", "Eden 設定 pid=$pid，畫面 $top")
        assertNotNull(pid); assertTrue(top.any { it.startsWith("org.yuzu.yuzu_emu") })
        Thread.sleep(1000); assertEquals("行程中途重啟", pid, edenPid())
        pid?.let(android.os.Process::killProcess)
    }
}
