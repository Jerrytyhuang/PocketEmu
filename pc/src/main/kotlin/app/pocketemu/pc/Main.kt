package app.pocketemu.pc

import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.firstOrNull() == "--smoke") exitProcess(SmokeTest.run(args.drop(1)))
    runApp(args.toList())
}
