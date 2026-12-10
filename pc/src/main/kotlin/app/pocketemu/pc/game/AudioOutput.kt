package app.pocketemu.pc.game

import java.util.logging.Logger
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

private val log = Logger.getLogger("audio")

/**
 * 以 javax.sound 輸出 48 kHz 16-bit 立體聲。核心的取樣率（mGBA 131072 Hz、melonDS 約 32768 Hz）
 * 由線性內插轉成 48 kHz，因為 Windows 的音效驅動不一定接受非標準取樣率。
 *
 * [write] 在緩衝區滿時會阻塞，模擬執行緒就靠它來同步速度（音訊驅動）。
 */
class AudioOutput(private val inputRate: Double, latencyMs: Int = 64) {
    private val outRate = 48_000
    private val line: SourceDataLine?
    private val step = inputRate / outRate
    private var pos = 0.0
    private var prevL = 0
    private var prevR = 0
    private var out = ByteArray(8192)
    @Volatile var volume = 1.0f
    @Volatile var muted = false

    init {
        line = try {
            val fmt = AudioFormat(outRate.toFloat(), 16, 2, true, false)
            val bytes = outRate * 4 * latencyMs / 1000
            AudioSystem.getSourceDataLine(fmt).apply {
                open(fmt, bytes)
                start()
            }
        } catch (e: Exception) {
            log.warning("無法開啟音訊輸出：${e.message}")
            null
        }
    }

    val available: Boolean get() = line != null

    /** 緩衝區內還沒播放的時間（秒） */
    val bufferedSeconds: Double
        get() = line?.let { (it.bufferSize - it.available()) / 4.0 / outRate } ?: 0.0

    /** [samples] 為交錯的 L/R，共 [frames] 組。阻塞直到寫入完成。 */
    fun write(samples: ShortArray, frames: Int) {
        val l = line ?: return
        val maxOut = (frames / step).toInt() + 2
        if (out.size < maxOut * 4) out = ByteArray(maxOut * 4)
        val gain = if (muted) 0f else volume
        var n = 0
        // pos 是相對於本批第一個樣本的位置；-1 代表上一批的最後一個樣本（prevL/prevR）
        while (pos < frames - 1) {
            val i = kotlin.math.floor(pos).toInt()
            val frac = pos - i
            val l0 = if (i < 0) prevL else samples[i * 2].toInt()
            val r0 = if (i < 0) prevR else samples[i * 2 + 1].toInt()
            val l1 = samples[(i + 1) * 2].toInt()
            val r1 = samples[(i + 1) * 2 + 1].toInt()
            val lv = ((l0 + (l1 - l0) * frac) * gain).toInt().coerceIn(-32768, 32767)
            val rv = ((r0 + (r1 - r0) * frac) * gain).toInt().coerceIn(-32768, 32767)
            val o = n * 4
            out[o] = lv.toByte(); out[o + 1] = (lv shr 8).toByte()
            out[o + 2] = rv.toByte(); out[o + 3] = (rv shr 8).toByte()
            n++
            pos += step
        }
        pos -= frames
        if (frames > 0) { prevL = samples[(frames - 1) * 2].toInt(); prevR = samples[(frames - 1) * 2 + 1].toInt() }
        if (n > 0) l.write(out, 0, n * 4)
    }

    fun flush() { line?.flush() }

    fun close() {
        line?.runCatching { stop(); close() }
    }
}
