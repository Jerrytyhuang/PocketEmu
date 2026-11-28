package app.pocketemu.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pocketemu.MainViewModel
import app.pocketemu.core.model.GameSystem
import app.pocketemu.game.GameActivity
import app.pocketemu.library.RomEntry

@Composable
fun LibraryScreen(vm: MainViewModel, onFindCheats: (RomEntry) -> Unit, modifier: Modifier = Modifier) {
    val s by vm.library.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(vm::onRomFolderPicked)
    }
    var selected by remember { mutableStateOf<RomEntry?>(null) }
    LifecycleResumeEffect(Unit) { vm.refreshAzahar(); onPauseOrDispose { } }

    LazyColumn(modifier) {
        item {
            SectionCard("遊戲資料夾") {
                Text(
                    s.folderUri?.let { "目前：${it.lastPathSegment?.substringAfter(':')}　共 ${s.roms.size} 款" }
                        ?: "選擇放 ROM 的資料夾（會往下找 4 層子資料夾）。支援 .gb .gbc .gba .nds .3ds .cci .cxi",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp),
                )
                Row {
                    Button(onClick = { pickFolder.launch(null) }) { Text(if (s.folderUri == null) "選擇資料夾" else "變更") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = vm::scanRoms, enabled = s.folderUri != null && !s.scanning) { Text("重新掃描") }
                }
                if (s.scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        item {
            SectionCard("3DS：Azahar（建議）") {
                Text(
                    "內建 3DS 核心可直接玩，但只支援 OpenGL ES。Azahar 支援 Vulkan 與 Turnip 驅動，效能通常好很多。" +
                        (s.azaharVersion?.let { "\n已安裝：$it" } ?: "\n尚未安裝"),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp),
                )
                Button(onClick = vm::installAzahar, enabled = s.azaharProgress == null) {
                    Text(if (s.azaharVersion == null) "下載並安裝 Azahar" else "更新 Azahar")
                }
                s.azaharProgress?.let { LinearProgressIndicator(progress = { it / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) }
            }
        }
        item { StatusText(s.message) }

        GameSystem.entries.forEach { sys ->
            val list = s.roms.filter { it.system == sys }
            if (list.isNotEmpty()) {
                item {
                    Text("${sys.displayName}（${list.size}）", style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp))
                }
                items(list, key = { it.uri.toString() }) { rom ->
                    Column(Modifier.fillMaxWidth().clickable { selected = rom }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(rom.title, style = MaterialTheme.typography.bodyLarge)
                        Text("%s・%.1f MB".format(rom.name, rom.size / 1048576.0), style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                }
            }
        }
    }

    selected?.let { rom ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(rom.title) },
            text = {
                Column {
                    Text(rom.system.displayName, style = MaterialTheme.typography.bodySmall)
                    if (rom.system == GameSystem.N3DS) {
                        Text("建議用 Azahar 開啟（Vulkan + Turnip）。內建核心可直接玩，但較吃效能。",
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (rom.system == GameSystem.N3DS && s.azaharVersion != null) {
                        TextButton(onClick = { selected = null; vm.launchInAzahar(rom.uri) }) { Text("用 Azahar 開啟") }
                    }
                    TextButton(onClick = { selected = null; context.startActivity(GameActivity.intent(context, rom.uri)) }) {
                        Text(if (rom.system == GameSystem.N3DS) "用內建核心開始" else "開始遊戲")
                    }
                    TextButton(onClick = { selected = null; onFindCheats(rom) }) { Text("搜尋金手指") }
                }
            },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("取消") } },
        )
    }
}
