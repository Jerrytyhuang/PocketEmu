#!/usr/bin/env python3
"""產生最小的 NDS 測試 ROM（自己寫的，可自由使用），用 melonDS DS 的內建開源 BIOS + 直接開機執行。
- ARM9：不斷遞增主記憶體 0x02100000 的 32 位元計數器 → 測試記憶體搜尋（NDS 主記憶體偏移 0x100000）
- ARM7：開啟 VBlank 中斷（tools/nds/arm7.s 組譯成 arm7.bin）。melonDS 在 ARM7 VBlank IRQ 時才執行
  Action Replay 金手指，所以沒有中斷的話金手指永遠不會生效
用法：python3 make_test_nds.py out.nds
"""
import struct, sys

def crc16(data):
    crc = 0xFFFF
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc

rom = bytearray(0x20000)
rom[0x000:0x00C] = b"POCKETEMU DS"
rom[0x00C:0x010] = b"PETS"          # 遊戲代碼
rom[0x010:0x012] = b"01"
rom[0x014] = 0x00                    # 容量 128KB
# 自製軟體慣例：ARM9 緊接在 header 後（0x200），不使用 secure area（否則會被當成加密 ROM）
struct.pack_into("<IIII", rom, 0x020, 0x200, 0x02000000, 0x02000000, 0x100)   # ARM9
struct.pack_into("<IIII", rom, 0x030, 0x400, 0x02380000, 0x02380000, 0x100)   # ARM7
struct.pack_into("<II", rom, 0x080, len(rom), 0x200)
# 上畫面（主引擎）紅色、下畫面（副引擎）藍色 → 驗證雙螢幕輸出沒有切錯
setup = [
    (0x04000304, 0x8203),   # POWCNT1：開啟兩個 2D 引擎，主引擎在上
    (0x05000000, 0x001F),   # 主引擎背景色：紅
    (0x05000400, 0x7C00),   # 副引擎背景色：藍
    (0x04000000, 0x10000),  # DISPCNT：一般顯示、沒有圖層（只看到背景色）
    (0x04001000, 0x10000),
]
total = len(setup) * 3 + 5      # 指令數；常數池接在後面
arm9 = []
pool = []
def emit_ldr(reg, value):
    pos = len(arm9)
    off = (total + len(pool) - pos - 2) * 4
    pool.append(value)
    arm9.append(0xE59F0000 | reg << 12 | off)   # ldr reg, [pc, #off]
for addr, value in setup:
    emit_ldr(0, addr)
    emit_ldr(1, value)
    arm9.append(0xE5801000)                     # str r1, [r0]
emit_ldr(0, 0x02100000)
arm9 += [
    0xE3A01000,  # mov r1, #0
    0xE2811001,  # loop: add r1, r1, #1
    0xE5801000,  # str r1, [r0]
    0xEAFFFFFC,  # b loop
]
assert len(arm9) == total and (total + len(pool)) * 4 <= 0x100
arm9 += pool
for i, w in enumerate(arm9):
    struct.pack_into("<I", rom, 0x200 + 4 * i, w)
import os
arm7 = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "nds", "arm7.bin"), "rb").read()
assert len(arm7) <= 0x100
rom[0x400:0x400 + len(arm7)] = arm7
struct.pack_into("<H", rom, 0x15C, 0xCF56)  # logo CRC 欄位（固定值；本 ROM 不含 logo 圖）
struct.pack_into("<H", rom, 0x15E, crc16(rom[:0x15E]))
open(sys.argv[1], "wb").write(rom)
print("wrote", sys.argv[1], len(rom), "bytes")
