package app.pocketemu.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pocketemu.MainViewModel
import app.pocketemu.core.model.GameSystem
import app.pocketemu.external.ExternalEmulator
import app.pocketemu.external.ExternalEmulators
import app.pocketemu.game.GameActivity
import app.pocketemu.library.CoverRepository
import app.pocketemu.library.RomEntry
import app.pocketemu.library.IdentityCache
import app.pocketemu.core.cheats.SwitchCheats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LibraryScreen(vm: MainViewModel, onFindCheats: (RomEntry) -> Unit, modifier: Modifier = Modifier) {
    val s by vm.library.collectAsStateWithLifecycle()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(vm::onRomFolderPicked)
    }
    var selected by remember { mutableStateOf<RomEntry?>(null) }
    var filter by rememberSaveable { mutableStateOf<GameSystem?>(null) }
    LifecycleResumeEffect(Unit) { vm.refreshExternal(); onPauseOrDispose { } }

    val counts = remember(s.roms) { s.roms.groupingBy { it.system }.eachCount() }
    val shown = remember(s.roms, filter) { s.roms.filter { filter == null || it.system == filter } }

    LazyVerticalGrid(
        GridCells.Adaptive(116.dp), modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        s.folderUri?.let { "${it.lastPathSegment?.substringAfter(':')}　${s.roms.size} 款" }
                            ?: "選擇放遊戲的資料夾（會往下找 4 層）。支援 FC、SFC、GB/GBC/GBA、NDS、3DS、GameCube、Wii、Switch",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                    )
                    if (s.folderUri != null) OutlinedButton(onClick = vm::scanRoms, enabled = !s.scanning) { Text("重新掃描") }
                    Button(onClick = { pickFolder.launch(null) }) { Text(if (s.folderUri == null) "選擇資料夾" else "變更資料夾") }
                }
                if (s.scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                StatusText(s.message)
                if (counts.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(filter == null, { filter = null }, { Text("全部") }) }
                    items(GameSystem.entries.filter { it in counts }) { sys ->
                        FilterChip(filter == sys, { filter = sys }, { Text("${sys.shortName} ${counts[sys]}") })
                    }
                }
            }
        }
        items(shown, key = { it.uri.toString() }) { rom -> GameCard(rom) { selected = rom } }
    }
    selected?.let { rom -> GameDialog(vm, rom, onFindCheats) { selected = null } }
}

@Composable
private fun rememberCover(rom: RomEntry): Bitmap? {
    val repo = CoverRepository.get(LocalContext.current)
    val version by repo.version.collectAsStateWithLifecycle()
    return produceState<Bitmap?>(null, rom.uri, version) { value = repo.load(rom) }.value
}

@Composable
private fun GameCard(rom: RomEntry, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    // 用手把操作時，要一眼看出目前選到哪一款
    val border = if (focused) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, Color.Transparent)
    Column(
        Modifier.clip(shape).border(border, shape).onFocusChanged { focused = it.isFocused }.clickable(onClick = onClick).padding(4.dp),
    ) {
        CoverBox(rom, Modifier.fillMaxWidth().aspectRatio(0.9f))
        Text(rom.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun CoverBox(rom: RomEntry, modifier: Modifier) {
    val cover = rememberCover(rom)
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (cover != null) Image(cover.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        else Text(rom.title.take(12), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(8.dp))
        Text(rom.system.shortName, style = MaterialTheme.typography.labelSmall, color = Color.White,
            modifier = Modifier.align(Alignment.TopStart).background(Color(0xB0000000), RoundedCornerShape(bottomEnd = 6.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
private fun GameDialog(vm: MainViewModel, rom: RomEntry, onFindCheats: (RomEntry) -> Unit, close: () -> Unit) {
    val s by vm.library.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { CoverRepository.get(context).setCustom(rom, uri) }
    }
    var edenCheats by remember { mutableStateOf(false) }
    if (edenCheats) { EdenCheatDialog(rom, close); return }
    val external = ExternalEmulator.forSystem(rom.system)
    val installed = external != null && s.external[external] != null
    AlertDialog(
        onDismissRequest = close,
        title = { Text(rom.title) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CoverBox(rom, Modifier.width(110.dp).aspectRatio(0.9f))
                Column {
                    Text("${rom.system.displayName}\n%.1f MB".format(rom.size / 1048576.0), style = MaterialTheme.typography.bodySmall)
                    if (external != null && !installed) {
                        Text("需要先安裝 ${external.displayName}：到「裝置」分頁安裝。".let { if (rom.system.externalOnly) it else "$it\n也可以直接用內建核心開始。" },
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    }
                    TextButton(onClick = { pickCover.launch(arrayOf("image/*")) }) { Text("自選封面") }
                }
            }
        },
        confirmButton = {
            Row {
                if (rom.system.hasCheatTools) TextButton(onClick = { close(); onFindCheats(rom) }) { Text("金手指") }
                if (external != null && ExternalEmulators.isEmbedded(external)) TextButton(onClick = { edenCheats = true }) { Text("金手指") }
                if (installed) TextButton(onClick = { close(); vm.launchExternal(external!!, rom.uri) }) { Text(if (ExternalEmulators.isEmbedded(external!!)) "開始遊戲" else "用 ${external.displayName} 開啟") }
                if (!rom.system.externalOnly) TextButton(onClick = { close(); context.startActivity(GameActivity.intent(context, rom.uri)) }) {
                    Text(if (external != null) "內建核心" else "開始遊戲")
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

/** Switch：把 Atmosphère 格式的金手指放到內建 Eden 讀取的位置；開關在 Eden 的遊戲選單 */
@Composable
private fun EdenCheatDialog(rom: RomEntry, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var id by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val valid = SwitchCheats.titleId(id)
    LaunchedEffect(rom) {
        id = withContext(Dispatchers.IO) { runCatching { IdentityCache(context).getOrIdentify(rom.uri).titleId }.getOrNull() }.orEmpty()
        if (id.isEmpty()) message = "從檔案看不出 Title ID，請自己輸入（在 Eden 長按遊戲可以看到）。"
    }
    LaunchedEffect(valid) {
        if (valid != null && text.isEmpty()) text = withContext(Dispatchers.IO) { ExternalEmulators.readEdenCheats(context, valid) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { s ->
                        val b = s.readNBytesCompat(1 shl 20)
                        check(b.size < 1 shl 20) { "檔案太大，不像金手指檔" }
                        b.toString(Charsets.UTF_8)
                    }
                }
            }.onSuccess { text = it.removePrefix("\uFEFF"); message = null }.onFailure { message = "讀取失敗：${it.message}" }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("金手指：${rom.title}") },
        text = {
            Column {
                OutlinedTextField(id, { id = it.trim().take(16) }, label = { Text("Title ID（16 碼）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(text, { text = it }, label = { Text("Atmosphère 格式：[名稱] 換行接代碼") }, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text("從檔案匯入") }
                Text(message ?: "代碼必須符合遊戲的版本。儲存後重新開始遊戲，再從 Eden 的遊戲選單開關。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = valid != null, onClick = {
                val err = if (text.isBlank()) null else SwitchCheats.check(text).error
                if (err != null) message = err
                else scope.launch {
                    runCatching { withContext(Dispatchers.IO) { ExternalEmulators.writeEdenCheats(context, valid!!, text) } }
                        .onSuccess { close() }.onFailure { message = "儲存失敗：${it.message}" }
                }
            }) { Text("儲存") }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
    while (out.size() < max) { val n = read(buf, 0, minOf(buf.size, max - out.size())); if (n < 0) break; out.write(buf, 0, n) }
    return out.toByteArray()
}
