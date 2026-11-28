package app.pocketemu.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.edit

/** 記住使用者選擇的存檔資料夾，並取得永久存取權（重開機後仍有效） */
class StorageRootStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("storage", Context.MODE_PRIVATE)

    var rootUri: Uri?
        get() = prefs.getString(KEY, null)?.let(Uri::parse)?.takeIf(::stillGranted)
        private set(value) = prefs.edit { putString(KEY, value?.toString()) }

    fun setRoot(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(uri, flags)
        // 釋放舊資料夾的權限，避免累積（系統上限 512 個）
        rootUri?.takeIf { it != uri }?.let {
            runCatching { context.contentResolver.releasePersistableUriPermission(it, flags) }
        }
        rootUri = uri
    }

    fun openTree(): SafStorageTree? = rootUri?.let { SafStorageTree(context, it) }

    private fun stillGranted(uri: Uri) =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }

    private companion object { const val KEY = "root_uri" }
}
