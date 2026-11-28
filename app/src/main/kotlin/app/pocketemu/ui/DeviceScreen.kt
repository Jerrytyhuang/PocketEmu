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

@Composable
fun DeviceScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val s by vm.device.collectAsStateWithLifecycle()
    val info = s.info
    LazyColumn(modifier) {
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
