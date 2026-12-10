package app.pocketemu.pc.libretro

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.File
import java.util.logging.Logger

private val log = Logger.getLogger("libretro")

class LibretroException(message: String) : Exception(message)

/** 核心輸出的一幀，已整理成緊密排列的列（rowBytes = width × bytesPerPixel） */
class VideoFrame(val width: Int, val height: Int, val format: Format, val bytes: ByteArray) {
    /** RGB565 與 BGRA8888 都是 little-endian，可以直接交給 Skia（RGB_565 / BGRA_8888） */
    enum class Format(val bytesPerPixel: Int) { RGB565(2), BGRA8888(4) }

    val rowBytes: Int get() = width * format.bytesPerPixel

    /** 轉成 0xRRGGBB 的 IntArray（存 PNG 用） */
    fun toRgbInts(): IntArray {
        val out = IntArray(width * height)
        when (format) {
            Format.BGRA8888 -> for (i in out.indices) {
                val o = i * 4
                out[i] = (bytes[o].toInt() and 0xFF) or ((bytes[o + 1].toInt() and 0xFF) shl 8) or ((bytes[o + 2].toInt() and 0xFF) shl 16)
            }
            Format.RGB565 -> for (i in out.indices) {
                val p = (bytes[i * 2].toInt() and 0xFF) or ((bytes[i * 2 + 1].toInt() and 0xFF) shl 8)
                val r = (p shr 11) and 0x1F; val g = (p shr 5) and 0x3F; val b = p and 0x1F
                out[i] = ((r shl 3 or (r shr 2)) shl 16) or ((g shl 2 or (g shr 4)) shl 8) or (b shl 3 or (b shr 2))
            }
        }
        return out
    }
}

data class Geometry(val baseWidth: Int, val baseHeight: Int, val maxWidth: Int, val maxHeight: Int, val aspectRatio: Float)
data class AvInfo(val geometry: Geometry, val fps: Double, val sampleRate: Double)

/** 前端寫入、模擬執行緒讀取的輸入狀態 */
class InputState {
    @Volatile var buttons: Int = 0
    @Volatile var pointerX: Short = 0
    @Volatile var pointerY: Short = 0
    @Volatile var pointerPressed: Boolean = false
    @Volatile var analogX: Short = 0
    @Volatile var analogY: Short = 0

    @Synchronized fun set(button: RetroButton, pressed: Boolean) {
        buttons = if (pressed) buttons or button.mask else buttons and button.mask.inv()
    }

    fun setPointer(x: Short, y: Short, pressed: Boolean) { pointerX = x; pointerY = y; pointerPressed = pressed }

    @Synchronized fun releaseAll() { buttons = 0; pointerPressed = false; analogX = 0; analogY = 0 }
}

/**
 * 以 JNA 載入的 libretro 核心。所有方法都必須在同一條模擬執行緒上呼叫。
 * libretro 同一時間只能有一個核心在執行（與 RetroArch 相同）。
 */
class LibretroCore(
    val library: File,
    systemDirectory: File,
    saveDirectory: File,
    options: Map<String, String>,
) {
    private val lib: RetroLib = try {
        Native.load(library.absolutePath, RetroLib::class.java)
    } catch (e: UnsatisfiedLinkError) {
        throw LibretroException("無法載入核心 ${library.name}：${e.message}")
    }

    val coreName: String
    val coreVersion: String
    val needFullPath: Boolean
    var avInfo = AvInfo(Geometry(0, 0, 0, 0, 0f), 60.0, 44100.0); private set

    private var pixelFormat = Retro.PIXEL_FORMAT_0RGB1555
    private var initialized = false
    private var gameLoaded = false

    private val optionDefaults = HashMap<String, String>()
    private val optionValues = HashMap(options)
    private val optionStrings = HashMap<String, Memory>()
    private var optionsDirty = false

    private val systemDir = cString(systemDirectory.apply { mkdirs() }.absolutePath)
    private val saveDir = cString(saveDirectory.apply { mkdirs() }.absolutePath)
    private var gameInfo: Memory? = null
    private var gamePath: Memory? = null
    private var gameData: Memory? = null

    val input = InputState()
    /** 沒有類比輸入時由十字鍵產生左類比（3DS 的 circle pad，鍵盤玩家用） */
    @Volatile var dpadDrivesAnalog = false
    /** 每幀影像（模擬執行緒） */
    var onVideo: ((VideoFrame) -> Unit)? = null
    /** 交錯的 16-bit 立體聲樣本與 frame 數（模擬執行緒） */
    var onAudio: ((ShortArray, Int) -> Unit)? = null
    var onGeometryChange: ((Geometry) -> Unit)? = null
    var onMessage: ((String) -> Unit)? = null

    private var lastFrame: VideoFrame? = null
    private var audioScratch = ShortArray(4096)

    // 回呼物件必須保持強參照，否則被 GC 後核心會呼叫到已釋放的 stub
    private val envCb = EnvironmentCallback { cmd, data -> if (environment(cmd, data)) 1 else 0 }
    private val videoCb = VideoRefreshCallback { data, w, h, pitch -> video(data, w, h, pitch) }
    private val sampleCb = AudioSampleCallback { l, r ->
        val s = shortArrayOf(l, r)
        onAudio?.invoke(s, 1)
    }
    private val batchCb = AudioSampleBatchCallback { data, frames -> audioBatch(data, frames) }
    private val pollCb = InputPollCallback { }
    private val stateCb = InputStateCallback { port, device, index, id -> inputState(port, device, index, id) }

    /**
     * 只有 melonDS 需要 NativeGuards。Azahar 的 dynarmic 也有 fastmem 處理程式，但它會把不屬於自己的錯誤
     * 正確轉交給 JVM，而且它的 JIT 需要那個處理程式，所以不能停用。
     */
    private val guarded = library.name.startsWith("melondsds")

    private fun <T> guard(block: () -> T): T = if (guarded) NativeGuards.preservingSignalHandlers(block) else block()

    init {
        // Windows：必須在 retro_load_game 之前修補，見 NativeGuards
        if (guarded) NativeGuards.patchWindowsExceptionHandlers(library)
        val info = Memory(64).apply { clear() }
        lib.retro_get_system_info(info)
        coreName = info.getPointer(0)?.getString(0) ?: library.name
        coreVersion = info.getPointer(8)?.getString(0) ?: "?"
        needFullPath = info.getByte(24).toInt() != 0
        synchronized(keepAlive) { keepAlive.addAll(listOf(envCb, videoCb, sampleCb, batchCb, pollCb, stateCb)) }
    }

    // ---------- 生命週期 ----------

    fun loadGame(rom: File) {
        lib.retro_set_environment(envCb)
        guard { lib.retro_init() }
        initialized = true
        lib.retro_set_video_refresh(videoCb)
        lib.retro_set_audio_sample(sampleCb)
        lib.retro_set_audio_sample_batch(batchCb)
        lib.retro_set_input_poll(pollCb)
        lib.retro_set_input_state(stateCb)

        val path = cString(rom.absolutePath).also { gamePath = it }
        val gi = Memory(32).apply { clear() }
        gi.setPointer(0, path)
        if (!needFullPath) {
            val bytes = rom.readBytes()
            val data = Memory(bytes.size.toLong().coerceAtLeast(1)).apply { write(0, bytes, 0, bytes.size) }
            gameData = data
            gi.setPointer(8, data)
            gi.setLong(16, bytes.size.toLong())
        }
        gameInfo = gi
        if (guard { lib.retro_load_game(gi) }.toInt() == 0) throw LibretroException("核心無法載入這個遊戲（ROM 可能損壞或不支援）")
        gameLoaded = true

        val av = Memory(64).apply { clear() }
        lib.retro_get_system_av_info(av)
        avInfo = AvInfo(readGeometry(av, 0), av.getDouble(24), av.getDouble(32))
        lib.retro_set_controller_port_device(0, Retro.DEVICE_JOYPAD)
        log.info("核心 $coreName $coreVersion 已載入：${avInfo.geometry.baseWidth}x${avInfo.geometry.baseHeight} @ ${avInfo.fps} fps，音訊 ${avInfo.sampleRate} Hz")
    }

    fun shutdown() {
        if (gameLoaded) { lib.retro_unload_game(); gameLoaded = false }
        if (initialized) { lib.retro_deinit(); initialized = false }
        gameData = null
    }

    fun runFrame() = lib.retro_run()
    fun reset() = guard { lib.retro_reset() }

    // ---------- 記憶體、存檔 ----------

    fun readMemory(id: Int): ByteArray? {
        val size = lib.retro_get_memory_size(id)
        if (size <= 0) return null
        val p = lib.retro_get_memory_data(id) ?: return null
        return p.getByteArray(0, size.toInt())
    }

    fun writeMemory(id: Int, offset: Int, data: ByteArray) {
        val size = lib.retro_get_memory_size(id)
        val p = lib.retro_get_memory_data(id) ?: return
        val n = minOf(data.size.toLong(), size - offset).toInt()
        if (n > 0 && offset >= 0) p.write(offset.toLong(), data, 0, n)
    }

    fun memorySize(id: Int): Int = lib.retro_get_memory_size(id).toInt()

    fun readSaveRam() = readMemory(Retro.MEMORY_SAVE_RAM)
    fun writeSaveRam(data: ByteArray) = writeMemory(Retro.MEMORY_SAVE_RAM, 0, data)

    fun serialize(): ByteArray? {
        val size = lib.retro_serialize_size()
        if (size <= 0) return null
        val buf = Memory(size)
        return if (lib.retro_serialize(buf, size).toInt() != 0) buf.getByteArray(0, size.toInt()) else null
    }

    fun unserialize(data: ByteArray): Boolean {
        if (data.isEmpty()) return false
        val buf = Memory(data.size.toLong()).apply { write(0, data, 0, data.size) }
        return lib.retro_unserialize(buf, data.size.toLong()).toInt() != 0
    }

    fun setCheats(codes: List<String>) {
        lib.retro_cheat_reset()
        codes.forEachIndexed { i, c -> lib.retro_cheat_set(i, 1, c) }
    }

    // ---------- 核心選項 ----------

    fun setOption(key: String, value: String) {
        optionValues[key] = value
        optionsDirty = true
    }

    val declaredOptions: Map<String, String> get() = optionDefaults

    private fun optionValue(key: String): Memory? {
        val v = optionValues[key] ?: optionDefaults[key] ?: return null
        optionStrings[key]?.let { if (it.getString(0) == v) return it }
        return cString(v).also { optionStrings[key] = it }
    }

    // ---------- 環境回呼 ----------

    private fun environment(rawCmd: Int, data: Pointer?): Boolean {
        val cmd = rawCmd and Retro.ENVIRONMENT_EXPERIMENTAL.inv()
        when (cmd) {
            1 -> return false // SET_ROTATION
            2 -> { data?.setByte(0, 0); return true } // GET_OVERSCAN
            3 -> { data?.setByte(0, 1); return true } // GET_CAN_DUPE
            6, 60 -> { // SET_MESSAGE / SET_MESSAGE_EXT（msg 都在 offset 0）
                data?.getPointer(0)?.getString(0)?.let { onMessage?.invoke(it) }
                return true
            }
            8 -> return true // SET_PERFORMANCE_LEVEL
            9 -> { data?.setPointer(0, systemDir); return true } // GET_SYSTEM_DIRECTORY
            10 -> { // SET_PIXEL_FORMAT
                val f = data?.getInt(0) ?: return false
                if (f !in 0..2) return false
                pixelFormat = f
                return true
            }
            11, 35, 44, 66 -> return true // INPUT_DESCRIPTORS / CONTROLLER_INFO / SUPPORT_ACHIEVEMENTS / CONTENT_INFO_OVERRIDE
            13 -> { log.warning("核心要求硬體渲染，已拒絕（改用軟體渲染）"); return false } // SET_HW_RENDER
            15 -> { // GET_VARIABLE
                val v = data ?: return false
                val key = v.getPointer(0)?.getString(0) ?: return false
                val value = optionValue(key)
                v.setPointer(8, value)
                return value != null
            }
            16 -> { // SET_VARIABLES："描述; 預設|其他"
                var p = data ?: return false
                var i = 0L
                while (true) {
                    val key = p.getPointer(i)?.getString(0) ?: break
                    val desc = p.getPointer(i + 8)?.getString(0)
                    desc?.substringAfter(';', "")?.trim()?.split('|')?.firstOrNull()?.let { optionDefaults[key] = it }
                    i += 16
                }
                return true
            }
            17 -> { data?.setByte(0, if (optionsDirty) 1 else 0); optionsDirty = false; return true } // GET_VARIABLE_UPDATE
            27 -> return false // GET_LOG_INTERFACE：JNA 無法實作變長參數回呼，核心會改用 stderr
            31 -> { data?.setPointer(0, saveDir); return true } // GET_SAVE_DIRECTORY
            32 -> { // SET_SYSTEM_AV_INFO
                val p = data ?: return false
                avInfo = AvInfo(readGeometry(p, 0), p.getDouble(24), p.getDouble(32))
                onGeometryChange?.invoke(avInfo.geometry)
                return true
            }
            36 -> return true // SET_MEMORY_MAPS
            37 -> { // SET_GEOMETRY
                val g = readGeometry(data ?: return false, 0)
                avInfo = avInfo.copy(geometry = g)
                onGeometryChange?.invoke(g)
                return true
            }
            39 -> { data?.setInt(0, Retro.LANGUAGE_ENGLISH); return true } // GET_LANGUAGE
            47 -> { data?.setInt(0, 3); return true } // GET_AUDIO_VIDEO_ENABLE
            51 -> return true // GET_INPUT_BITMASKS
            52 -> { data?.setInt(0, 2); return true } // GET_CORE_OPTIONS_VERSION
            53 -> { data?.let { registerOptions(it, V1_SIZE, V1_VALUES, V1_DEFAULT) }; return true } // SET_CORE_OPTIONS
            54 -> { data?.getPointer(0)?.let { registerOptions(it, V1_SIZE, V1_VALUES, V1_DEFAULT) }; return true } // _INTL
            55, 69 -> return true // SET_CORE_OPTIONS_DISPLAY / UPDATE_DISPLAY_CALLBACK
            57 -> { data?.setInt(0, 1); return true } // GET_MESSAGE_INTERFACE_VERSION
            59 -> { data?.setInt(0, 1); return true } // GET_INPUT_MAX_USERS
            67 -> { data?.getPointer(8)?.let { registerOptions(it, V2_SIZE, V2_VALUES, V2_DEFAULT) }; return true } // V2
            68 -> { data?.getPointer(0)?.getPointer(8)?.let { registerOptions(it, V2_SIZE, V2_VALUES, V2_DEFAULT) }; return true } // V2_INTL
            70 -> { // SET_VARIABLE（核心主動修改）
                val p = data ?: return false
                val k = p.getPointer(0)?.getString(0); val v = p.getPointer(8)?.getString(0)
                if (k != null && v != null) optionValues[k] = v
                return true
            }
            else -> return false
        }
    }

    /** 走訪 retro_core_option(_v2)_definition 陣列（以 key == NULL 結尾），記下每個選項的預設值 */
    private fun registerOptions(defs: Pointer, stride: Long, valuesOffset: Long, defaultOffset: Long) {
        var off = 0L
        while (true) {
            val key = defs.getPointer(off)?.getString(0) ?: break
            val def = defs.getPointer(off + defaultOffset)?.getString(0)
                ?: defs.getPointer(off + valuesOffset)?.getString(0)
            if (def != null) optionDefaults[key] = def
            off += stride
        }
    }

    private fun readGeometry(p: Pointer, o: Long) =
        Geometry(p.getInt(o), p.getInt(o + 4), p.getInt(o + 8), p.getInt(o + 12), p.getFloat(o + 16))

    // ---------- 影像 / 音訊 / 輸入 ----------

    private fun video(data: Pointer?, w: Int, h: Int, pitch: Long) {
        if (data == null || Pointer.nativeValue(data) == -1L) { // NULL = 重複上一幀
            lastFrame?.let { onVideo?.invoke(it) }
            return
        }
        val frame = when (pixelFormat) {
            Retro.PIXEL_FORMAT_XRGB8888 -> {
                val out = ByteArray(w * h * 4)
                for (y in 0 until h) data.read(y * pitch, out, y * w * 4, w * 4)
                VideoFrame(w, h, VideoFrame.Format.BGRA8888, out)
            }
            Retro.PIXEL_FORMAT_RGB565 -> {
                val out = ByteArray(w * h * 2)
                for (y in 0 until h) data.read(y * pitch, out, y * w * 2, w * 2)
                VideoFrame(w, h, VideoFrame.Format.RGB565, out)
            }
            else -> { // 0RGB1555 → RGB565
                val row = ShortArray(w)
                val out = ByteArray(w * h * 2)
                for (y in 0 until h) {
                    data.read(y * pitch, row, 0, w)
                    for (x in 0 until w) {
                        val p = row[x].toInt()
                        val r = (p shr 10) and 0x1F; val g = (p shr 5) and 0x1F; val b = p and 0x1F
                        val v = (r shl 11) or ((g shl 1 or (g shr 4)) shl 5) or b
                        val o = (y * w + x) * 2
                        out[o] = v.toByte(); out[o + 1] = (v shr 8).toByte()
                    }
                }
                VideoFrame(w, h, VideoFrame.Format.RGB565, out)
            }
        }
        lastFrame = frame
        onVideo?.invoke(frame)
    }

    private fun audioBatch(data: Pointer?, frames: Long): Long {
        if (data != null && frames > 0) {
            val n = (frames * 2).toInt()
            if (audioScratch.size < n) audioScratch = ShortArray(n)
            data.read(0, audioScratch, 0, n)
            onAudio?.invoke(audioScratch, frames.toInt())
        }
        return frames
    }

    private fun inputState(port: Int, device: Int, index: Int, id: Int): Short {
        if (port != 0) return 0
        return when (device) {
            Retro.DEVICE_JOYPAD -> {
                val b = input.buttons
                if (id == Retro.DEVICE_ID_JOYPAD_MASK) b.toShort() else ((b shr id) and 1).toShort()
            }
            Retro.DEVICE_ANALOG -> if (index != Retro.DEVICE_INDEX_ANALOG_LEFT) 0 else {
                var ax = input.analogX; var ay = input.analogY
                if (dpadDrivesAnalog && ax.toInt() == 0 && ay.toInt() == 0) {
                    val b = input.buttons
                    fun on(btn: RetroButton) = b and btn.mask != 0
                    ax = if (on(RetroButton.LEFT)) -32767 else if (on(RetroButton.RIGHT)) 32767 else 0
                    ay = if (on(RetroButton.UP)) -32767 else if (on(RetroButton.DOWN)) 32767 else 0
                }
                if (id == Retro.DEVICE_ID_ANALOG_X) ax else ay
            }
            Retro.DEVICE_POINTER -> when (id) {
                Retro.DEVICE_ID_POINTER_X -> input.pointerX
                Retro.DEVICE_ID_POINTER_Y -> input.pointerY
                Retro.DEVICE_ID_POINTER_PRESSED, Retro.DEVICE_ID_POINTER_COUNT -> if (input.pointerPressed) 1 else 0
                else -> 0
            }
            else -> 0
        }
    }

    companion object {
        /** retro_core_option_definition：key, desc, info, values[128]{value,label}, default_value */
        private const val V1_VALUES = 24L
        private const val V1_DEFAULT = 24L + 128 * 16
        private const val V1_SIZE = V1_DEFAULT + 8
        /** retro_core_option_v2_definition：key, desc, desc_categorized, info, info_categorized, category_key, values[128], default_value */
        private const val V2_VALUES = 48L
        private const val V2_DEFAULT = 48L + 128 * 16
        private const val V2_SIZE = V2_DEFAULT + 8

        /** 核心可能在程式結束前一直保留回呼指標，所以回呼物件永遠不釋放 */
        private val keepAlive = mutableListOf<Any>()

        private fun cString(s: String): Memory {
            val b = s.toByteArray(Charsets.UTF_8)
            return Memory(b.size + 1L).apply { write(0, b, 0, b.size); setByte(b.size.toLong(), 0) }
        }
    }
}
