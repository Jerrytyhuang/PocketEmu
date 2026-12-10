package app.pocketemu.pc

import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // Windows 主控台預設不是 UTF-8，中文會變成問號
    System.setOut(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, Charsets.UTF_8))
    System.setErr(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.err), true, Charsets.UTF_8))
    if (args.firstOrNull() == "--smoke") exitProcess(SmokeTest.run(args.drop(1)))
    runApp(args.toList())
}
