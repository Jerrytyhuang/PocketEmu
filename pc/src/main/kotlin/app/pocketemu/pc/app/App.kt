package app.pocketemu.pc

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.pocketemu.pc.app.AppModel
import app.pocketemu.pc.app.LibraryScreen
import app.pocketemu.pc.app.PocketEmuTheme
import app.pocketemu.pc.game.GameWindow
import java.io.File

fun runApp(args: List<String>) {
    System.setProperty("apple.awt.application.name", "PocketEmu")
    runCatching { javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName()) }

    val model = AppModel()
    // 從檔案總管「開啟檔案」或拖到捷徑上：第一個參數是 ROM
    args.firstOrNull { File(it).isFile }?.let { path -> javax.swing.SwingUtilities.invokeLater { model.play(File(path)) } }
    model.rescan()
    // 被系統結束（登出、關機、工作管理員）時也要寫入存檔
    Runtime.getRuntime().addShutdownHook(Thread { runCatching { model.shutdown() } })

    application(exitProcessOnExit = true) {
        PocketEmuTheme {
            Window(
                onCloseRequest = { model.shutdown(); exitApplication() },
                title = "PocketEmu",
                state = rememberWindowState(size = DpSize(980.dp, 680.dp)),
            ) {
                LibraryScreen(model)
            }

            model.session?.let { s ->
                GameWindow(model, s, onClose = { model.closeSession() })
            }

            model.alert?.let { msg ->
                AlertDialog(
                    onDismissRequest = { model.alert = null },
                    confirmButton = { TextButton(onClick = { model.alert = null }) { Text("確定") } },
                    text = { Text(msg) },
                )
            }

            AzaharDialogs(model)
        }
    }
}

@Composable
private fun AzaharDialogs(model: AppModel) {
    val az = model.azahar
    az.pendingInstall?.let {
        AlertDialog(
            onDismissRequest = { az.cancelInstall() },
            title = { Text("3DS 遊戲需要 Azahar") },
            text = { Text("PocketEmu 會用 Azahar（開源 3DS 模擬器）來執行 3DS 遊戲。\n要從 GitHub 下載官方最新版嗎？（約 30–60 MB，不需要系統管理員權限）") },
            confirmButton = { TextButton(onClick = { az.confirmInstall() }) { Text("下載並安裝") } },
            dismissButton = { TextButton(onClick = { az.cancelInstall() }) { Text("取消") } },
        )
    }
    if (az.downloading) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text("安裝 Azahar") },
            text = {
                Column {
                    Text(az.progress)
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator()
                }
            },
        )
    }
}
