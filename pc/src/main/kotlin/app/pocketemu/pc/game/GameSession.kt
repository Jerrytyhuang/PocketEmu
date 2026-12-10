package app.pocketemu.pc.game

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketemu.core.cheats.Cheat
import app.pocketemu.core.cheats.CheatFormat
import app.pocketemu.core.cheats.ChtFormat
import app.pocketemu.core.cheats.GatewayFormat
import app.pocketemu.core.cheats.MemoryRegion
import app.pocketemu.core.cheats.ValueWidth
import app.pocketemu.core.emulation.CoreDescriptor
import app.pocketemu.core.model.GameSystem
import app.pocketemu.core.rom.GameIdentity
import app.pocketemu.core.storage.SaveManager
import app.pocketemu.core.storage.SaveStateMeta
import app.pocketemu.core.storage.StorageLayout
import app.pocketemu.core.storage.StorageTree
import app.pocketemu.core.storage.readText
import app.pocketemu.core.storage.writeBytes
import app.pocketemu.core.storage.writeText
import app.pocketemu.pc.CoreLocator
import app.pocketemu.pc.Platform
import app.pocketemu.pc.libretro.CoreOptions
import app.pocketemu.pc.libretro.LibretroCore
import app.pocketemu.pc.libretro.LibretroException
import app.pocketemu.pc.libretro.Retro
import app.pocketemu.pc.libretro.VideoFrame
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Logger
import javax.imageio.ImageIO
import javax.swing.SwingUtilities

private val log = Logger.getLogger("session")

/** NDS 畫面版面（melonDS DS 的 melonds_screen_layout1） */
enum class NdsLayout(val value: String, val label: String) {
    TOP_BOTTOM("top-bottom", "上下"),
    LEFT_RIGHT("left-right", "左右"),
    HYBRID_TOP("hybrid-top", "混合（上螢幕放大）"),
    HYBRID_BOTTOM("hybrid-bottom", "混合（下螢幕放大）"),
    TOP("top", "只顯示上螢幕"),
    BOTTOM("bottom", "只顯示下螢幕"),
}

/** 3DS 畫面版面（Azahar 的 citra_layout_option） */
enum class N3dsLayout(val value: String, val label: String) {
    STANDARD("default", "上下"),
    SIDE_BY_SIDE("side_by_side", "左右"),
    LARGE_SCREEN("large_screen", "大小畫面"),
    SINGLE_SCREEN("single_screen", "單一畫面"),
}

/** 記憶體鎖定：每幀把值寫回去 */
data class MemoryLock(val offset: Int, val width: ValueWidth, val value: Long)

/**
 * 一次遊玩：在專屬的模擬執行緒上執行核心，負責存檔同步、即時存檔、金手指與記憶體鎖定。
 * UI 透過 Compose 狀態讀取，所有對核心的操作都透過 [post] / [call] 排進模擬執行緒。
 */
class GameSession(
    val romFile: File,
    val identity: GameIdentity,
    private val tree: StorageTree,
) {
    val descriptor: CoreDescriptor = CoreLocator.coreFor(identity.system)
    private val saves = SaveManager(tree)

    // ---------- UI 狀態 ----------
    var paused by mutableStateOf(false); private set
    var fastForward by mutableStateOf(false)
    var toast by mutableStateOf<String?>(null); private set
    var errorMessage by mutableStateOf<String?>(null); private set
    var fps by mutableStateOf(0.0); private set
    var ndsLayout by mutableStateOf(NdsLayout.TOP_BOTTOM); private set
    var n3dsLayout by mutableStateOf(N3dsLayout.STANDARD); private set
    var gamepadName by mutableStateOf<String?>(null); private set
    var running by mutableStateOf(false); private set
    var aspectRatio by mutableStateOf(1f); private set

    /** 最新一幀（UI 每次重繪時取用） */
    val latestFrame = AtomicReference<VideoFrame?>(null)
    @Volatile var frameSeq = 0L; private set

    // ---------- 模擬執行緒 ----------
    private val queue = LinkedBlockingQueue<() -> Unit>()
    private var thread: Thread? = null
    @Volatile private var stopRequested = false
    @Volatile private var core: LibretroCore? = null
    private var audio: AudioOutput? = null
    private val gamepad = GamepadInput()
    private var memoryPatches: List<Pair<Int, Pair<ValueWidth, Long>>> = emptyList()
    private val locks = mutableListOf<MemoryLock>()
    @Volatile var keyboardButtons = 0
    private var toastSeq = 0

    val coreVersionTag: String get() = "${descriptor.id}@${core?.coreVersion ?: "?"}"
    val memoryRegion: MemoryRegion get() = MemoryRegion.defaultsFor(identity.system).first()

    /** 啟動模擬執行緒並等待遊戲載入完成；失敗時設定 [errorMessage] */
    fun start(): Boolean {
        ndsLayout = runCatching { NdsLayout.valueOf(prefs.get("ndsLayout", NdsLayout.TOP_BOTTOM.name)) }.getOrDefault(NdsLayout.TOP_BOTTOM)
        n3dsLayout = runCatching { N3dsLayout.valueOf(prefs.get("n3dsLayout", N3dsLayout.STANDARD.name)) }.getOrDefault(N3dsLayout.STANDARD)
        val ready = CompletableFuture<Throwable?>()
        thread = Thread({ threadMain(ready) }, "PocketEmu-emulation").apply {
            priority = Thread.MAX_PRIORITY - 1
            isDaemon = true
            start()
        }
        val err = ready.get()
        if (err != null) {
            errorMessage = err.message ?: err.toString()
            thread?.join(2000)
            return false
        }
        running = true
        return true
    }

    private fun threadMain(ready: CompletableFuture<Throwable?>) {
        try {
            val lib = CoreLocator.find(descriptor)
                ?: throw LibretroException("找不到核心 ${CoreLocator.fileName(descriptor)}（請先執行 gradlew :pc:fetchCores）")
            val coreDir = Platform.coreDataDir(identity.system)
            // 3DS 內建核心：存檔目錄指到使用者資料夾的 3ds/builtin/（Azahar 會在裡面建立 Azahar/，
            // 3DS 存檔、金手指、sysdata 都在那裡），和 Android / Mac 版相同，可一起同步與備份
            val saveDir = if (identity.system == GameSystem.N3DS) {
                (tree as app.pocketemu.pc.app.FileStorageTree).file(StorageLayout.BUILTIN_3DS).also { syncBuiltin3dsCheats(File(it, "Azahar")) }
            } else File(coreDir, "saves")
            val c = LibretroCore(lib, File(coreDir, "system"), saveDir, coreOptions())
            c.dpadDrivesAnalog = identity.system == GameSystem.N3DS
            c.onVideo = { f ->
                latestFrame.set(f)
                frameSeq++
            }
            c.onMessage = { m -> show(m) }
            c.onGeometryChange = { g -> updateAspect(g.aspectRatio, g.baseWidth, g.baseHeight) }

            saves.beginSession(identity)
            c.loadGame(romFile)
            saves.readBatterySave(identity)?.let { c.writeSaveRam(it) }
            core = c
            updateAspect(c.avInfo.geometry.aspectRatio, c.avInfo.geometry.baseWidth, c.avInfo.geometry.baseHeight)
            applyCheatsNow(loadCheats())
            audio = AudioOutput(c.avInfo.sampleRate).also { a -> c.onAudio = { s, n -> if (!fastForward) a.write(s, n) } }
            log.info("開始遊戲 ${identity.storageKey}，核心 ${c.coreName}")
        } catch (t: Throwable) {
            log.warning("無法開始遊戲：$t")
            runCatching { core?.shutdown() }
            core = null
            ready.complete(t)
            return
        }
        ready.complete(null)
        loop()
    }

    private fun loop() {
        val c = core ?: return
        val frameNs = (1e9 / c.avInfo.fps).toLong()
        var deadline = System.nanoTime()
        var lastSync = System.nanoTime()
        var fpsCount = 0
        var fpsStart = System.nanoTime()
        val a = audio
        while (!stopRequested) {
            while (true) { val job = queue.poll() ?: break; runCatching(job).onFailure { log.warning("指令失敗：$it") } }
            // close() 會在這條執行緒上關閉核心；之後絕不能再呼叫它
            if (stopRequested || core !== c) break
            if (paused) {
                queue.poll(50, TimeUnit.MILLISECONDS)?.let { job -> queue.put(job) } // 交給下一輪迴圈開頭執行
                deadline = System.nanoTime()
                continue
            }

            val pad = gamepad.poll()
            if ((pad != null) != (gamepadName != null) || pad != null && gamepad.connectedName != gamepadName) {
                val n = gamepad.connectedName
                SwingUtilities.invokeLater { gamepadName = n }
            }
            c.input.buttons = keyboardButtons or (pad?.buttons ?: 0)
            c.input.analogX = pad?.analogX ?: 0
            c.input.analogY = pad?.analogY ?: 0

            c.runFrame()
            applyMemoryWrites(c)
            fpsCount++

            // 速度控制：有音訊時由 AudioOutput.write 阻塞同步；快轉或沒有音訊時以時間為準
            val ff = fastForward
            if (ff || a == null || !a.available) {
                deadline += if (ff) frameNs / 4 else frameNs
                val now = System.nanoTime()
                if (deadline - now > 0) Thread.sleep((deadline - now) / 1_000_000, ((deadline - now) % 1_000_000).toInt())
                else if (now - deadline > frameNs * 5) deadline = now
            } else {
                deadline = System.nanoTime()
            }

            val now = System.nanoTime()
            if (now - fpsStart >= 1_000_000_000L) {
                val v = fpsCount * 1e9 / (now - fpsStart)
                SwingUtilities.invokeLater { fps = v }
                fpsCount = 0; fpsStart = now
            }
            if (now - lastSync >= 30_000_000_000L) { syncSaveRam(c); lastSync = now }
        }
    }

    private fun applyMemoryWrites(c: LibretroCore) {
        if (memoryPatches.isEmpty() && locks.isEmpty()) return
        for ((off, wv) in memoryPatches) c.writeMemory(Retro.MEMORY_SYSTEM_RAM, off, encode(wv.first, wv.second))
        for (l in locks) c.writeMemory(Retro.MEMORY_SYSTEM_RAM, l.offset, encode(l.width, l.value))
    }

    private fun encode(w: ValueWidth, v: Long) = ByteArray(w.bytes) { i -> (v shr (8 * i)).toByte() }

    private fun syncSaveRam(c: LibretroCore) {
        val data = c.readSaveRam() ?: return
        runCatching { saves.writeBatterySave(identity, data) }.onFailure { log.warning("遊戲內存檔寫入失敗：$it") }
    }

    private fun updateAspect(ratio: Float, w: Int, h: Int) {
        val r = if (ratio > 0f) ratio else if (h > 0) w.toFloat() / h else 1f
        SwingUtilities.invokeLater { aspectRatio = r }
    }

    /** 排進模擬執行緒（非同步） */
    fun post(job: () -> Unit) { queue.put(job) }

    /** 排進模擬執行緒並等待結果 */
    private fun <T> call(timeoutMs: Long = 5000, job: (LibretroCore) -> T): T? {
        val f = CompletableFuture<T?>()
        queue.put { f.complete(core?.let(job)) }
        return runCatching { f.get(timeoutMs, TimeUnit.MILLISECONDS) }.getOrNull()
    }

    /** 結束：寫入遊戲內存檔與自動快照（槽 0），然後關閉核心 */
    fun close() {
        if (thread == null) return
        if (running) {
            paused = false
            val done = call(10_000) { c ->
                log.info("結束遊戲：寫入存檔")
                syncSaveRam(c)
                c.serialize()?.let { state ->
                    runCatching { saves.writeState(identity, StorageLayout.AUTO_SLOT, state, thumbnailPng(), descriptor.id, c.coreVersion) }
                        .onFailure { log.warning("自動快照失敗：$it") }
                }
                c.shutdown()
                core = null
                log.info("結束遊戲：核心已關閉")
                true
            }
            if (done != true) log.warning("結束遊戲逾時，模擬執行緒沒有回應")
        }
        stopRequested = true
        queue.put { }
        thread?.join(5000)
        thread = null
        running = false
        audio?.close()
        audio = null
        gamepad.close()
    }

    /** NDS 觸控（UI 執行緒呼叫；InputState 的欄位是 volatile） */
    fun inputPointer(x: Short, y: Short, pressed: Boolean) { core?.input?.setPointer(x, y, pressed) }

    // ---------- 選項 ----------

    private fun coreOptions(): Map<String, String> = CoreOptions.forSystem(identity.system, ndsLayout.value, n3dsLayout.value)

    /** PocketEmu 的 3ds/cheats/<TitleID>.txt → 內建 Azahar 的 cheats/（Gateway 格式，啟動時讀取） */
    private fun syncBuiltin3dsCheats(userDir: File) {
        val titleId = identity.titleId ?: return
        val path = StorageLayout.cheatFile(identity)
        if (!tree.exists(path)) return
        runCatching {
            File(userDir, "cheats").apply { mkdirs() }.resolve("$titleId.txt").writeBytes(tree.openRead(path).use { it.readBytes() })
        }
    }

    fun changeN3dsLayout(layout: N3dsLayout) {
        n3dsLayout = layout
        prefs.put("n3dsLayout", layout.name)
        post { core?.setOption("citra_layout_option", layout.value) }
    }

    fun changeNdsLayout(layout: NdsLayout) {
        ndsLayout = layout
        prefs.put("ndsLayout", layout.name)
        post { core?.setOption("melonds_screen_layout1", layout.value) }
    }

    fun togglePause() {
        paused = !paused
        if (paused) audio?.flush()
    }

    fun reset() {
        post { core?.reset() }
        show("已重新開始")
    }

    // ---------- 即時存檔 ----------

    fun saveState(slot: Int) {
        post {
            val c = core ?: return@post
            val state = c.serialize() ?: run { show("這個核心不支援即時存檔"); return@post }
            val ok = runCatching { saves.writeState(identity, slot, state, thumbnailPng(), descriptor.id, c.coreVersion) }.isSuccess
            show(if (ok) "已存到槽 $slot" else "即時存檔寫入失敗")
        }
    }

    fun loadState(slot: Int) {
        val data = saves.readState(identity, slot) ?: run { show("槽 $slot 是空的"); return }
        post {
            val ok = core?.unserialize(data) == true
            show(if (ok) "已讀取槽 $slot" else "讀取失敗（可能是不同版本核心建立的即時存檔）")
        }
    }

    fun isStateCompatible(meta: SaveStateMeta) = saves.isStateCompatible(meta, descriptor.id, core?.coreVersion ?: "")

    fun listStates(): List<SaveStateMeta> = runCatching { saves.listStates(identity) }.getOrDefault(emptyList())

    fun stateThumbnail(slot: Int): File? = runCatching {
        // LocalStorageTree 的路徑就是檔案系統路徑
        (tree as? app.pocketemu.pc.app.FileStorageTree)?.file(StorageLayout.stateThumb(identity, slot))?.takeIf { it.isFile }
    }.getOrNull()

    // ---------- 金手指 ----------

    private val cheatPath get() = StorageLayout.cheatFile(identity)

    fun loadCheats(): List<Cheat> = runCatching {
        if (!tree.exists(cheatPath)) return emptyList()
        val text = tree.readText(cheatPath)
        val list = if (identity.system == GameSystem.N3DS) GatewayFormat.parse(text) else ChtFormat.parse(text)
        // .cht 不記錄格式；記憶體搜尋產生的「U16:02001234:3E7」要認回 MEMORY_PATCH
        list.map { if (parseMemoryPatch(it.code) != null) it.copy(format = CheatFormat.MEMORY_PATCH) else it }
    }.getOrDefault(emptyList())

    fun saveCheats(cheats: List<Cheat>) {
        runCatching {
            tree.writeText(cheatPath, if (identity.system == GameSystem.N3DS) GatewayFormat.write(cheats) else ChtFormat.write(cheats))
        }.onFailure { show("金手指存檔失敗：${it.message}") }
        post { applyCheatsNow(cheats) }
    }

    private fun applyCheatsNow(cheats: List<Cheat>) {
        val c = core ?: return
        val enabled = cheats.filter { it.enabled }
        c.setCheats(enabled.filter { it.format == CheatFormat.LIBRETRO_CHT }.map { it.code.lines().filter(String::isNotBlank).joinToString("+") })
        val region = memoryRegion
        memoryPatches = enabled.filter { it.format == CheatFormat.MEMORY_PATCH }.mapNotNull { ch ->
            val (w, addr, v) = parseMemoryPatch(ch.code) ?: return@mapNotNull null
            val off = (addr - region.consoleBase).toInt()
            if (off < 0) null else off to (w to v)
        }
    }

    // ---------- 記憶體搜尋 ----------

    fun memorySnapshot(): ByteArray? = call { it.readMemory(Retro.MEMORY_SYSTEM_RAM) }

    fun poke(offset: Int, width: ValueWidth, value: Long) = post { core?.writeMemory(Retro.MEMORY_SYSTEM_RAM, offset, encode(width, value)) }

    fun setLock(lock: MemoryLock, on: Boolean) = post {
        locks.removeAll { it.offset == lock.offset }
        if (on) locks += lock
    }

    fun lockedOffsets(): Set<Int> = call { locks.map { it.offset }.toSet() } ?: emptySet()

    // ---------- 截圖 ----------

    private fun frameImage(): BufferedImage? {
        val f = latestFrame.get() ?: return null
        return BufferedImage(f.width, f.height, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, f.width, f.height, f.toRgbInts(), 0, f.width) }
    }

    /** 縮圖失敗不影響即時存檔本身 */
    private fun thumbnailPng(): ByteArray? = runCatching {
        frameImage()?.let { img -> ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray() }
    }.onFailure { log.warning("縮圖失敗：$it") }.getOrNull()

    fun screenshot() {
        val png = thumbnailPng() ?: return
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss").format(LocalDateTime.now())
        val path = "screenshots/${identity.storageKey}_$stamp.png"
        runCatching { tree.writeBytes(path, png) }
            .onSuccess { show("截圖已存到 $path") }
            .onFailure { show("截圖失敗：${it.message}") }
    }

    fun show(raw: String) {
        val message = raw.trim()
        if (message.isEmpty()) return
        SwingUtilities.invokeLater {
            val seq = ++toastSeq
            toast = message
            javax.swing.Timer(2500) { if (toastSeq == seq) toast = null }.apply { isRepeats = false; start() }
        }
    }

    companion object {
        init {
            // ImageIO 預設會在暫存資料夾建快取檔並登記 deleteOnExit，JVM 關閉中（結束掛鉤）時會丟例外
            ImageIO.setUseCache(false)
        }

        private val prefs = java.util.prefs.Preferences.userRoot().node("app/pocketemu/pc/session")

        /** 解析記憶體寫入代碼 "U16:02001234:3E7" */
        fun parseMemoryPatch(code: String): Triple<ValueWidth, Long, Long>? {
            val parts = code.trim().split(':')
            if (parts.size != 3) return null
            val w = ValueWidth.entries.firstOrNull { it.name == parts[0] } ?: return null
            val a = parts[1].toLongOrNull(16) ?: return null
            val v = parts[2].toLongOrNull(16) ?: return null
            return Triple(w, a, v)
        }
    }
}
