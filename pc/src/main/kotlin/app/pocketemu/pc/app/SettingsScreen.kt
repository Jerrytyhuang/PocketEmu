package app.pocketemu.pc.app

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.unit.dp
import app.pocketemu.core.emulation.CoreRegistry
import app.pocketemu.pc.CoreLocator
import app.pocketemu.pc.game.KeyBinding
import app.pocketemu.pc.game.KeyMap
import app.pocketemu.pc.libretro.RetroButton

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun StorageScreen(model: AppModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("存檔資料夾") {
            Text(model.storageRoot.path)
            Hint("遊戲內存檔、即時存檔、金手指都放在這裡，結構與 Android / Mac 版相同，可以直接互相複製。可以選 OneDrive、Google Drive 或 Syncthing 資料夾來同步。")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    Dialogs.chooseDirectory("選擇存檔資料夾", model.storageRoot)?.let(model::changeStorageRoot)
                }) { Text("更改…") }
                OutlinedButton(onClick = { model.reveal(model.storageRoot) }) { Text("在檔案總管中開啟") }
            }
        }
        Section("備份") {
            Hint("把 saves/、cheats/（與即時存檔）打包成 ZIP，放在 backups/。Android 版與 Mac 版的備份也可以在這裡還原。")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { model.backup(includeStates = false) }) { Text("備份遊戲內存檔") }
                OutlinedButton(onClick = { model.backup(includeStates = true) }) { Text("完整備份（含即時存檔）") }
                OutlinedButton(onClick = {
                    Dialogs.chooseFile("選擇 PocketEmu 備份檔", setOf("zip"), model.tree.file("backups"))?.let(model::restore)
                }) { Text("還原…") }
            }
        }
        Section("遊戲資料夾") {
            if (model.romFolders.isEmpty()) Hint("尚未加入任何資料夾")
            for (f in model.romFolders.toList()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.path, Modifier.weight(1f))
                    TextButton(onClick = { model.removeFolder(f) }) { Text("移除") }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(model: AppModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        KeyBindingsSection()

        Section("畫面") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("整數倍縮放（像素大小一致）", Modifier.weight(1f))
                Switch(model.integerScaling, model::changeIntegerScaling)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("平滑濾鏡", Modifier.weight(1f))
                Switch(model.smoothing, model::changeSmoothing)
            }
        }

        Section("核心") {
            for (d in listOf(CoreRegistry.MGBA, CoreRegistry.MELONDS_DS, CoreLocator.AZAHAR_BUILTIN)) {
                val f = CoreLocator.find(d)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${d.displayName}（${d.license}）", Modifier.weight(1f))
                    Text(if (f != null) "已內建" else "找不到 ${CoreLocator.fileName(d)}", color = if (f != null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error)
                }
            }
            Hint("GB / GBC / GBA 使用 mGBA，NDS 使用 melonDS DS（內建開源 BIOS），3DS 內建模式使用 Azahar libretro。")
        }

        AzaharSection(model)
    }
}

@Composable
private fun AzaharSection(model: AppModel) {
    val az = model.azahar
    val installed = remember(az.revision) { az.installed }
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(app.pocketemu.pc.N3dsMode.current) }
    val builtinFound = remember { CoreLocator.find(CoreLocator.AZAHAR_BUILTIN) != null }
    Section("3DS：Azahar") {
        Text("3DS 遊戲的執行方式", style = MaterialTheme.typography.titleSmall)
        for (m in app.pocketemu.pc.N3dsMode.entries) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(mode == m, { mode = m; app.pocketemu.pc.N3dsMode.current = m })
                Text(m.label)
            }
        }
        Hint("內建：直接在 PocketEmu 視窗裡玩，3DS 存檔放在存檔資料夾的 3ds/builtin/Azahar/。目前只能用軟體渲染，速度很慢，僅供嘗試。加密的遊戲需要把 aes_keys.txt 放到 3ds/builtin/Azahar/sysdata/。")
        if (!builtinFound) Text("找不到內建 3DS 核心（${CoreLocator.fileName(CoreLocator.AZAHAR_BUILTIN)}），會改用外部 Azahar。", color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(8.dp))
        Text("外部 Azahar", style = MaterialTheme.typography.titleSmall)
        Text(installed?.path ?: "尚未安裝")
        Hint("3DS 遊戲交給 Azahar（開源 3DS 模擬器）執行。PocketEmu 會帶 ROM 開啟它，並把 3ds/cheats/ 的金手指同步過去。")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch { runCatching { az.install() }.onFailure { model.alert = "Azahar 安裝失敗：${it.message}" } }
            }, enabled = !az.downloading) { Text(if (installed == null) "下載安裝" else "更新到最新版") }
            OutlinedButton(onClick = {
                Dialogs.chooseFile("選擇 Azahar 執行檔")?.let { az.customPath = it.path }
            }) { Text("指定已安裝的 Azahar…") }
            if (az.customPath != null) TextButton(onClick = { az.customPath = null }) { Text("清除指定") }
        }
        if (az.downloading) Text(az.progress)
    }
}

@Composable
private fun KeyBindingsSection() {
    var bindings by remember { mutableStateOf(KeyMap.bindings()) }
    var listening by remember { mutableStateOf<RetroButton?>(null) }

    Section("鍵盤") {
        Hint("點按鈕後按下要對應的鍵。手把（Xbox / PlayStation / Switch Pro）會自動對應，不需要設定。")
        val rows = KeyMap.editable.chunked(2)
        for (pair in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                for (b in pair) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(b.label, Modifier.width(64.dp))
                        KeyCaptureButton(
                            label = if (listening == b) "請按鍵…" else bindings[b].orEmpty().joinToString("、") { it.label }.ifEmpty { "（無）" },
                            active = listening == b,
                            onClick = { listening = if (listening == b) null else b },
                            onKey = { key ->
                                KeyMap.set(b, key)
                                bindings = KeyMap.bindings()
                                listening = null
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { KeyMap.resetDefaults(); bindings = KeyMap.bindings() }) { Text("恢復預設") }
            Hint("遊戲中：按住 Tab 快轉、Ctrl+P 暫停、F1–F9 讀取即時存檔、Shift+F1–F9 存檔、F12 截圖、滑鼠 = NDS 觸控筆")
        }
    }
}

@Composable
private fun KeyCaptureButton(label: String, active: Boolean, onClick: () -> Unit, onKey: (KeyBinding) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(active) { if (active) runCatching { focus.requestFocus() } }
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .focusRequester(focus)
            .focusable()
            .then(if (active) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(50)) else Modifier)
            .onPreviewKeyEvent { e ->
                if (!active) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) {
                    val awt = e.awtEventOrNull ?: return@onPreviewKeyEvent true
                    if (awt.keyCode != java.awt.event.KeyEvent.VK_ESCAPE) {
                        val loc = if (awt.keyCode == java.awt.event.KeyEvent.VK_SHIFT || awt.keyCode == java.awt.event.KeyEvent.VK_CONTROL ||
                            awt.keyCode == java.awt.event.KeyEvent.VK_ALT) awt.keyLocation else java.awt.event.KeyEvent.KEY_LOCATION_STANDARD
                        onKey(KeyBinding(awt.keyCode, loc))
                    } else onClick()
                }
                true
            },
    ) { Text(label) }
}
