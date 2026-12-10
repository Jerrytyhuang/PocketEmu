package app.pocketemu.pc.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketemu.core.model.GameSystem
import app.pocketemu.pc.Os
import app.pocketemu.pc.Platform
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser

@Composable
fun PocketEmuTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val accent = Color(0xFF7C5CFF)
    MaterialTheme(
        colorScheme = if (dark) darkColorScheme(primary = accent, secondary = Color(0xFF4FD1C5))
        else lightColorScheme(primary = accent, secondary = Color(0xFF0E9F8E)),
        content = content,
    )
}

val GameSystem.shortName: String
    get() = when (this) {
        GameSystem.GB -> "GB"; GameSystem.GBC -> "GBC"; GameSystem.GBA -> "GBA"
        GameSystem.NDS -> "NDS"; GameSystem.N3DS -> "3DS"
    }

val GameSystem.color: Color
    get() = when (this) {
        GameSystem.GB -> Color(0xFF8B956D)
        GameSystem.GBC -> Color(0xFF3FA34D)
        GameSystem.GBA -> Color(0xFF5B4BB7)
        GameSystem.NDS -> Color(0xFF6E7681)
        GameSystem.N3DS -> Color(0xFFD7263D)
    }

@Composable
fun SystemBadge(system: GameSystem, modifier: Modifier = Modifier) {
    Text(
        system.shortName,
        color = Color.White,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier.clip(RoundedCornerShape(4.dp)).background(system.color).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** 原生的檔案 / 資料夾選擇對話框 */
object Dialogs {
    fun chooseFile(title: String, extensions: Set<String>? = null, startDir: File? = null): File? {
        val d = FileDialog(null as Frame?, title, FileDialog.LOAD)
        startDir?.let { d.directory = it.path }
        if (extensions != null) {
            d.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in extensions }
            // Windows 的 FileDialog 不支援 FilenameFilter，改用萬用字元
            if (Platform.os == Os.WINDOWS) d.file = extensions.joinToString(";") { "*.$it" }
        }
        d.isVisible = true
        return d.file?.let { File(d.directory, it) }
    }

    fun chooseDirectory(title: String, startDir: File? = null): File? {
        if (Platform.os == Os.MAC) {
            System.setProperty("apple.awt.fileDialogForDirectories", "true")
            try {
                val d = FileDialog(null as Frame?, title, FileDialog.LOAD)
                startDir?.let { d.directory = it.path }
                d.isVisible = true
                return d.file?.let { File(d.directory, it) }
            } finally {
                System.setProperty("apple.awt.fileDialogForDirectories", "false")
            }
        }
        val c = JFileChooser(startDir).apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isMultiSelectionEnabled = false
        }
        return if (c.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) c.selectedFile else null
    }
}
