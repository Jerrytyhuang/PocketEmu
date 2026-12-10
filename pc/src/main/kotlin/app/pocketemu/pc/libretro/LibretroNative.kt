package app.pocketemu.pc.libretro

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Pointer

/**
 * libretro 核心匯出的函式（JNA 介面對應）。
 *
 * 注意 C 的 `bool` 只有 1 byte，x86-64 回傳時只保證 AL 正確，所以回傳 bool 的函式一律宣告成 [Byte]，
 * 以 `!= 0` 判斷；參數的 bool 也用 [Byte]。`size_t` 在所有支援的平台（64-bit）都是 [Long]。
 */
@Suppress("FunctionName")
interface RetroLib : Library {
    fun retro_init()
    fun retro_deinit()
    fun retro_api_version(): Int
    fun retro_get_system_info(info: Pointer)
    fun retro_get_system_av_info(info: Pointer)
    fun retro_set_environment(cb: EnvironmentCallback)
    fun retro_set_video_refresh(cb: VideoRefreshCallback)
    fun retro_set_audio_sample(cb: AudioSampleCallback)
    fun retro_set_audio_sample_batch(cb: AudioSampleBatchCallback)
    fun retro_set_input_poll(cb: InputPollCallback)
    fun retro_set_input_state(cb: InputStateCallback)
    fun retro_set_controller_port_device(port: Int, device: Int)
    fun retro_reset()
    fun retro_run()
    fun retro_serialize_size(): Long
    fun retro_serialize(data: Pointer, size: Long): Byte
    fun retro_unserialize(data: Pointer, size: Long): Byte
    fun retro_cheat_reset()
    fun retro_cheat_set(index: Int, enabled: Byte, code: String)
    fun retro_load_game(game: Pointer?): Byte
    fun retro_unload_game()
    fun retro_get_memory_data(id: Int): Pointer?
    fun retro_get_memory_size(id: Int): Long
}

fun interface EnvironmentCallback : Callback { fun invoke(cmd: Int, data: Pointer?): Byte }
fun interface VideoRefreshCallback : Callback { fun invoke(data: Pointer?, width: Int, height: Int, pitch: Long) }
fun interface AudioSampleCallback : Callback { fun invoke(left: Short, right: Short) }
fun interface AudioSampleBatchCallback : Callback { fun invoke(data: Pointer?, frames: Long): Long }
fun interface InputPollCallback : Callback { fun invoke() }
fun interface InputStateCallback : Callback { fun invoke(port: Int, device: Int, index: Int, id: Int): Short }

/** libretro.h 的常數（只列出用到的） */
object Retro {
    const val DEVICE_JOYPAD = 1
    const val DEVICE_ANALOG = 5
    const val DEVICE_POINTER = 6

    const val DEVICE_ID_JOYPAD_MASK = 256
    const val DEVICE_INDEX_ANALOG_LEFT = 0
    const val DEVICE_ID_ANALOG_X = 0
    const val DEVICE_ID_ANALOG_Y = 1
    const val DEVICE_ID_POINTER_X = 0
    const val DEVICE_ID_POINTER_Y = 1
    const val DEVICE_ID_POINTER_PRESSED = 2
    const val DEVICE_ID_POINTER_COUNT = 3

    const val MEMORY_SAVE_RAM = 0
    const val MEMORY_SYSTEM_RAM = 2

    const val PIXEL_FORMAT_0RGB1555 = 0
    const val PIXEL_FORMAT_XRGB8888 = 1
    const val PIXEL_FORMAT_RGB565 = 2

    const val ENVIRONMENT_EXPERIMENTAL = 0x10000
    const val LANGUAGE_ENGLISH = 0
}

/** RETRO_DEVICE_ID_JOYPAD_*（SNES 配置：B 下、A 右、Y 左、X 上） */
enum class RetroButton(val id: Int, val label: String) {
    B(0, "B"), Y(1, "Y"), SELECT(2, "Select"), START(3, "Start"),
    UP(4, "上"), DOWN(5, "下"), LEFT(6, "左"), RIGHT(7, "右"),
    A(8, "A"), X(9, "X"), L(10, "L"), R(11, "R"),
    L2(12, "L2"), R2(13, "R2"), L3(14, "L3"), R3(15, "R3");

    val mask: Int get() = 1 shl id
}
