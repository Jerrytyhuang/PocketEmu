package app.pocketemu.core.storage

import app.pocketemu.core.rom.GameIdentity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SaveStateMeta(
    val slot: Int,
    val system: String,
    val storageKey: String,
    val gameTitle: String,
    val coreId: String,
    val coreVersion: String,
    val createdAtEpochMs: Long,
    val sizeBytes: Long,
)

class SaveManager(
    private val tree: StorageTree,
    private val keepBackups: Int = 3,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    // ---------- 遊戲內存檔 ----------

    fun readBatterySave(id: GameIdentity): ByteArray? {
        val p = StorageLayout.batterySave(id)
        return if (tree.exists(p)) tree.readBytes(p) else null
    }

    /**
     * 開始遊戲時呼叫一次：把「這次遊玩前」的存檔輪替成 .bak1（.bak1→.bak2…）。
     * 遊玩中的定期寫入（[writeBatterySave]）不會輪替，因此 .bak1～.bak3 永遠是最近 3 次開始遊玩前的版本，
     * 不會被每 30 秒一次的自動存檔洗掉。
     */
    fun beginSession(id: GameIdentity) {
        val p = StorageLayout.batterySave(id)
        if (!tree.exists(p)) return
        val current = tree.readBytes(p)
        val bak1 = "$p.bak1"
        if (tree.exists(bak1) && tree.readBytes(bak1).contentEquals(current)) return
        writeWithRotation(p, current)
    }

    /** 遊玩中寫入：內容沒變就不寫；有變則安全寫入（.tmp → 改名），不輪替備份 */
    fun writeBatterySave(id: GameIdentity, data: ByteArray): Boolean {
        if (data.isEmpty()) return false
        val p = StorageLayout.batterySave(id)
        if (tree.exists(p) && tree.readBytes(p).contentEquals(data)) return false
        SaveManager(tree, keepBackups = 0, clock).writeWithRotation(p, data)
        return true
    }

    /**
     * 安全寫入：先寫 .tmp，成功後才輪替 → 中途閃退也不會毀掉原本的存檔。
     * name.sav.bak2 → .bak3，.bak1 → .bak2，name.sav → .bak1，.tmp → name.sav
     */
    fun writeWithRotation(path: String, data: ByteArray) {
        val name = path.substringAfterLast('/')
        val dir = path.substringBeforeLast('/', "")
        fun sib(n: String) = if (dir.isEmpty()) n else "$dir/$n"

        val tmp = sib("$name.tmp")
        tree.writeBytes(tmp, data)

        if (tree.exists(path) && keepBackups > 0) {
            if (tree.exists(sib("$name.bak$keepBackups"))) tree.delete(sib("$name.bak$keepBackups"))
            for (i in keepBackups - 1 downTo 1) {
                val from = sib("$name.bak$i")
                if (tree.exists(from)) tree.renameInPlace(from, "$name.bak${i + 1}")
            }
            tree.renameInPlace(path, "$name.bak1")
        } else if (tree.exists(path)) {
            tree.delete(path)
        }
        tree.renameInPlace(tmp, name)
    }

    fun listBackups(id: GameIdentity): List<String> {
        val p = StorageLayout.batterySave(id)
        return (1..keepBackups).map { "$p.bak$it" }.filter(tree::exists)
    }

    fun restoreBackup(id: GameIdentity, backupIndex: Int) {
        val p = StorageLayout.batterySave(id)
        val data = tree.readBytes("$p.bak$backupIndex")
        writeWithRotation(p, data) // 還原本身也會保留目前的版本
    }

    // ---------- 即時存檔 ----------

    fun writeState(
        id: GameIdentity, slot: Int, state: ByteArray, thumbnailPng: ByteArray?,
        coreId: String, coreVersion: String,
    ): SaveStateMeta {
        require(slot in 0..StorageLayout.MAX_SLOT) { "slot 需介於 0..${StorageLayout.MAX_SLOT}" }
        writeWithRotationIfAuto(id, slot, state)
        thumbnailPng?.let { tree.writeBytes(StorageLayout.stateThumb(id, slot), it) }
        val meta = SaveStateMeta(
            slot, id.system.name, id.storageKey, id.internalTitle, coreId, coreVersion, clock(), state.size.toLong(),
        )
        tree.writeText(StorageLayout.stateMeta(id, slot), json.encodeToString(SaveStateMeta.serializer(), meta))
        return meta
    }

    private fun writeWithRotationIfAuto(id: GameIdentity, slot: Int, state: ByteArray) {
        val p = StorageLayout.stateFile(id, slot)
        // 手動槽直接覆寫（使用者自己選的），自動槽保留 1 份上一次的結果以防誤存
        if (slot == StorageLayout.AUTO_SLOT) SaveManager(tree, keepBackups = 1, clock).writeWithRotation(p, state)
        else tree.writeBytes(p, state)
    }

    fun readState(id: GameIdentity, slot: Int): ByteArray? =
        StorageLayout.stateFile(id, slot).takeIf(tree::exists)?.let(tree::readBytes)

    fun listStates(id: GameIdentity): List<SaveStateMeta> =
        (0..StorageLayout.MAX_SLOT).mapNotNull { slot ->
            val m = StorageLayout.stateMeta(id, slot)
            if (!tree.exists(m) || !tree.exists(StorageLayout.stateFile(id, slot))) null
            else runCatching { json.decodeFromString(SaveStateMeta.serializer(), tree.readText(m)) }.getOrNull()
        }

    /** 讀取前檢查：核心版本不同時提醒使用者（即時存檔通常不跨版本相容） */
    fun isStateCompatible(meta: SaveStateMeta, coreId: String, coreVersion: String): Boolean =
        meta.coreId == coreId && meta.coreVersion == coreVersion
}
