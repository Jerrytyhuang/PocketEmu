package app.pocketemu.pc.libretro

import app.pocketemu.pc.Os
import app.pocketemu.pc.Platform
import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import java.io.File
import java.util.logging.Logger

private val log = Logger.getLogger("native-guards")

/**
 * 保護 JVM 不被核心的「當機處理程式」破壞。
 *
 * JVM 會刻意觸發 SIGSEGV / SIGBUS（Windows 是存取違規）來做安全點輪詢、隱含的 null 檢查等。
 * melonDS 一建立 NDS 就會註冊自己的處理程式（給 JIT fastmem 用），而那個處理程式會讀取
 * thread_local 的 `NDS::Current`——在 JVM 自己的執行緒上它是 null，結果整個 JVM 卡死或當掉。
 *
 * - macOS / Linux：在呼叫核心前記下 JVM 的處理程式，呼叫後裝回去。
 * - Windows：在核心 DLL 的匯入表（IAT）裡，把 AddVectoredExceptionHandler 換成什麼都不做的替身。
 *
 * 代價是 melonDS 不能用 JIT（fastmem 需要那個處理程式），所以 PC 版一律用直譯器。
 */
object NativeGuards {
    private val signals = when (Platform.os) {
        Os.MAC -> listOf(10, 11) // SIGBUS、SIGSEGV
        Os.LINUX -> listOf(7, 11)
        Os.WINDOWS -> emptyList()
    }

    @Suppress("FunctionName")
    private interface LibC : Library {
        fun sigaction(sig: Int, act: Pointer?, oldact: Pointer?): Int
    }

    private val libc: LibC? by lazy {
        if (Platform.os == Os.WINDOWS) null else runCatching { Native.load("c", LibC::class.java) }.getOrNull()
    }

    /** 執行 [block]，結束後把 SIGSEGV / SIGBUS 的處理程式恢復成執行前的樣子 */
    /** 只用來驗證壓力測試能抓到問題：POCKETEMU_NO_GUARD=1 時不做任何保護 */
    private val disabled = System.getenv("POCKETEMU_NO_GUARD") == "1"

    fun <T> preservingSignalHandlers(block: () -> T): T {
        val c = libc?.takeUnless { disabled } ?: return block()
        // struct sigaction 在 macOS 是 16 bytes、Linux 是 152 bytes；用夠大的緩衝區原封不動地存回去
        val saved = signals.associateWith { sig -> Memory(512).also { it.clear(); c.sigaction(sig, null, it) } }
        try {
            return block()
        } finally {
            for ((sig, act) in saved) {
                val now = Memory(512).apply { clear() }
                c.sigaction(sig, null, now)
                if (now.getPointer(0) != act.getPointer(0)) {
                    c.sigaction(sig, act, null)
                    log.info("已恢復 JVM 的訊號處理程式（signal $sig）")
                }
            }
        }
    }

    // ---------------- Windows ----------------

    @Suppress("FunctionName")
    private interface Kernel32 : Library {
        fun GetModuleHandleW(name: WString): Pointer?
        fun GetModuleHandleA(name: String): Pointer?
        fun GetProcAddress(module: Pointer, name: String): Pointer?
        fun VirtualProtect(address: Pointer, size: Long, newProtect: Int, oldProtect: IntByReference): Int
    }

    private fun interface AddVehStub : Callback { fun invoke(first: Int, handler: Pointer?): Pointer? }
    private fun interface RemoveVehStub : Callback { fun invoke(handle: Pointer?): Int }

    /** 替身：不註冊任何處理程式，回傳一個非 null 的假 handle */
    private val addStub = AddVehStub { _, _ -> Pointer(0x1) }
    private val removeStub = RemoveVehStub { _ -> 1 }

    /**
     * 修補已載入的核心 DLL：把它匯入的 AddVectoredExceptionHandler / RemoveVectoredExceptionHandler
     * 換成替身。必須在 retro_load_game 之前呼叫。回傳修補的項目數。
     */
    fun patchWindowsExceptionHandlers(library: File): Int {
        if (Platform.os != Os.WINDOWS || disabled) return 0
        return try {
            val k32 = Native.load("kernel32", Kernel32::class.java)
            val module = k32.GetModuleHandleW(WString(library.absolutePath)) ?: k32.GetModuleHandleW(WString(library.name))
                ?: return 0.also { log.warning("找不到已載入的 ${library.name}") }
            // 已解析的匯入位址就是實際函式位址（kernel32 轉送到 ntdll 時也一樣），用它比對 IAT
            val targets = HashMap<Long, Pointer>()
            for (dll in listOf("kernel32.dll", "kernelbase.dll", "ntdll.dll")) {
                val h = k32.GetModuleHandleA(dll) ?: continue
                for ((name, stub) in listOf(
                    "AddVectoredExceptionHandler" to CallbackReference.getFunctionPointer(addStub),
                    "RtlAddVectoredExceptionHandler" to CallbackReference.getFunctionPointer(addStub),
                    "RemoveVectoredExceptionHandler" to CallbackReference.getFunctionPointer(removeStub),
                    "RtlRemoveVectoredExceptionHandler" to CallbackReference.getFunctionPointer(removeStub),
                )) {
                    k32.GetProcAddress(h, name)?.let { targets[Pointer.nativeValue(it)] = stub }
                }
            }
            var patched = 0
            forEachIatSlot(module) { slot ->
                val stub = targets[Pointer.nativeValue(slot.getPointer(0))] ?: return@forEachIatSlot
                val old = IntByReference()
                if (k32.VirtualProtect(slot, 8, 0x04 /* PAGE_READWRITE */, old) != 0) {
                    slot.setPointer(0, stub)
                    k32.VirtualProtect(slot, 8, old.value, IntByReference())
                    patched++
                }
            }
            log.info("已停用 ${library.name} 的例外處理程式註冊（修補 $patched 個匯入）")
            patched
        } catch (t: Throwable) {
            log.warning("無法修補 ${library.name}：$t")
            0
        }
    }

    /** 走訪 PE32+ 模組匯入表的每一個 IAT 位址 */
    private fun forEachIatSlot(base: Pointer, action: (Pointer) -> Unit) {
        val nt = base.getInt(0x3C).toLong()
        require(base.getInt(nt) == 0x00004550) { "不是 PE 檔" } // "PE\0\0"
        val optional = nt + 24
        require(base.getShort(optional).toInt() and 0xFFFF == 0x20B) { "不是 64-bit PE" }
        val importRva = base.getInt(optional + 120).toLong() and 0xFFFFFFFFL // DataDirectory[1]
        if (importRva == 0L) return
        var desc = importRva
        while (true) {
            val nameRva = base.getInt(desc + 12)
            val firstThunk = base.getInt(desc + 16).toLong() and 0xFFFFFFFFL
            if (nameRva == 0 && firstThunk == 0L) break
            var slot = firstThunk
            while (base.getLong(slot) != 0L) {
                action(base.share(slot))
                slot += 8
            }
            desc += 20
        }
    }
}
