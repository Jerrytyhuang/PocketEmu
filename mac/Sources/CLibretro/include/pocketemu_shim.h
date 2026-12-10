#pragma once
#include "libretro.h"

/// Swift 端接收 log 的非變長函式
typedef void (*pocketemu_log_sink_t)(int level, const char *message);

/// 設定 Swift 端的 log 接收者
void pocketemu_set_log_sink(pocketemu_log_sink_t sink);

/// 交給核心的 retro_log_printf_t（變長參數，Swift 無法直接實作）
retro_log_printf_t pocketemu_log_printf(void);
