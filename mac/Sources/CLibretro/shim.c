#include <stdarg.h>
#include <stdio.h>
#include "pocketemu_shim.h"

static pocketemu_log_sink_t g_sink = NULL;

void pocketemu_set_log_sink(pocketemu_log_sink_t sink) { g_sink = sink; }

static void log_printf(enum retro_log_level level, const char *fmt, ...) {
    char buf[2048];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    if (g_sink) g_sink((int)level, buf);
    else fputs(buf, stderr);
}

retro_log_printf_t pocketemu_log_printf(void) { return log_printf; }
