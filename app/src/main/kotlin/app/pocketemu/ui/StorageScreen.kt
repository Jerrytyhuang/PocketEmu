package app.pocketemu.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pocketemu.MainViewModel

@Composable
fun StorageScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val s by vm.storage.collectAsStateWithLifecycle()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(vm::onStorageRootPicked)
    }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::restoreFrom)
    }

    Column(modifier.verticalScroll(rememberScrollState())) {
        if (s.busy) LinearProgressIndicator(Modifier.padding(16.dp))
        SectionCard("存檔資料夾") {
            Text(
                s.rootUri?.let { "目前：${it.lastPathSegment}" }
                    ?: "尚未設定。建議在「文件」下建立 PocketEmu 資料夾，這樣電腦、檔案管理員、Google Drive 都能直接存取，解除安裝 App 也不會遺失。",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp),
            )
            Button(onClick = { pickFolder.launch(null) }, enabled = !s.busy) {
                Text(if (s.rootUri == null) "選擇資料夾" else "變更資料夾")
            }
        }
        // 「所有檔案存取權」是 Android 11 才有的機制；Android 10 不顯示，遊戲照樣以複製到快取的方式執行
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) AllFilesAccessCard()
        SectionCard("備份") {
            Text("遊戲內存檔每次寫入都會自動保留 3 份舊版本（.bak1～.bak3）。" +
                "下面的備份會打包成 ZIP 存到 backups/；想上傳雲端，可以用系統分享或把整個資料夾同步。",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
            Button(onClick = { vm.backupNow(includeStates = false) }, enabled = s.rootUri != null && !s.busy) { Text("備份遊戲存檔＋金手指") }
            OutlinedButton(onClick = { vm.backupNow(includeStates = true) }, enabled = s.rootUri != null && !s.busy) { Text("完整備份（含即時存檔）") }
            OutlinedButton(onClick = { pickZip.launch(arrayOf("application/zip")) }, enabled = s.rootUri != null && !s.busy) { Text("從 ZIP 還原") }
        }
        StatusText(s.message)
    }
}

/**
 * 選用的「所有檔案存取權」：有這個權限時，遊戲可以直接從原始位置讀取，
 * 沒有的話會先複製到快取（小檔案無感，3DS 大檔第一次開啟較慢）。
 */
@androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.R)
@Composable
private fun AllFilesAccessCard() {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(android.os.Environment.isExternalStorageManager()) }
    LifecycleResumeEffect(Unit) {
        granted = android.os.Environment.isExternalStorageManager()
        onPauseOrDispose { }
    }
    SectionCard("大型遊戲免複製（選用）") {
        Text(
            if (granted) "已開啟「所有檔案存取權」：遊戲直接從原始位置讀取。"
            else "沒有開啟時，開遊戲前會先把 ROM 複製到快取（最多保留 2 個）。GB/GBA/NDS 檔案小，幾乎無感；" +
                "3DS 遊戲動輒數 GB，第一次開啟會比較慢。開啟「所有檔案存取權」即可直接讀取原檔。",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp),
        )
        if (!granted) {
            OutlinedButton(onClick = {
                val intent = android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    android.net.Uri.parse("package:${context.packageName}"),
                )
                runCatching { context.startActivity(intent) }
            }) { Text("前往設定開啟") }
        }
    }
}
