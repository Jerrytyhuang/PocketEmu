package app.pocketemu.core.storage

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class BackupManifest(
    val app: String = "PocketEmu",
    val formatVersion: Int = 1,
    val createdAtEpochMs: Long,
    val includesStates: Boolean,
    val files: List<String>,
)

data class RestoreReport(val restored: List<String>, val skipped: List<String>)

/**
 * ZIP 備份 / 還原。輸出可以是 backups/ 內的檔案，或透過 SAF 選擇的雲端資料夾（Google Drive 等）。
 * .tmp 與 .bak 檔不納入備份。
 */
class BackupManager(private val tree: StorageTree, private val clock: () -> Long = System::currentTimeMillis) {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    fun collect(includeStates: Boolean): List<String> {
        val dirs = buildList {
            add(StorageLayout.SAVES); add(StorageLayout.CHEATS); add(StorageLayout.CHEATS_3DS)
            if (includeStates) { add(StorageLayout.STATES); add(StorageLayout.BUILTIN_3DS) }
        }
        return dirs.flatMap { tree.walkFiles(it) }
            .filterNot { it.endsWith(".tmp") || Regex("""\.bak\d+$""").containsMatchIn(it) }
            .sorted()
    }

    fun createBackup(out: OutputStream, includeStates: Boolean): BackupManifest {
        val files = collect(includeStates)
        val manifest = BackupManifest(createdAtEpochMs = clock(), includesStates = includeStates, files = files)
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(json.encodeToString(BackupManifest.serializer(), manifest).toByteArray())
            zip.closeEntry()
            for (f in files) {
                zip.putNextEntry(ZipEntry(f))
                tree.openRead(f).use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        return manifest
    }

    /** 備份檔名，例如 backups/2026-11-28_143000_full.zip */
    fun defaultBackupPath(includeStates: Boolean): String {
        val t = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(clock()), java.time.ZoneId.systemDefault())
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss").format(t)
        return "${StorageLayout.BACKUPS}/${stamp}_${if (includeStates) "full" else "saves"}.zip"
    }

    /**
     * 還原。既有的遊戲內存檔不會被直接蓋掉，而是透過 [SaveManager.writeWithRotation] 保留成 .bak1。
     * 只接受 saves/、cheats/、states/ 下的路徑，避免惡意 ZIP 寫到其他地方（zip slip）。
     */
    fun restore(input: InputStream, overwriteStates: Boolean = false): RestoreReport {
        val saver = SaveManager(tree)
        val restored = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val allowed = listOf(StorageLayout.SAVES, StorageLayout.CHEATS, StorageLayout.STATES, StorageLayout.CHEATS_3DS, StorageLayout.BUILTIN_3DS)

        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.replace('\\', '/')
                val safe = !e.isDirectory && name.split('/').none { it == ".." || it.isEmpty() } &&
                    allowed.any { name.startsWith("$it/") }
                if (!safe) { if (name != "manifest.json" && !e.isDirectory) skipped += name; continue }

                val data = zip.readBytes()
                val exists = tree.exists(name)
                when {
                    exists && tree.readBytes(name).contentEquals(data) -> skipped += name
                    name.startsWith("${StorageLayout.STATES}/") && exists && !overwriteStates -> skipped += name
                    name.startsWith("${StorageLayout.SAVES}/") || name.startsWith("${StorageLayout.BUILTIN_3DS}/") -> {
                        saver.writeWithRotation(name, data); restored += name
                    }
                    else -> { tree.writeBytes(name, data); restored += name }
                }
            }
        }
        return RestoreReport(restored, skipped)
    }
}
