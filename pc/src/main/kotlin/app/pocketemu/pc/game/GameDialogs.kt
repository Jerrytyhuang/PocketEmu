package app.pocketemu.pc.game

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import app.pocketemu.core.cheats.Cheat
import app.pocketemu.core.cheats.CheatCandidate
import app.pocketemu.core.cheats.CheatCodeEncoder
import app.pocketemu.core.cheats.CheatFinder
import app.pocketemu.core.cheats.CheatFormat
import app.pocketemu.core.cheats.MemorySearch
import app.pocketemu.core.cheats.SearchFilter
import app.pocketemu.core.cheats.SearchHit
import app.pocketemu.core.cheats.ValueWidth
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.net.UrlConnectionHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date

@Composable
private fun PocketDialog(title: String, size: DpSize, onClose: () -> Unit, content: @Composable () -> Unit) {
    DialogWindow(onCloseRequest = onClose, title = title, state = rememberDialogState(size = size)) {
        app.pocketemu.pc.app.PocketEmuTheme {
            Surface(Modifier.fillMaxSize()) { Box(Modifier.padding(16.dp)) { content() } }
        }
    }
}

// ---------------- 即時存檔 ----------------

@Composable
fun StatesDialog(s: GameSession, onClose: () -> Unit) {
    var refresh by remember { mutableStateOf(0) }
    val metas = remember(refresh) { s.listStates().associateBy { it.slot } }
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm") }
    PocketDialog("即時存檔", DpSize(760.dp, 600.dp), onClose) {
        LazyVerticalGrid(GridCells.Adaptive(220.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items((0..9).toList()) { slot ->
                val meta = metas[slot]
                Card {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (slot == 0) "自動快照（槽 0）" else "槽 $slot", style = MaterialTheme.typography.titleSmall)
                        val thumb = remember(refresh, slot) {
                            s.stateThumbnail(slot)?.let { f -> runCatching { org.jetbrains.skia.Image.makeFromEncoded(f.readBytes()).toComposeImageBitmap() }.getOrNull() }
                        }
                        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).background(Color.Black), contentAlignment = Alignment.Center) {
                            if (thumb != null) Image(thumb, null, contentScale = ContentScale.Fit, filterQuality = FilterQuality.None, modifier = Modifier.fillMaxSize())
                            else Text("空", color = Color.Gray)
                        }
                        Text(meta?.let { fmt.format(Date(it.createdAtEpochMs)) } ?: "—", style = MaterialTheme.typography.bodySmall)
                        if (meta != null && !s.isStateCompatible(meta)) {
                            Text("由其他核心版本建立，可能無法讀取", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (slot != 0) OutlinedButton(onClick = { s.saveState(slot); refreshLater { refresh++ } }) { Text("存") }
                            Button(onClick = { s.loadState(slot); onClose() }, enabled = meta != null) { Text("讀取") }
                        }
                    }
                }
            }
        }
    }
}

/** 存檔是在模擬執行緒非同步寫入，稍等一下再重新整理畫面 */
private fun refreshLater(block: () -> Unit) {
    javax.swing.Timer(400) { block() }.apply { isRepeats = false; start() }
}

// ---------------- 金手指 ----------------

@Composable
fun CheatsDialog(s: GameSession, onClose: () -> Unit) {
    val cheats = remember { mutableStateListOf<Cheat>().apply { addAll(s.loadCheats()) } }
    var dirty by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var candidates by remember { mutableStateOf<List<CheatCandidate>?>(null) }
    var status by remember { mutableStateOf("") }
    val finder = remember { CheatFinder(UrlConnectionHttpClient(userAgent = "PocketEmu-PC")) }

    fun save() { s.saveCheats(cheats.toList()); dirty = false }

    PocketDialog("金手指 — ${s.romFile.nameWithoutExtension}", DpSize(760.dp, 620.dp), { if (dirty) save(); onClose() }) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    finding = true; status = "搜尋金手指資料庫…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { finder.findCandidates(s.identity) } }
                        finding = false
                        r.onSuccess { candidates = it; status = if (it.isEmpty()) "資料庫裡沒有找到這個遊戲的金手指" else "" }
                            .onFailure { status = "搜尋失敗：${it.message}" }
                    }
                }, enabled = !finding) { Text("自動搜尋") }
                OutlinedButton(onClick = { adding = true }) { Text("手動新增") }
                Spacer(Modifier.weight(1f))
                Text(status, style = MaterialTheme.typography.bodySmall)
            }
            if (s.identity.system == GameSystem.NDS) {
                Text("NDS 金手指啟用後需要重新開啟遊戲（會改用直譯器執行，速度較慢）。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider()
            if (cheats.isEmpty()) Text("還沒有金手指。按「自動搜尋」從 libretro-database 下載，或在「記憶體搜尋」中自己找。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(cheats) { i, c ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(c.enabled, { cheats[i] = c.copy(enabled = it); dirty = true; save() })
                        Column(Modifier.weight(1f)) {
                            Text(c.description)
                            Text(c.code.lines().take(3).joinToString("  ") + if (c.code.lines().size > 3) " …" else "",
                                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        if (c.format == CheatFormat.MEMORY_PATCH) Text("記憶體", style = MaterialTheme.typography.labelSmall)
                        IconButton(onClick = { cheats.removeAt(i); save() }) { Icon(Icons.Default.Delete, "刪除") }
                    }
                }
            }
        }
    }

    candidates?.let { list ->
        if (list.isNotEmpty()) PocketDialog("選擇金手指檔", DpSize(640.dp, 480.dp), { candidates = null }) {
            LazyColumn {
                items(list) { c ->
                    Row(Modifier.fillMaxWidth().clickable {
                        candidates = null; status = "下載中…"
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { finder.download(c) } }
                            r.onSuccess { got ->
                                val existing = cheats.map { it.code }.toSet()
                                val new = got.filter { it.code !in existing }
                                cheats.addAll(new); save()
                                status = "加入 ${new.size} 個金手指"
                            }.onFailure { status = "下載失敗：${it.message}" }
                        }
                    }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(c.displayName, Modifier.weight(1f))
                        Text("相符度 ${c.score}", style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                }
            }
        }
    }

    if (adding) AddCheatDialog(s.identity.system, onDismiss = { adding = false }) { c ->
        cheats.add(c); save(); adding = false
    }
}

@Composable
private fun AddCheatDialog(system: GameSystem, onDismiss: () -> Unit, onAdd: (Cheat) -> Unit) {
    var desc by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    PocketDialog("新增金手指", DpSize(520.dp, 420.dp), onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(desc, { desc = it }, label = { Text("說明") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(code, { code = it }, label = { Text("代碼（一行一組）") }, modifier = Modifier.fillMaxWidth().height(160.dp),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
            Text(
                when (system) {
                    GameSystem.GB, GameSystem.GBC -> "GameShark（01VVLLHH）或 Game Genie"
                    GameSystem.GBA -> "GameShark / Action Replay / CodeBreaker"
                    GameSystem.NDS -> "Action Replay DS"
                    GameSystem.N3DS -> "Gateway（Azahar 讀取）"
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("取消") }
                Button(onClick = {
                    val fmt = if (system == GameSystem.N3DS) CheatFormat.GATEWAY_AR else CheatFormat.LIBRETRO_CHT
                    onAdd(Cheat(desc.ifBlank { "金手指" }, code.trim(), enabled = true, format = fmt))
                }, enabled = code.isNotBlank()) { Text("新增") }
            }
        }
    }
}

// ---------------- 記憶體搜尋 ----------------

@Composable
fun MemorySearchDialog(s: GameSession, onClose: () -> Unit) {
    var width by remember { mutableStateOf(ValueWidth.U16) }
    var search by remember { mutableStateOf<MemorySearch?>(null) }
    var results by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var count by remember { mutableStateOf(0) }
    var value by remember { mutableStateOf("") }
    var locked by remember { mutableStateOf(emptySet<Int>()) }
    var message by remember { mutableStateOf("") }
    val region = s.memoryRegion
    LaunchedEffect(Unit) { locked = s.lockedOffsets() }

    fun refresh(m: MemorySearch) { results = m.results(); count = m.candidateCount }

    PocketDialog("記憶體搜尋 — ${region.name}", DpSize(760.dp, 640.dp), onClose) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("1. 選資料寬度後按「開始」  2. 遊戲中數值改變後用下面的條件篩選  3. 剩下少數位址時鎖定或存成金手指",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                for (w in ValueWidth.entries) FilterChip(width == w, { width = w; search = null; results = emptyList(); count = 0 }, label = { Text(w.name) })
                Spacer(Modifier.width(12.dp))
                Button(onClick = {
                    val snap = s.memorySnapshot() ?: run { message = "這個核心沒有公開系統記憶體"; return@Button }
                    val r = region.copy(size = snap.size)
                    val m = MemorySearch(r, width)
                    m.start(snap)
                    search = m; refresh(m); message = ""
                }) { Text(if (search == null) "開始" else "重新開始") }
                Spacer(Modifier.weight(1f))
                Text(if (search != null) "候選 $count 個" else "", style = MaterialTheme.typography.bodyMedium)
            }
            val m = search
            if (m != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value, { value = it.filter(Char::isDigit) }, label = { Text("目前數值") }, singleLine = true,
                        keyboardOptions = KeyboardOptions.Default, modifier = Modifier.width(140.dp))
                    fun apply(f: SearchFilter) { s.memorySnapshot()?.let { m.filter(it, f); refresh(m) } }
                    Button(onClick = { value.toLongOrNull()?.let { apply(SearchFilter.EqualTo(it)) } }, enabled = value.isNotBlank()) { Text("等於") }
                    OutlinedButton(onClick = { apply(SearchFilter.Increased) }) { Text("變大") }
                    OutlinedButton(onClick = { apply(SearchFilter.Decreased) }) { Text("變小") }
                    OutlinedButton(onClick = { apply(SearchFilter.Changed) }) { Text("有變") }
                    OutlinedButton(onClick = { apply(SearchFilter.Unchanged) }) { Text("沒變") }
                }
            }
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            HorizontalDivider()
            LazyColumn(Modifier.weight(1f)) {
                items(results, key = { it.offset }) { hit ->
                    HitRow(s, hit, width, hit.offset in locked,
                        onLock = { on, v ->
                            s.setLock(MemoryLock(hit.offset, width, v), on)
                            locked = if (on) locked + hit.offset else locked - hit.offset
                        },
                        onSaveCheat = { v ->
                            val c = CheatCodeEncoder.memoryPatch("鎖定 %08X = %d".format(hit.consoleAddress, v), hit, width, v)
                            s.saveCheats(s.loadCheats() + c)
                            message = ""
                            s.show("已存成金手指")
                        })
                    HorizontalDivider()
                }
            }
            if (count > results.size) Text("只顯示前 ${results.size} 個，請繼續篩選", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun HitRow(s: GameSession, hit: SearchHit, width: ValueWidth, locked: Boolean, onLock: (Boolean, Long) -> Unit, onSaveCheat: (Long) -> Unit) {
    var edit by remember(hit.offset) { mutableStateOf(hit.value.toString()) }
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("%08X".format(hit.consoleAddress), fontFamily = FontFamily.Monospace, modifier = Modifier.width(96.dp))
        Text(hit.value.toString(), modifier = Modifier.width(90.dp))
        OutlinedTextField(edit, { edit = it.filter(Char::isDigit) }, singleLine = true, modifier = Modifier.width(120.dp))
        TextButton(onClick = { edit.toLongOrNull()?.let { s.poke(hit.offset, width, it) } }) { Text("寫入") }
        IconButton(onClick = { onLock(!locked, edit.toLongOrNull() ?: hit.value) }) {
            Icon(if (locked) Icons.Default.Lock else Icons.Default.LockOpen, if (locked) "解除鎖定" else "鎖定")
        }
        TextButton(onClick = { onSaveCheat(edit.toLongOrNull() ?: hit.value) }) { Text("存成金手指") }
    }
}
