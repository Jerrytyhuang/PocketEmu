package app.pocketemu.ui

import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pocketemu.core.input.GamepadMapping
import app.pocketemu.core.input.PadAction
import app.pocketemu.device.Handheld
import app.pocketemu.game.FocusMode
import app.pocketemu.input.Gamepads
import app.pocketemu.input.KeyCapture
import app.pocketemu.settings.AppSettings
import app.pocketemu.settings.TouchPadMode

private fun keyName(code: Int) = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").removePrefix("BUTTON_").replace('_', ' ')

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GamepadScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val settings = remember { AppSettings.get(context) }
    val pads by remember { Gamepads.watch(context) }.collectAsStateWithLifecycle(Gamepads.list())
    var chosen by remember { mutableStateOf<String?>(null) }
    val pad = pads.firstOrNull { it.descriptor == chosen } ?: pads.firstOrNull()
    var mapping by remember(pad?.descriptor) { mutableStateOf(pad?.let { settings.mapping(it.descriptor) } ?: GamepadMapping.BY_POSITION) }
    var waiting by remember(pad?.descriptor) { mutableStateOf<PadAction?>(null) }
    fun save(m: GamepadMapping) { mapping = m; pad?.let { settings.setMapping(it.descriptor, m) } }

    DisposableEffect(waiting, pad?.descriptor) {
        val action = waiting
        KeyCapture.listener = if (action == null) null else { device, key ->
            // 只接受正在設定的那支手把
            if (device.descriptor == pad?.descriptor) { save(mapping.assign(action, key)); waiting = null }
        }
        onDispose { KeyCapture.listener = null }
    }

    LazyColumn(modifier) {
        item {
            SectionCard("手把") {
                if (pads.isEmpty()) Text("沒有偵測到手把或實體按鍵。", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    pads.forEach { p -> FilterChip(p.descriptor == pad?.descriptor, { chosen = p.descriptor }, { Text(p.name) }) }
                }
                Text("配對新手把：讓手把進入配對模式，在系統藍牙畫面選它，連上後會自動出現在上面。每支手把各自記住按鍵設定，都可以控制遊戲。",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                Button(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } }) { Text("配對藍牙手把") }
            }
        }
        if (pad != null) {
            item {
                SectionCard("按鍵設定：${pad.name}") {
                    Text("點「設定」後按下要使用的按鍵。先選一個預設排列再微調會比較快。", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { waiting = null; save(GamepadMapping.BY_POSITION) }) { Text("依位置（右 = A、下 = B）") }
                        OutlinedButton(onClick = { waiting = null; save(GamepadMapping.BY_LABEL) }) { Text("依手把回報的 A/B/X/Y") }
                    }
                }
            }
            items(PadAction.entries, key = { it.name }) { a ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (a.isGameButton) "遊戲 ${a.label}" else a.label, modifier = Modifier.weight(1f))
                    Text(
                        if (waiting == a) "請按下按鍵…" else mapping.keysFor(a).joinToString("、", transform = ::keyName).let { if (it.isEmpty()) "未設定" else "← 手把 $it" },
                        color = if (waiting == a) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { waiting = if (waiting == a) null else a }) { Text(if (waiting == a) "取消" else "設定") }
                    TextButton(onClick = { save(mapping.clear(a)) }, enabled = mapping.keysFor(a).isNotEmpty()) { Text("清除") }
                }
            }
        }
        item { GameplaySettings(settings) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GameplaySettings(settings: AppSettings) {
    val context = LocalContext.current
    val touch by settings.touchPad.collectAsStateWithLifecycle()
    val stick by settings.stickAsDpad.collectAsStateWithLifecycle()
    val second by settings.secondScreen.collectAsStateWithLifecycle()
    val focus by settings.focusMode.collectAsStateWithLifecycle()
    var dnd by remember { mutableStateOf(FocusMode.hasAccess(context)) }
    LifecycleResumeEffect(Unit) { dnd = FocusMode.hasAccess(context); onPauseOrDispose { } }

    SectionCard("遊玩設定") {
        Text("螢幕虛擬手把", modifier = Modifier.padding(top = 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TouchPadMode.entries.forEach { m -> FilterChip(touch == m, { settings.setTouchPad(m) }, { Text(m.label) }) }
        }
        SwitchRow("左搖桿當十字鍵（沒有類比搖桿的主機）", stick, settings::setStickAsDpad)
        SwitchRow("使用第二螢幕" + if (Handheld.isAynThor) "（AYN Thor 下螢幕）" else "", second, settings::setSecondScreen,
            "NDS / 3DS 的下畫面顯示在第二螢幕並可觸控；其他主機顯示快速操作面板。")
    }
    SectionCard("專注模式") {
        SwitchRow("遊戲時專注", focus, settings::setFocusMode,
            "第二螢幕面板全黑、返回鍵要連按兩次、隱藏非必要提示，並開啟勿擾。離開遊戲就還原。Azahar / Dolphin / Eden 等外部模擬器不適用。")
        if (!dnd) {
            Text("要在遊戲時自動開啟勿擾，需要授權「勿擾模式存取權」。", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { runCatching { context.startActivity(FocusMode.accessIntent()) } }) { Text("前往授權") }
        }
    }
}

@Composable
fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit, detail: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(value, onChange)
    }
}
