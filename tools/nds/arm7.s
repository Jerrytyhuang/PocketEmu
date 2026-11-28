@ 測試 ROM 的 ARM7：開啟 VBlank 中斷（melonDS 在 ARM7 VBlank IRQ 時執行 Action Replay 金手指）
    .arm
    .global _start
_start:
    ldr r0, =0x04000000
    ldr r1, =handler
    ldr r2, =0x0380FFFC      @ BIOS 會跳到這個位址存的 IRQ 處理函式
    str r1, [r2]
    mov r1, #8               @ DISPSTAT：VBlank IRQ 啟用
    strh r1, [r0, #4]
    mov r1, #1
    str r1, [r0, #0x210]     @ IE = VBlank
    str r1, [r0, #0x208]     @ IME = 1
    mrs r1, cpsr
    bic r1, r1, #0x80        @ 開 IRQ
    msr cpsr_c, r1
loop:
    b loop
handler:
    ldr r0, =0x04000000
    mov r1, #1
    str r1, [r0, #0x214]     @ 清除 IF
    ldr r2, =0x02100010      @ VBlank 計數器（驗證中斷有觸發，每秒約 +60）
    ldr r3, [r2]
    add r3, r3, #1
    str r3, [r2]
    bx lr
    .pool
