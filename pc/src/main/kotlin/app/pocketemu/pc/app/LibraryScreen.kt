package app.pocketemu.pc.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketemu.core.model.GameSystem

@Composable
fun LibraryScreen(model: AppModel) {
    var tab by remember { mutableStateOf(0) }
    Surface(Modifier.fillMaxSize()) {
        Column {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("遊戲庫") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("存檔與備份") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("設定") })
            }
            when (tab) {
                0 -> GameList(model)
                1 -> StorageScreen(model)
                else -> SettingsScreen(model)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GameList(model: AppModel) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<GameSystem?>(null) }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                Dialogs.chooseDirectory("選擇放遊戲 ROM 的資料夾（會包含子資料夾）")?.let { model.addFolders(listOf(it)) }
            }) {
                Icon(Icons.Default.CreateNewFolder, null); Spacer(Modifier.width(6.dp)); Text("加入資料夾")
            }
            OutlinedButton(onClick = {
                Dialogs.chooseFile("選擇遊戲 ROM", GameSystem.entries.flatMap { it.extensions }.toSet())?.let(model::play)
            }) {
                Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("開啟檔案")
            }
            IconButton(onClick = { model.rescan() }, enabled = !model.scanning) { Icon(Icons.Default.Refresh, "重新掃描") }
            Spacer(Modifier.weight(1f))
            OutlinedTextField(
                query, { query = it },
                placeholder = { Text("搜尋") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
                modifier = Modifier.width(240.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(filter == null, { filter = null }, label = { Text("全部 ${model.games.size}") })
            for (s in GameSystem.entries) {
                val n = model.games.count { it.identity.system == s }
                if (n > 0) FilterChip(filter == s, { filter = if (filter == s) null else s }, label = { Text("${s.shortName} $n") })
            }
            Spacer(Modifier.weight(1f))
            if (model.scanning) Text(model.scanProgress, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))

        val shown = model.games.filter { g ->
            (filter == null || g.identity.system == filter) &&
                (query.isBlank() || g.title.contains(query, true) || g.identity.internalTitle.contains(query, true))
        }
        if (model.games.isEmpty() && !model.scanning) {
            EmptyLibrary(model)
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.file.path }) { g ->
                Row(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onDoubleClick = { model.play(g) }, onClick = {})
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SystemBadge(g.identity.system, Modifier.width(44.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(g.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(g.identity.internalTitle.takeIf { it.isNotBlank() }, g.identity.gameCode, g.identity.titleId)
                                .distinct().joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    IconButton(onClick = { model.play(g) }) { Icon(Icons.Default.PlayArrow, "開始遊戲") }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun EmptyLibrary(model: AppModel) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("還沒有遊戲", style = MaterialTheme.typography.titleLarge)
            Text(
                if (model.romFolders.isEmpty()) "按「加入資料夾」選擇放 ROM 的資料夾（.gb .gbc .gba .nds .3ds .cci .cxi .3dsx）"
                else "在加入的資料夾裡沒有找到 ROM",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
