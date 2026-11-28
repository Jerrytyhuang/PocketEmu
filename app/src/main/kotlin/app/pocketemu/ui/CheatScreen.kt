package app.pocketemu.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pocketemu.MainViewModel

@Composable
fun CheatScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val s by vm.cheat.collectAsStateWithLifecycle()
    val pickRom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::onRomPicked)
    }

    LazyColumn(modifier) {
        item {
            SectionCard("自動搜尋金手指") {
                Text("選擇 ROM 後，會用 CRC32 / 遊戲代碼 / Title ID 比對 libretro-database 與 CTRPF 資料庫。",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                Button(onClick = { pickRom.launch(arrayOf("*/*")) }, enabled = !s.busy) { Text("選擇 ROM") }
                if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                s.identity?.let { id ->
                    KeyValue("主機", id.system.displayName)
                    KeyValue("內部標題", id.internalTitle)
                    KeyValue("遊戲代碼", id.gameCode)
                    id.titleId?.let { KeyValue("Title ID", it) }
                    id.crc32Hex?.let { KeyValue("CRC32", it) }
                    if (!id.headerValid) Text("⚠ header 校驗失敗（可能是修改版 / 自製軟體）", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { StatusText(s.message) }
        if (s.cheats.isEmpty()) {
            itemsIndexed(s.candidates) { _, c ->
                Text(
                    "${c.displayName}　（相符度 ${c.score}）",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().clickable(enabled = !s.busy) { vm.downloadCheats(c) }.padding(16.dp),
                )
            }
        } else {
            item {
                Button(onClick = vm::saveCheats, modifier = Modifier.padding(horizontal = 16.dp)) { Text("儲存到 cheats/") }
            }
            itemsIndexed(s.cheats) { i, c ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { vm.toggleCheat(i) }.padding(horizontal = 8.dp),
                ) {
                    Checkbox(checked = c.enabled, onCheckedChange = { vm.toggleCheat(i) })
                    Text(c.description, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        item {
            SectionCard("記憶體搜尋") {
                Text("遊戲執行中才能使用：輸入目前數值（例如生命 100）→ 數值改變後再篩選 → 剩下的位址可鎖定，或轉成金手指碼。" +
                    "核心邏輯（MemorySearch / CheatCodeEncoder）已完成，等模擬核心接上後開放。",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}
