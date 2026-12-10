package app.pocketemu.pc

import app.pocketemu.core.rom.FileRomSource
import app.pocketemu.core.rom.GameIdentifier
import app.pocketemu.pc.libretro.CoreOptions
import app.pocketemu.pc.libretro.LibretroCore
import app.pocketemu.pc.libretro.Retro
import java.io.File
import java.nio.file.Files

/**
 * 無畫面的自我測試：`PocketEmu --smoke <ROM> [幀數]`
 * 辨識 ROM → 載入核心 → 跑 N 幀 → 檢查影像、音訊、即時存檔來回。
 */
object SmokeTest {
    fun run(args: List<String>): Int {
        val path = args.firstOrNull() ?: run { println("用法：PocketEmu --smoke <ROM> [幀數]"); return 2 }
        val frames = args.getOrNull(1)?.toIntOrNull() ?: 300
        val rom = File(path)
        val id = FileRomSource(rom).use { GameIdentifier.identify(it) } ?: run { println("✘ 無法辨識 ROM"); return 1 }
        println("遊戲：${id.system.displayName}「${id.internalTitle}」key=${id.storageKey} header=${id.headerValid}")
        val desc = if (id.system == app.pocketemu.core.model.GameSystem.N3DS) CoreLocator.AZAHAR_BUILTIN else CoreLocator.coreFor(id.system)
        val lib = CoreLocator.find(desc) ?: run {
            println("✘ 找不到核心 ${CoreLocator.fileName(desc) ?: desc.displayName}（搜尋：${CoreLocator.searchDirs().joinToString()}）")
            return 1
        }
        val tmp = Files.createTempDirectory("pocketemu-smoke").toFile()
        try {
            val core = LibretroCore(lib, File(tmp, "system"), File(tmp, "saves"), CoreOptions.forSystem(id.system))
            var videoFrames = 0; var samples = 0L; var w = 0; var h = 0; var nonBlack = 0
            core.onVideo = { f ->
                videoFrames++; w = f.width; h = f.height
                nonBlack = f.toRgbInts().count { it and 0xFFFFFF != 0 }
            }
            core.onAudio = { _, n -> samples += n }
            core.loadGame(rom)
            // 其他 JVM 執行緒持續觸發安全點與 null 檢查（JVM 用 SIGSEGV / 存取違規實作），
            // 如果核心的當機處理程式攔走這些訊號，JVM 會卡死，測試就會逾時失敗
            val stressRunning = java.util.concurrent.atomic.AtomicBoolean(true)
            val stressOpsCounter = java.util.concurrent.atomic.AtomicLong()
            val stress = Thread {
                var sink: Any? = null
                while (stressRunning.get()) {
                    sink = ByteArray(4096)
                    val n = stressOpsCounter.incrementAndGet()
                    try { (if (n % 3 == 0L) null else sink as ByteArray?)!!.size } catch (_: NullPointerException) {}
                }
            }.apply { isDaemon = true; start() }
            val t0 = System.nanoTime()
            repeat(frames) { i ->
                core.runFrame()
                if (i % 30 == 0) System.gc()
            }
            stressRunning.set(false)
            stress.join(2000)
            println("壓力測試：背景執行緒 ${stressOpsCounter.get()} 次配置")
            val elapsed = (System.nanoTime() - t0) / 1e9
            println("核心：${core.coreName} ${core.coreVersion}")
            println("影像：$videoFrames 幀，${w}×$h，非黑像素 $nonBlack")
            println("音訊：$samples frames @ ${core.avInfo.sampleRate.toInt()} Hz")
            println("速度：%.1f× 實機（%.2f 秒）".format(frames / core.avInfo.fps / elapsed, elapsed))
            // 3DS 自製軟體不一定有聲音
            var ok = videoFrames == frames && (samples > 0 || id.system == app.pocketemu.core.model.GameSystem.N3DS)
            val state = core.serialize()
            if (state != null) {
                core.runFrame()
                val restored = core.unserialize(state)
                println("即時存檔：${state.size} bytes，讀回${if (restored) "成功" else "失敗"}")
                ok = ok && restored
            } else println("即時存檔：不支援")
            println("SRAM：${core.readSaveRam()?.size ?: 0} bytes，系統記憶體：${core.memorySize(Retro.MEMORY_SYSTEM_RAM)} bytes")
            core.shutdown()
            println(if (ok) "✔ 通過" else "✘ 失敗")
            return if (ok) 0 else 1
        } catch (e: Exception) {
            println("✘ ${e.message}")
            return 1
        } finally {
            tmp.deleteRecursively()
        }
    }
}
