package app.pocketemu

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import app.pocketemu.ui.CheatScreen
import app.pocketemu.ui.DeviceScreen
import app.pocketemu.ui.LibraryScreen
import app.pocketemu.ui.StorageScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val ctx = LocalContext.current
            // minSdk 29 < 31，動態配色只在 Android 12+ 使用
            val scheme = when {
                android.os.Build.VERSION.SDK_INT >= 31 && isSystemInDarkTheme() -> dynamicDarkColorScheme(ctx)
                android.os.Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
                isSystemInDarkTheme() -> androidx.compose.material3.darkColorScheme()
                else -> androidx.compose.material3.lightColorScheme()
            }
            MaterialTheme(colorScheme = scheme) { App() }
        }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    LIBRARY("遊戲庫", Icons.Filled.PlayArrow),
    DEVICE("裝置與驅動", Icons.Filled.Build),
    STORAGE("存檔", Icons.Filled.Star),
    CHEATS("金手指", Icons.Filled.Search),
}

@Composable
private fun App(vm: MainViewModel = viewModel()) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { padding ->
        val m = Modifier.padding(padding)
        when (Tab.entries[tab]) {
            Tab.LIBRARY -> LibraryScreen(vm, onFindCheats = { rom ->
                vm.onRomPicked(rom.uri)
                tab = Tab.CHEATS.ordinal
            }, modifier = m)
            Tab.DEVICE -> DeviceScreen(vm, m)
            Tab.STORAGE -> StorageScreen(vm, m)
            Tab.CHEATS -> CheatScreen(vm, m)
        }
    }
}
