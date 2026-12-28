package dev.kstep.cli

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64
import kotlin.system.exitProcess

/**
 * Stand-in for the slicer (test sources only), after the pattern of [FakeImportWorker]. Arguments:
 * `<mode> <G-code in base64 or -> <pid file or ->`, followed by the real slicer arguments. It runs in the work folder.
 * Every mode that would otherwise run forever ends itself after [SELF_STOP_MILLIS].
 */
object FakeSlicer {
    private const val SELF_STOP_MILLIS = 120_000L
    private const val SELF_STOP_EXIT = 98
    private const val OWN_ARGUMENTS = 3

    @JvmStatic
    fun main(args: Array<String>) {
        val gcode = if (args[1] == "-") ByteArray(0) else Base64.getDecoder().decode(args[1])

        fun write(bytes: ByteArray) = Files.write(Path.of("job.gcode"), bytes)
        when (args[0]) {
            "ok" -> write(gcode)
            "echo-args" -> {
                write(gcode)
                print(args.drop(OWN_ARGUMENTS).joinToString("\n") + "\n")
                print("cwd-files=" + names(Path.of(".")) + "\n")
                print("stdin=" + System.`in`.read() + "\n")
            }
            "fail" -> {
                System.err.print("Error: invalid configuration in /nowhere/at/all\n")
                System.err.flush()
                exitProcess(1)
            }
            "silent-zero" -> print("Nothing to print\n")
            "empty" -> write(ByteArray(0))
            "sleep" -> sleepBounded()
            "flood" -> flood { print(it) }
            "flood-stderr" -> flood { System.err.print(it) }
            "huge-file" -> {
                Files.write(Path.of("job.gcode"), ByteArray(1 shl 20))
                sleepBounded()
            }
            "spawn-and-sleep" -> {
                val child =
                    ProcessBuilder(
                        ImportWorkerLaunch.javaExecutable(),
                        "-Xmx32m",
                        "-cp",
                        System.getProperty("java.class.path"),
                        FakeSlicer::class.java.name,
                        "sleep",
                        "-",
                        "-",
                    ).start()
                val pidFile = Path.of(args[2])
                val temp = pidFile.resolveSibling("pid.tmp")
                Files.writeString(temp, child.pid().toString())
                Files.move(temp, pidFile, StandardCopyOption.ATOMIC_MOVE)
                sleepBounded()
            }
            "tamper-model" -> {
                Files.write(Path.of("model.stl"), ByteArray(10))
                write(gcode)
            }
            else -> exitProcess(99)
        }
    }

    private fun names(dir: Path): String =
        Files.list(dir).use { stream ->
            stream
                .map { it.fileName.toString() }
                .sorted()
                .toList()
                .joinToString(",")
        }

    private fun flood(emit: (String) -> Unit): Nothing {
        val line = "x".repeat(1023) + "\n"
        val deadline = System.nanoTime() + SELF_STOP_MILLIS * 1_000_000
        while (System.nanoTime() < deadline) emit(line)
        exitProcess(SELF_STOP_EXIT)
    }

    private fun sleepBounded(): Nothing {
        val deadline = System.nanoTime() + SELF_STOP_MILLIS * 1_000_000
        while (System.nanoTime() < deadline) Thread.sleep(250)
        exitProcess(SELF_STOP_EXIT)
    }
}
