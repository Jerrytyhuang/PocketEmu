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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.pocketemu.core.cheats.Cheat
import app.pocketemu.core.cheats.CheatCodeEncoder
import app.pocketemu.core.cheats.CheatFinder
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
    val tabs = listOf("即時存檔", "金手指", "記憶體搜尋", "其他")
    // Surface 提供深色背景與對應的文字顏色（不透明，避免看到後面的遊戲畫面）
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
    Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(session.identity.internalTitle.ifBlank { "遊戲" }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            OutlinedButton(onClick = activity::exitGame) { Text("存檔並結束") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = activity::closeMenu) { Text("繼續遊戲") }
        }
        TabRow(selectedTabIndex = tab, modifier = Modifier.padding(top = 8.dp)) {
            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        when (tab) {
            0 -> StatesTab(activity, session)
            1 -> CheatsTab(activity, session)
            2 -> MemoryTab(activity, session, view)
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
                    Text(if (slot == 0) "自動存檔（離開遊戲時）" else "存檔槽 $slot", style = MaterialTheme.typography.titleSmall)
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
private fun CheatsTab(activity: GameActivity, session: GameSession) {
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
                            val finder = CheatFinder(UrlConnectionHttpClient())
                            val best = finder.findCandidates(session.identity).firstOrNull() ?: return@withContext null
                            best to finder.download(best)
                        }
                    }
                    busy = false
                    r.onSuccess { found ->
                        if (found == null) { status = "資料庫中沒有這款遊戲，可以用「記憶體搜尋」自己找。"; return@onSuccess }
                        val (cand, list) = found
                        val existing = activity.cheats.map { it.code }.toSet()
                        val added = list.filter { it.code !in existing }
                        activity.updateCheats(activity.cheats + added)
                        status = "從「${cand.displayName}」加入 ${added.size} 個金手指（相符度 ${cand.score}）"
                    }.onFailure { status = "搜尋失敗：${it.message}" }
                }
            }) { Text("自動搜尋金手指") }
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
    val base = MemoryRegion.defaultsFor(system).first()
    val region = MemoryRegion(base.name, base.consoleBase, memSize.toInt())
    // 關掉選單再打開時，沿用進行中搜尋的寬度（否則篩選按鈕會因寬度不符而停用）
    var width by remember {
        mutableStateOf(activity.memorySearch?.width ?: if (system == GameSystem.GB || system == GameSystem.GBC) ValueWidth.U8 else ValueWidth.U16)
    }
    var valueText by rememberSaveable { mutableStateOf("") }
    val search = activity.memorySearch
    @Suppress("UNUSED_VARIABLE") val v = activity.memorySearchVersion // 讀取以便更新

    fun snapshot() = view.readMemory(GLRetroView.MEMORY_SYSTEM_RAM, false)
    fun run(filter: SearchFilter?) {
        val snap = snapshot()
        if (filter == null || search == null || search.width != width) {
            val s = MemorySearch(region, width)
            s.start(snap)
            valueText.toLongOrNull()?.let { s.filter(snap, SearchFilter.EqualTo(it)) }
            activity.memorySearch = s
        } else search.filter(snap, filter)
        activity.memorySearchVersion++
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Text("${region.name}：${memSize / 1024} KB。步驟：輸入目前數值 →「新搜尋」→ 回遊戲讓數值改變 → 再用「等於 / 變小…」篩選。",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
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
                Button(onClick = { run(null) }) { Text("新搜尋") }
                val ok = search != null && search.width == width
                OutlinedButton(enabled = ok && valueText.isNotEmpty(), onClick = { run(SearchFilter.EqualTo(valueText.toLong())) }) { Text("等於") }
                OutlinedButton(enabled = ok, onClick = { run(SearchFilter.Decreased) }) { Text("變小") }
                OutlinedButton(enabled = ok, onClick = { run(SearchFilter.Increased) }) { Text("變大") }
                OutlinedButton(enabled = ok, onClick = { run(SearchFilter.Unchanged) }) { Text("沒變") }
                OutlinedButton(enabled = ok, onClick = { run(SearchFilter.Changed) }) { Text("變了") }
            }
            search?.let { Text("候選位址：${it.candidateCount}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(vertical = 8.dp)) }
        }
        val hits = if (search != null && search.candidateCount <= 200) search.results(50) else emptyList()
        items(hits) { hit -> HitRow(activity, session, hit, search!!.width) }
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
private fun HitRow(activity: GameActivity, session: GameSession, hit: SearchHit, width: ValueWidth) {
    var target by remember(hit.offset) { mutableStateOf(hit.value.toString()) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("%08X\n目前 %d".format(hit.consoleAddress, hit.value), style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(110.dp))
        OutlinedTextField(
            value = target, onValueChange = { target = it.filter(Char::isDigit).take(10) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
        )
        TextButton(onClick = {
            val v = target.toLongOrNull() ?: return@TextButton
            activity.updateLocks(activity.locks.filterNot { it.offset == hit.offset } + MemoryLock(hit.offset, hit.consoleAddress, width, v))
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

@Composable
private fun OtherTab(activity: GameActivity, session: GameSession) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("速度", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1, 2, 4).forEach { s -> FilterChip(selected = activity.speed == s, onClick = { activity.setGameSpeed(s) }, label = { Text("${s}x") }) }
        }
        OutlinedButton(onClick = activity::resetGame) { Text("重新開機") }
        HorizontalDivider()
        val id = session.identity
        Text("主機：${id.system.displayName}\n核心：${session.core.displayName}（${session.core.license}）\n" +
            "遊戲代碼：${id.gameCode ?: "—"}　${id.titleId?.let { "Title ID：$it" } ?: id.crc32Hex?.let { "CRC32：$it" } ?: ""}\n" +
            "存檔位置：${if (session.usingInternalStorage) "App 內部（尚未設定存檔資料夾）" else StorageLayout.batterySave(id)}",
            style = MaterialTheme.typography.bodySmall)
    }
}
