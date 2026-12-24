"""產生自製的 GameCube / Wii 測試程式（.dol）：用 GX 把畫面清成紅色、遞增 RAM 計數、把 1P 手把狀態寫到 RAM。
用法：python make_test_dol.py out.dol [--wii]
RAM 0x200000：計數（big-endian u32）；0x200010：手把（SI 通道 0 高 32 位元）
"""
import struct, sys

wii = '--wii' in sys.argv
code = []
def op(x): code.append(x & 0xFFFFFFFF)
def li32(r, v): op(15 << 26 | r << 21 | (v >> 16)); op(24 << 26 | r << 21 | r << 16 | (v & 0xFFFF))
def store(opc, addr, val):  # opc: 36=stw 44=sth
    li32(3, val); li32(4, addr); op(opc << 26 | 3 << 21 | 4 << 16)
def w32(a, v): store(36, a, v)
def w16(a, v): store(44, a, v)
def bp(v):  # GX FIFO：0x61 + 暫存器/數值；r5 = 0xCC008000
    op(14 << 26 | 3 << 21 | 0x61); op(38 << 26 | 3 << 21 | 5 << 16)
    li32(3, v); op(36 << 26 | 3 << 21 | 5 << 16)

if wii: op(0x7C13FAA6); op(0x7C13FBA6)  # 讀寫 HID4：只有 Wii 有，模擬器靠它判斷主機
XFB, FIFO, SIZE = 0x00300000, 0x00100000, 0x40000
# VI：NTSC 480i
for a, v in ((0x00, 0x0F060001), (0x04, 0x476901AD), (0x08, 0x02EA5140), (0x0C, 0x00030018), (0x10, 0x00020019),
             (0x14, 0x410C410C), (0x18, 0x40ED40ED), (0x1C, 0x10000000 | XFB >> 5), (0x24, 0x10000000 | (XFB + 1280) >> 5),
             (0x48, 0x28500100)):
    w32(0xCC002000 + a, v)
w16(0xCC00206C, 0)  # VI 時脈 27 MHz（交錯掃描）
# PI / CP FIFO
w16(0xCC000002, 0)
for a, v in ((0x300C, FIFO), (0x3010, FIFO + SIZE - 4), (0x3014, FIFO)): w32(0xCC000000 + a, v)
for a, v in ((0x20, FIFO), (0x24, FIFO + SIZE - 4), (0x28, SIZE - 0x4000), (0x2C, SIZE // 2), (0x30, 0), (0x34, FIFO), (0x38, FIFO)):
    w16(0xCC000000 + a, v & 0xFFFF); w16(0xCC000002 + a, v >> 16)
w16(0xCC000002, 0x11)
li32(5, 0xCC008000)
for v in (0x43000000, 0x40000017, 0x41000018, 0x53595000, 0x54000015): bp(v)
if not wii:  # SI：每個畫面自動讀取 1P 手把
    w32(0xCC006400, 0x00400300); w32(0xCC006430, 0x00F70280); w32(0xCC006438, 0x80000000)
# 堆疊框架：Dolphin 確認堆疊正常（上一層框架與返回位址有效）才會套用金手指
w32(0x80210000, 0x80210020); w32(0x80210024, 0x80004000); li32(1, 0x80210000)
li32(6, 0x80200000); li32(7, 0)
loop = len(code)
op(14 << 26 | 7 << 21 | 7 << 16 | 1); op(36 << 26 | 7 << 21 | 6 << 16)
if not wii:
    li32(4, 0xCC006404); op(32 << 26 | 3 << 21 | 4 << 16); op(36 << 26 | 3 << 21 | 6 << 16 | 0x10)
for v in (0x4F00FFFF, 0x50000000, 0x51FFFFFF, 0x49000000, 0x4A000000 | 479 << 10 | 639, 0x4B000000 | XFB >> 5,
          0x4D000000 | 40, 0x4E000100, 0x52004800, 0x45000002): bp(v)
li32(3, 0)
for _ in range(16): op(36 << 26 | 3 << 21 | 5 << 16)  # NOP，把 gather pipe 推滿
# 延遲，避免塞爆 FIFO。用 40 週期的除法，否則模擬器要跑上億次空迴圈，量到的就不是畫面速度
li32(9, 1); li32(3, 9000); op(0x7C6903A6)
for _ in range(16): op(31 << 26 | 8 << 21 | 8 << 16 | 9 << 11 | 459 << 1)
op(0x42000000 | (-64 & 0xFFFC))
op(18 << 26 | ((loop - len(code)) * 4 & 0x3FFFFFC))

while len(code) % 8: op(0x60000000)
body = struct.pack('>%dI' % len(code), *code)
h = bytearray(0x100)
struct.pack_into('>I', h, 0x00, 0x100); struct.pack_into('>I', h, 0x48, 0x80004000)
struct.pack_into('>I', h, 0x90, len(body)); struct.pack_into('>I', h, 0xE0, 0x80004000)
open(sys.argv[1], 'wb').write(h + body)
