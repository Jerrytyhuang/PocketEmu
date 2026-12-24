"""產生自製的 Switch 測試程式（.nro）：每 0.2 秒用 svcOutputDebugString 印一行文字。不需要金鑰。
用法：python make_test_nro.py out.nro"""
import struct, sys
MSG = b'POCKETEMU-NRO-ALIVE'
code = [
    0x14000000 | (0x80 // 4),            # b 0x80（跳過檔頭）
]
text = bytearray(0x1000); ro = bytearray(0x1000); data = bytearray(0x1000)
struct.pack_into('<II', text, 0, code[0], 0x1000)   # 分支、MOD0 位移
struct.pack_into('<4sIII', text, 0x10, b'NRO0', 0, 0x3000, 0)
struct.pack_into('<IIIIIIII', text, 0x20, 0, 0x1000, 0x1000, 0x1000, 0x2000, 0x1000, 0, 0)
text[0x40:0x60] = b'PocketEmuTest'.ljust(0x20, b'\0')
prog = [
    0x10000000 | (((0x1100 - 0x80) & 3) << 29) | (((0x1100 - 0x80) >> 2) << 5),  # adr x0, msg
    0xD2800001 | len(MSG) << 5,          # mov x1, #len
    0xD4000001 | 0x27 << 5,              # svc OutputDebugString
    0xD2800000 | (200000000 & 0xFFFF) << 5,          # mov x0, #lo
    0xF2A00000 | (200000000 >> 16) << 5,             # movk x0, #hi, lsl 16
    0xD4000001 | 0x0B << 5,              # svc SleepThread
    0x14000000 | ((-6) & 0x3FFFFFF),     # b 回到開頭
]
struct.pack_into('<%dI' % len(prog), text, 0x80, *prog)
struct.pack_into('<4sIIIIII', ro, 0, b'MOD0', 0x1000, 0x2000, 0x2000, 0, 0, 0)  # .dynamic、bss 起訖、eh_frame、module object
ro[0x100:0x100 + len(MSG)] = MSG
# 資訊區塊（ASET + NACP）：Eden 沒有 NACP 就不當成有效遊戲
nacp = bytearray(0x4000)
for i in range(16):                      # 每種語言的名稱（0x200）與作者（0x100）
    nacp[i * 0x300:i * 0x300 + 13] = b'PocketEmuTest'; nacp[i * 0x300 + 0x200:i * 0x300 + 0x209] = b'PocketEmu'
nacp[0x3060:0x3065] = b'1.0.0'
aset = struct.pack('<4sI6Q', b'ASET', 0, 0x38, 0, 0x38, len(nacp), 0x38 + len(nacp), 0)
open(sys.argv[1], 'wb').write(text + ro + data + aset + nacp)
