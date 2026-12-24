package app.pocketemu.game

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import app.pocketemu.ui.SwitchRow
import app.pocketemu.settings.AppSettings
import app.pocketemu.settings.WiiController
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.pocketemu.core.cheats.Cheat
import app.pocketemu.core.cheats.CheatCodeEncoder
import app.pocketemu.core.cheats.CheatFinder
import app.pocketemu.core.cheats.CheatFormat
import app.pocketemu.core.cheats.DolphinCheats
import app.pocketemu.core.cheats.MemoryRegion
import app.pocketemu.core.cheats.MemorySearch
import app.pocketemu.core.cheats.SearchFilter
import app.pocketemu.core.cheats.SearchHit
import app.pocketemu.core.cheats.ValueWidth
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.net.UrlConnectionHttpClient
import app.pocketemu.core.storage.SaveStateMeta
import app.pocketemu.core.storage.StorageLayout
import com.swordfish.libretrodroid.GLRetroView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
fun GameMenu(activity: GameActivity, session: GameSession, view: GLRetroView) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = if (session.identity.system.hasCheatTools) listOf("即時存檔", "金手指", "記憶體搜尋", "其他") else listOf("即時存檔", "其他")
    // Surface 提供深色背景與對應的文字顏色（不透明，避免看到後面的遊戲畫面）
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
    Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(session.fileTitle.ifBlank { "遊戲" }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            OutlinedButton(onClick = activity::exitGame) { Text("存檔並結束") }
            Spacer(Modifier.width(8.dp))
            // 用手把開選單時，焦點先放在「繼續遊戲」
            val first = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            Button(onClick = activity::closeMenu, modifier = Modifier.focusRequester(first)) { Text("繼續遊戲") }
        }
        TabRow(selectedTabIndex = tab, modifier = Modifier.padding(top = 8.dp)) {
            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        when (tabs[tab]) {
            "即時存檔" -> StatesTab(activity, session)
            "金手指" -> CheatsTab(activity, session, view)
            "記憶體搜尋" -> MemoryTab(activity, session, view)
            else -> OtherTab(activity, session)
        }
    }
    }
}

@Composable
private fun StatesTab(activity: GameActivity, session: GameSession) {
    var states by remember { mutableStateOf<Map<Int, SaveStateMeta>>(emptyMap()) }
    var thumbs by remember { mutableStateOf<Map<Int, Bitmap>>(emptyMap()) }
    LaunchedEffect(activity.statesVersion) {
        withContext(Dispatchers.IO) {
            val list = session.listStates().associateBy { it.slot }
            states = list
            thumbs = list.keys.mapNotNull { s -> session.thumbnail(s)?.let { s to it } }.toMap()
        }
    }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    LazyColumn(Modifier.fillMaxSize()) {
        items((0..StorageLayout.MAX_SLOT).toList()) { slot ->
            val meta = states[slot]
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(96.dp, 64.dp).background(Color.DarkGray), contentAlignment = Alignment.Center) {
                    thumbs[slot]?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize()) }
                        ?: Text(if (meta == null) "空" else "—", color = Color.Gray)
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(when (slot) { StorageLayout.AUTO_SLOT -> "自動存檔（離開遊戲時）"; StorageLayout.QUICK_SLOT -> "快速存檔"; else -> "存檔槽 $slot" }, style = MaterialTheme.typography.titleSmall)
                    meta?.let {
                        Text(fmt.format(Date(it.createdAtEpochMs)), style = MaterialTheme.typography.bodySmall)
                        if (!session.isStateCompatible(it)) Text("⚠ 不同版本核心建立，可能無法讀取", style = MaterialTheme.typography.bodySmall, color = Color(0xFFFFB74D))
                    }
                }
                if (slot != 0) TextButton(onClick = { activity.saveState(slot) }) { Text("儲存") }
                TextButton(onClick = { activity.loadState(slot) }, enabled = meta != null) { Text("讀取") }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun CheatsTab(activity: GameActivity, session: GameSession, view: GLRetroView) {
    var pasting by remember { mutableStateOf(false) }
    if (pasting) PasteCheatDialog({ pasting = false }) { activity.updateCheats(activity.cheats + it) }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    if (!session.cheatsSupported) {
        Text(
            "內建 3DS 核心不支援金手指。\n請在遊戲庫用「Azahar 開啟」，並把 Azahar 的使用者資料夾設為存檔資料夾內的 3ds/，" +
                "主畫面「金手指」分頁搜尋到的 3DS 金手指會存在 3ds/cheats/，Azahar 會直接讀取。",
            modifier = Modifier.padding(16.dp),
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = !busy, onClick = {
                busy = true; status = "搜尋資料庫…"
                scope.launch {
                    val r = runCatching {
                        withContext(Dispatchers.IO) {
                            session.searchCheats(view, CheatFinder(UrlConnectionHttpClient()))
                        }
                    }
                    busy = false
                    r.onSuccess { found ->
                        if (found == null) { status = "資料庫中沒有這款遊戲，可以用「記憶體搜尋」自己找。"; return@onSuccess }
                        val (source, list) = found
                        val existing = activity.cheats.map { it.code }.toSet()
                        val added = list.filter { it.code !in existing }
                        activity.updateCheats(activity.cheats + added)
                        status = "從$source 加入 ${added.size} 個金手指"
                    }.onFailure { status = "搜尋失敗：${it.message}" }
                }
            }) { Text("自動搜尋金手指") }
            if (session.isDolphin) TextButton(onClick = { pasting = true }) { Text("貼上代碼") }
            Spacer(Modifier.width(12.dp))
            Text("${activity.cheats.count { it.enabled }} / ${activity.cheats.size} 啟用", style = MaterialTheme.typography.bodySmall)
        }
        status?.let { Text(it, modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(activity.cheats) { i, c ->
                Row(
                    Modifier.fillMaxWidth().clickable { activity.updateCheats(activity.cheats.toggle(i)) }.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = c.enabled, onCheckedChange = { activity.updateCheats(activity.cheats.toggle(i)) })
                    Text(c.description, modifier = Modifier.weight(1f))
                    TextButton(onClick = { activity.updateCheats(activity.cheats.filterIndexed { j, _ -> j != i }) }) { Text("刪除") }
                }
            }
        }
    }
}

private fun List<Cheat>.toggle(i: Int) = mapIndexed { j, c -> if (j == i) c.copy(enabled = !c.enabled) else c }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryTab(activity: GameActivity, session: GameSession, view: GLRetroView) {
    val system = session.identity.system
    val memSize = remember { runCatching { view.getMemorySize(GLRetroView.MEMORY_SYSTEM_RAM) }.getOrDefault(0L) }
    if (memSize <= 0) {
        Text("這個核心沒有開放記憶體存取（${session.core.displayName}），無法使用記憶體搜尋。", modifier = Modifier.padding(16.dp))
        return
    }
    // Wii 有兩塊記憶體；第二塊要遊戲開始後核心才會公開
    val regions = remember {
        MemoryRegion.defaultsFor(system).mapIndexedNotNull { i, r ->
            val size = runCatching { view.getMemorySize(MEMORY_IDS[minOf(i, 1)]) }.getOrDefault(0L)
            // GBA 等主機的核心只公開第一塊
            if (i > 0 && !session.isDolphin || size <= 0) null else r.copy(size = size.toInt()) to MEMORY_IDS[minOf(i, 1)]
        }
    }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var picked by remember { mutableIntStateOf(regions.indexOfFirst { it.first.name == activity.memorySearch?.region?.name }.coerceAtLeast(0)) }
    val (region, memId) = regions[picked]
    // 關掉選單再打開時，沿用進行中搜尋的寬度（否則篩選按鈕會因寬度不符而停用）
    var width by remember {
        mutableStateOf(activity.memorySearch?.width ?: if (system == GameSystem.GB || system == GameSystem.GBC) ValueWidth.U8 else ValueWidth.U16)
    }
    var valueText by rememberSaveable { mutableStateOf("") }
    val search = activity.memorySearch
    @Suppress("UNUSED_VARIABLE") val v = activity.memorySearchVersion // 讀取以便更新

    fun run(filter: SearchFilter?) {
        busy = true
        val want = valueText.toLongOrNull()
        // Wii 的記憶體有數十 MB，不能卡住主執行緒
        scope.launch {
            val r = runCatching {
                withContext(Dispatchers.Default) {
                    if (filter == null) activity.memorySearch = null // 先釋放舊快照
                    val snap = view.readMemory(memId, false)
                    if (filter == null || search == null) MemorySearch(region, width, littleEndian = !system.bigEndian).also { s ->
                        s.start(snap, owned = true)
                        want?.let { s.filter(snap, SearchFilter.EqualTo(it), owned = true) }
                    } else search.also { it.filter(snap, filter, owned = true) }
                }
            }
            busy = false
            r.onSuccess { activity.memorySearch = it }.onFailure { activity.showToast("搜尋失敗：${it.message}") }
            activity.memorySearchVersion++
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Text("${region.name}：${region.size / 1024} KB。步驟：輸入目前數值 →「新搜尋」→ 回遊戲讓數值改變 → 再用「等於 / 變小…」篩選。",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
            if (regions.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                regions.forEachIndexed { i, (r, _) -> FilterChip(selected = picked == i, enabled = !busy, onClick = { picked = i }, label = { Text(r.name) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ValueWidth.entries.forEach { w ->
                    FilterChip(selected = width == w, onClick = { width = w }, label = { Text("${w.bytes * 8} 位元") })
                }
            }
            OutlinedTextField(
                value = valueText, onValueChange = { valueText = it.filter(Char::isDigit).take(10) },
                label = { Text("目前數值（可留空）") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = { run(null) }) { Text("新搜尋") }
                val ok = !busy && search != null && search.width == width && search.region.name == region.name
                OutlinedButton(enabled = ok && valueText.isNotEmpty(), onClick = { run(SearchFilter.EqualTo(valueText.toLong())) }) { Text("等於") }
                OutlinedButton(enabled = ok, onClick = { run(SearchFilter.Decreased) }) { Text("變小") }
                OutlinedButton(enabled = ok, onClick = { run(SearchFilter.Increased) }) { Text("變大") }
                OutlinedButton(enabled = ok, onClick = { run(SearchFilter.Unchanged) }) { Text("沒變") }
                OutlinedButton(enabled = ok, onClick = { run(SearchFilter.Changed) }) { Text("變了") }
            }
            search?.let { Text("候選位址：${it.candidateCount}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(vertical = 8.dp)) }
        }
        val hits = if (!busy && search != null && search.region.name == region.name && search.candidateCount <= 200) search.results(50) else emptyList()
        items(hits) { hit -> HitRow(activity, session, hit, search!!.width, memId) }
        if (activity.locks.isNotEmpty()) {
            item { Text("鎖定中", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp)) }
            items(activity.locks) { l ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("%08X = %d".format(l.address, l.value), modifier = Modifier.weight(1f))
                    TextButton(onClick = { activity.updateLocks(activity.locks - l) }) { Text("解除") }
                }
            }
        }
    }
}

@Composable
private fun HitRow(activity: GameActivity, session: GameSession, hit: SearchHit, width: ValueWidth, memId: Int) {
    var target by remember(hit.offset) { mutableStateOf(hit.value.toString()) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("%08X\n目前 %d".format(hit.consoleAddress, hit.value), style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(110.dp))
        OutlinedTextField(
            value = target, onValueChange = { target = it.filter(Char::isDigit).take(10) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
        )
        TextButton(onClick = {
            val v = target.toLongOrNull() ?: return@TextButton
            activity.updateLocks(activity.locks.filterNot { it.address == hit.consoleAddress } + MemoryLock(memId, hit.offset, hit.consoleAddress, width, v))
            activity.showToast("已鎖定 %08X = %d".format(hit.consoleAddress, v))
        }) { Text("鎖定") }
        TextButton(onClick = {
            val v = target.toLongOrNull() ?: return@TextButton
            val sys = session.identity.system
            // GB/GBC 的 WRAM 只有前 8KB 對應固定位址 C000-DFFF
            val cheat = if ((sys == GameSystem.GB || sys == GameSystem.GBC) && hit.offset >= 0x2000) null
            else CheatCodeEncoder.native(sys, "自訂 %08X = %d".format(hit.consoleAddress, v), hit.consoleAddress, width, v)
            if (cheat == null) activity.showToast("這個位址/寬度無法轉成金手指碼，請改用「鎖定」")
            else { activity.updateCheats(activity.cheats + cheat); activity.showToast("已加入金手指：${cheat.code}") }
        }) { Text("存成金手指") }
    }
}

/** GameCube / Wii：手動貼上 Action Replay / Gecko 代碼 */
@Composable
private fun PasteCheatDialog(close: () -> Unit, add: (Cheat) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var gecko by rememberSaveable { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("貼上代碼") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(gecko, { gecko = true }, { Text("Gecko") })
                    FilterChip(!gecko, { gecko = false }, { Text("Action Replay") })
                }
                OutlinedTextField(name, { name = it }, label = { Text("名稱") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(code, { code = it }, label = { Text("代碼（每行 8 碼 + 8 碼）") }, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val c = DolphinCheats.fromPaste(name, code, if (gecko) CheatFormat.GECKO else CheatFormat.ACTION_REPLAY)
                if (c == null) error = "代碼格式不對，例如：043C4C08 00000050" else { add(c); close() }
            }) { Text("加入") }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

/** 內建 Dolphin：立即套用，並記住給之後的遊戲 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DolphinSettings(activity: GameActivity) {
    val settings = remember { AppSettings.get(activity) }
    val scale by settings.dolphinScale.collectAsStateWithLifecycle()
    val pad by settings.wiiController.collectAsStateWithLifecycle()
    Text("內部解析度（太慢就調低，下次開啟遊戲生效）", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (1..4).forEach { s -> FilterChip(scale == s, { settings.setDolphinScale(s) }, { Text("${s}x") }) }
    }
    if (activity.isWii) {
        Text("Wii 控制器", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WiiController.entries.forEach { c -> FilterChip(pad == c, { settings.setWiiController(c); activity.applyDolphinSettings() }, { Text(c.label) }) }
        }
        Text("指標：右搖桿，或在下螢幕滑動。揮動：ZR。HOME：R3。", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun OtherTab(activity: GameActivity, session: GameSession) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("速度", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1, 2, 4).forEach { s -> FilterChip(selected = activity.speed == s, onClick = { activity.setGameSpeed(s) }, label = { Text("${s}x") }) }
        }
        if (session.isDolphin) DolphinSettings(activity)
        SwitchRow("專注模式", activity.focusMode, { activity.toggleFocusMode() }, "第二螢幕全黑、返回鍵連按兩次、勿擾")
        OutlinedButton(onClick = activity::resetGame) { Text("重新開機") }
        HorizontalDivider()
        val id = session.identity
        Text("主機：${id.system.displayName}\n核心：${session.core.displayName}（${session.core.license}）\n" +
            "遊戲代碼：${id.gameCode ?: "—"}　${id.titleId?.let { "Title ID：$it" } ?: id.crc32Hex?.let { "CRC32：$it" } ?: ""}\n" +
            "存檔位置：${if (session.usingInternalStorage) "App 內部（尚未設定存檔資料夾）" else if (session.isDolphin) StorageLayout.BUILTIN_DOLPHIN + "/" else StorageLayout.batterySave(id)}",
            style = MaterialTheme.typography.bodySmall)
    }
}
