package app.pocketemu

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.ui.platform.LocalConfiguration
import app.pocketemu.game.FocusMode
import app.pocketemu.input.KeyCapture
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import app.pocketemu.ui.CheatScreen
import app.pocketemu.ui.DeviceScreen
import app.pocketemu.ui.GamepadScreen
import app.pocketemu.ui.LibraryScreen
import app.pocketemu.ui.StorageScreen

class MainActivity : ComponentActivity() {
    private var tab by mutableIntStateOf(0)

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt("tab", tab) }

    /** 手把：設定按鍵時攔截；平常用 L1 / R1 切換分頁（方向鍵與 A 由系統的焦點導覽處理） */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (KeyCapture.onKey(event)) return true
        val step = when (event.keyCode) { KeyEvent.KEYCODE_BUTTON_L1 -> -1; KeyEvent.KEYCODE_BUTTON_R1 -> 1; else -> 0 }
        if (step != 0) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) tab = (tab + step).mod(Tab.entries.size)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean = KeyCapture.onMotion(ev) || super.dispatchGenericMotionEvent(ev)

    override fun onStart() {
        super.onStart()
        app.pocketemu.external.EdenFocus.restore(this) // 內建 Eden 閃退時留下的勿擾
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        tab = savedInstanceState?.getInt("tab") ?: 0
        FocusMode.restore(this) // 上次閃退時可能留著勿擾
        setContent {
            val ctx = LocalContext.current
            // minSdk 29 < 31，動態配色只在 Android 12+ 使用
            val scheme = when {
                android.os.Build.VERSION.SDK_INT >= 31 && isSystemInDarkTheme() -> dynamicDarkColorScheme(ctx)
                android.os.Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
                isSystemInDarkTheme() -> androidx.compose.material3.darkColorScheme()
                else -> androidx.compose.material3.lightColorScheme()
            }
            MaterialTheme(colorScheme = scheme) { App(tab, { tab = it }) }
        }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    LIBRARY("遊戲庫", Icons.Filled.PlayArrow),
    GAMEPAD("手把", Icons.Filled.Settings),
    DEVICE("裝置", Icons.Filled.Build),
    STORAGE("存檔", Icons.Filled.Star),
    CHEATS("金手指", Icons.Filled.Search),
}

@Composable
private fun App(tab: Int, onTab: (Int) -> Unit, vm: MainViewModel = viewModel()) {
    // 橫向（掌機）把導覽列放左側，上下空間留給遊戲封面
    val rail = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    Scaffold(
        bottomBar = {
            if (!rail) NavigationBar {
                Tab.entries.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { onTab(i) },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { padding ->
        Row(Modifier.padding(padding).consumeWindowInsets(padding)) {
        if (rail) NavigationRail {
            Tab.entries.forEachIndexed { i, t ->
                NavigationRailItem(selected = tab == i, onClick = { onTab(i) }, icon = { Icon(t.icon, contentDescription = null) }, label = { Text(t.label) })
            }
        }
        val m = Modifier.weight(1f)
        when (Tab.entries[tab]) {
            Tab.LIBRARY -> LibraryScreen(vm, onFindCheats = { rom ->
                vm.onRomPicked(rom.uri)
                onTab(Tab.CHEATS.ordinal)
            }, modifier = m)
            Tab.GAMEPAD -> GamepadScreen(m)
            Tab.DEVICE -> DeviceScreen(vm, m)
            Tab.STORAGE -> StorageScreen(vm, m)
            Tab.CHEATS -> CheatScreen(vm, m)
        }
        }
    }
}
