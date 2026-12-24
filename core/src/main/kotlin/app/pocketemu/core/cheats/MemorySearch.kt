package app.pocketemu.core.cheats

import app.pocketemu.core.model.GameSystem
import java.util.BitSet

enum class ValueWidth(val bytes: Int) { U8(1), U16(2), U32(4) }

/** 模擬器公開的一段記憶體，以及它在主機上的實際位址（用來產生金手指碼） */
data class MemoryRegion(val name: String, val consoleBase: Long, val size: Int) {
    companion object {
        private val MEM1 = MemoryRegion("MEM1", 0x8000_0000, 0x180_0000)

        fun defaultsFor(system: GameSystem): List<MemoryRegion> = when (system) {
            GameSystem.NES -> listOf(MemoryRegion("WRAM", 0x0000, 0x800))
            GameSystem.SNES -> listOf(MemoryRegion("WRAM", 0x7E_0000, 0x20000))
            GameSystem.GB, GameSystem.GBC -> listOf(MemoryRegion("WRAM", 0xC000, 0x2000))
            GameSystem.GBA -> listOf(MemoryRegion("EWRAM", 0x0200_0000, 0x40000), MemoryRegion("IWRAM", 0x0300_0000, 0x8000))
            GameSystem.NDS -> listOf(MemoryRegion("Main RAM", 0x0200_0000, 0x40_0000))
            GameSystem.N3DS -> listOf(MemoryRegion("FCRAM (App)", 0x0800_0000, 0x0800_0000))
            GameSystem.GC -> listOf(MEM1)
            GameSystem.WII -> listOf(MEM1, MemoryRegion("MEM2", 0x9000_0000, 0x400_0000))
            GameSystem.SWITCH -> emptyList()
        }
    }
}

sealed interface SearchFilter {
    data class EqualTo(val value: Long) : SearchFilter
    data class NotEqualTo(val value: Long) : SearchFilter
    data object Increased : SearchFilter
    data object Decreased : SearchFilter
    data object Unchanged : SearchFilter
    data object Changed : SearchFilter
    data class IncreasedBy(val delta: Long) : SearchFilter
    data class DecreasedBy(val delta: Long) : SearchFilter
}

data class SearchHit(val offset: Int, val consoleAddress: Long, val value: Long)

/**
 * 記憶體搜尋（找出「生命值、金錢」的位址）。
 *
 * 用法：
 * ```
 * val s = MemorySearch(region, ValueWidth.U16)
 * s.start(core.readMemory(region))        // 第一次快照，全部位址都是候選
 * s.filter(core.readMemory(region), SearchFilter.EqualTo(100))  // 目前生命 100
 * // 受傷後
 * s.filter(core.readMemory(region), SearchFilter.Decreased)
 * s.results()  // 剩下少數位址 → 轉成金手指
 * ```
 * owned = true 表示呼叫端之後不會再修改快照，可以省下複製（Wii 的 MEM2 有 64MB）。
 * 候選以 BitSet 儲存，NDS 4MB RAM 只佔約 512KB。
 */
class MemorySearch(
    val region: MemoryRegion,
    val width: ValueWidth,
    private val littleEndian: Boolean = true,
    /** 只搜尋對齊的位址（大多遊戲的變數都對齊），可大幅減少候選數 */
    private val aligned: Boolean = true,
) {
    private var candidates = BitSet()
    private var previous: ByteArray? = null

    val candidateCount: Int get() = candidates.cardinality()
    val started: Boolean get() = previous != null

    fun start(snapshot: ByteArray, owned: Boolean = false) {
        val step = if (aligned) width.bytes else 1
        candidates = BitSet(snapshot.size)
        var i = 0
        while (i + width.bytes <= snapshot.size) { candidates.set(i); i += step }
        previous = if (owned) snapshot else snapshot.copyOf()
    }

    fun filter(snapshot: ByteArray, f: SearchFilter, owned: Boolean = false) {
        val prev = checkNotNull(previous) { "請先呼叫 start()" }
        val mask = if (width == ValueWidth.U32) 0xFFFF_FFFFL else (1L shl (width.bytes * 8)) - 1
        var i = candidates.nextSetBit(0)
        while (i >= 0) {
            if (i + width.bytes > snapshot.size) { candidates.clear(i); i = candidates.nextSetBit(i + 1); continue }
            val now = read(snapshot, i)
            val old = read(prev, i)
            val keep = when (f) {
                is SearchFilter.EqualTo -> now == (f.value and mask)
                is SearchFilter.NotEqualTo -> now != (f.value and mask)
                SearchFilter.Increased -> now > old
                SearchFilter.Decreased -> now < old
                SearchFilter.Unchanged -> now == old
                SearchFilter.Changed -> now != old
                is SearchFilter.IncreasedBy -> now - old == f.delta
                is SearchFilter.DecreasedBy -> old - now == f.delta
            }
            if (!keep) candidates.clear(i)
            i = candidates.nextSetBit(i + 1)
        }
        previous = if (owned) snapshot else snapshot.copyOf()
    }

    fun results(limit: Int = 200): List<SearchHit> {
        val snap = previous ?: return emptyList()
        val out = ArrayList<SearchHit>()
        var i = candidates.nextSetBit(0)
        while (i >= 0 && out.size < limit) {
            val v = read(snap, i)
            out += SearchHit(i, region.consoleBase + i, v)
            i = candidates.nextSetBit(i + 1)
        }
        return out
    }

    private fun read(b: ByteArray, off: Int): Long {
        var v = 0L
        for (k in 0 until width.bytes) {
            val byte = (b[off + k].toLong() and 0xFF)
            v = if (littleEndian) v or (byte shl (8 * k)) else (v shl 8) or byte
        }
        return v
    }
}

/** 由搜尋結果產生「持續寫入」金手指碼 */
object CheatCodeEncoder {

    /** 前端通用的直接寫入格式，由我們自己每幀寫回記憶體（所有主機都可用） */
    fun memoryPatch(desc: String, hit: SearchHit, width: ValueWidth, value: Long): Cheat =
        Cheat(desc, "%s:%08X:%X".format(width.name, hit.consoleAddress, value), enabled = true, format = CheatFormat.MEMORY_PATCH)

    /**
     * 原生格式（可分享給其他模擬器）：
     *  - GB/GBC：GameShark `01VVLLHH`（位址小端）
     *  - NDS：Action Replay DS `0XXXXXXX`(32) / `1XXXXXXX`(16) / `2XXXXXXX`(8)
     *  - 3DS：Gateway，代碼類型與 ARDS 相同；位址為 28 bits
     *  - FC：FCEUmm 原始格式 `AAAA:VV`；SFC：bsnes 原始格式 `AAAAAA:VV`（多 byte 拆成多行）
     *  - GBA：Code Breaker `3AAAAAAA 00VV`(8) / `8AAAAAAA VVVV`(16)
     */
    fun native(system: GameSystem, desc: String, address: Long, width: ValueWidth, value: Long): Cheat? = when (system) {
        GameSystem.NES -> Cheat(desc, rawBytes("%04X", address and 0xFFFF, width, value), true, CheatFormat.LIBRETRO_CHT)
        GameSystem.SNES -> Cheat(desc, rawBytes("%06X", address and 0xFF_FFFF, width, value), true, CheatFormat.LIBRETRO_CHT)
        GameSystem.GC, GameSystem.WII -> {
            // Action Replay 只能直接寫 MEM1；位址 25 bits，寬度放在 bit 25-26
            if (address !in 0x8000_0000..0x817F_FFFF) null else {
                val size = when (width) { ValueWidth.U8 -> 0L; ValueWidth.U16 -> 1L; ValueWidth.U32 -> 2L }
                val mask = (1L shl (width.bytes * 8)) - 1
                Cheat(desc, "%08X %08X".format((size shl 25) or (address and 0x1FF_FFFF), value and mask), true, CheatFormat.ACTION_REPLAY)
            }
        }
        GameSystem.SWITCH -> null
        GameSystem.GB, GameSystem.GBC -> {
            if (width != ValueWidth.U8) null
            else Cheat(desc, "01%02X%02X%02X".format(value and 0xFF, address and 0xFF, (address shr 8) and 0xFF), true, CheatFormat.LIBRETRO_CHT)
        }
        GameSystem.GBA -> {
            val a = address and 0x0FFF_FFFF
            when (width) {
                ValueWidth.U8 -> Cheat(desc, "3%07X %04X".format(a, value and 0xFF), true, CheatFormat.LIBRETRO_CHT)
                ValueWidth.U16 -> Cheat(desc, "8%07X %04X".format(a, value and 0xFFFF), true, CheatFormat.LIBRETRO_CHT)
                ValueWidth.U32 -> Cheat(
                    desc,
                    "8%07X %04X\n8%07X %04X".format(a, value and 0xFFFF, a + 2, (value shr 16) and 0xFFFF),
                    true, CheatFormat.LIBRETRO_CHT,
                )
            }
        }
        GameSystem.NDS, GameSystem.N3DS -> {
            val type = when (width) { ValueWidth.U32 -> 0; ValueWidth.U16 -> 1; ValueWidth.U8 -> 2 }
            val line = "%X%07X %08X".format(type, address and 0x0FFF_FFFF, value and 0xFFFF_FFFFL)
            Cheat(desc, line, true, if (system == GameSystem.N3DS) CheatFormat.GATEWAY_AR else CheatFormat.LIBRETRO_CHT)
        }
    }

    private fun rawBytes(addressFormat: String, address: Long, width: ValueWidth, value: Long): String =
        (0 until width.bytes).joinToString("\n") { i ->
            addressFormat.format(address + i) + ":%02X".format((value ushr (8 * i)) and 0xFF)
        }
}
