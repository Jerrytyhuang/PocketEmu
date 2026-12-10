package app.pocketemu.pc

import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // Windows 主控台預設不是 UTF-8，中文會變成問號
    // 打包後的 Windows 版沒有主控台：POCKETEMU_SMOKE_LOG 可以把自我測試結果寫到檔案
    val out = System.getenv("POCKETEMU_SMOKE_LOG")?.takeIf { args.firstOrNull() == "--smoke" }
        ?.let { java.io.FileOutputStream(it) } ?: java.io.FileOutputStream(java.io.FileDescriptor.out)
    System.setOut(java.io.PrintStream(out, true, Charsets.UTF_8))
    System.setErr(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.err), true, Charsets.UTF_8))
    if (args.firstOrNull() == "--smoke") exitProcess(SmokeTest.run(args.drop(1)))
    runApp(args.toList())
}
