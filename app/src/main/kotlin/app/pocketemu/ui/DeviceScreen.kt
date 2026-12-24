package app.pocketemu.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pocketemu.MainViewModel
import app.pocketemu.core.gpu.Confidence
import app.pocketemu.core.gpu.GpuFamily
import app.pocketemu.external.ExternalEmulator
import app.pocketemu.external.ExternalEmulators
import app.pocketemu.settings.AppSettings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
fun DeviceScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val s by vm.device.collectAsStateWithLifecycle()
    val info = s.info
    val lib by vm.library.collectAsStateWithLifecycle()
    val settings = AppSettings.get(LocalContext.current)
    val onlineCovers by settings.onlineCovers.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) { vm.refreshExternal(); onPauseOrDispose { } }
    LazyColumn(modifier) {
        item {
            SectionCard("其他模擬器") {
                ExternalEmulator.entries.forEach { e ->
                    val version = lib.external[e]
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${e.displayName}　${version ?: "尚未安裝"}", style = MaterialTheme.typography.bodyLarge)
                            Text(if (ExternalEmulators.isEmbedded(e)) "Nintendo Switch。第一次使用要在「金鑰與設定」匯入你自己主機的金鑰與韌體。" else e.description, style = MaterialTheme.typography.bodySmall)
                        }
                        val context = LocalContext.current
                        if (ExternalEmulators.isEmbedded(e)) OutlinedButton(onClick = { ExternalEmulators.openEmbeddedEden(context) }) { Text("金鑰與設定") }
                        else OutlinedButton(onClick = { vm.installExternal(e) }, enabled = lib.downloading == null) {
                            Text(when { e.website != null -> "官方網站"; version == null -> "下載安裝"; else -> "更新" })
                        }
                    }
                }
                lib.downloading?.let { p ->
                    if (p > 0) LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
                StatusText(lib.externalMessage)
            }
        }
        item {
            SectionCard("封面") {
                SwitchRow("自動下載封面", onlineCovers, settings::setOnlineCovers,
                    "從 GitHub 的 libretro-thumbnails 下載。Switch 沒有線上封面，可在遊戲選單自選圖片。")
            }
        }
        item {
            SectionCard("裝置資訊") {
                if (info == null) { CircularProgressIndicator(Modifier.padding(8.dp)); return@SectionCard }
                KeyValue("機型", info.deviceModel)
                KeyValue("SoC", listOfNotNull(info.socManufacturer, info.socModel).joinToString(" ").ifEmpty { null })
                val family = GpuFamily.parse(info.glRenderer)
                KeyValue("GPU", if (family is GpuFamily.Unknown) info.glRenderer else "${family.label}（${info.glRenderer}）")
                KeyValue("OpenGL ES", info.glVersion)
                KeyValue("Vulkan", info.vulkanVersionString ?: "不支援")
                KeyValue("Android API", info.androidApi.toString())
                KeyValue("記憶體 / CPU", "${info.totalRamMb} MB / ${info.cpuCores} 核")
            }
        }
        items(s.recommendations) { r ->
            SectionCard("${r.system.displayName}：${r.api.label} + ${r.driver.label}") {
                val conf = when (r.confidence) { Confidence.HIGH -> "高"; Confidence.MEDIUM -> "中"; Confidence.LOW -> "低" }
                Text("可信度：$conf　失敗時退回：${r.fallbackApi.label}", style = MaterialTheme.typography.labelMedium)
                r.reasons.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp)) }
                r.optional?.let { Text("進階選項：${it.label}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
        item {
            SectionCard("自訂驅動（Turnip）") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Button(onClick = vm::refreshDriverCatalog, enabled = !s.loadingDrivers && info != null) { Text("查詢最佳驅動") }
                    if (s.loadingDrivers) { Spacer(Modifier.width(12.dp)); CircularProgressIndicator() }
                }
                s.bestPackages.forEach { (choice, pkg) ->
                    Text("${choice.label}：", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                    if (pkg == null) Text("找不到符合的驅動包", style = MaterialTheme.typography.bodySmall)
                    else {
                        Text("${pkg.assetName}\n來源 ${pkg.source.owner}/${pkg.source.repo}・${pkg.releaseTag}・${pkg.publishedAt.take(10)}",
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { vm.downloadDriver(pkg) }, enabled = !s.loadingDrivers) { Text("下載") }
                    }
                }
                if (s.installedDrivers.isNotEmpty()) {
                    Text("已下載：", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                    s.installedDrivers.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item { StatusText(s.message) }
    }
}
