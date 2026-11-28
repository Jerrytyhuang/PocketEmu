package app.pocketemu.storage

import android.content.Context
import app.pocketemu.core.storage.LocalStorageTree
import app.pocketemu.core.storage.StorageTree
import java.io.File

/** 有選資料夾就用 SAF；還沒選時退回 App 內部儲存，讓使用者不設定也能直接玩 */
object TreeAccess {
    fun open(context: Context): Pair<StorageTree, Boolean> {
        val saf = runCatching { StorageRootStore(context).openTree() }.getOrNull()
        return if (saf != null) saf to false
        else LocalStorageTree(File(context.filesDir, "userdata").apply { mkdirs() }) to true
    }
}
