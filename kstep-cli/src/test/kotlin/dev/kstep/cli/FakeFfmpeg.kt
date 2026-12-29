package dev.kstep.cli

import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Stand-in for ffmpeg (test sources only), after the pattern of [FakeSlicer]. Arguments: `<mode> <record file or ->`,
 * followed by the real ffmpeg arguments. It runs in the work folder. Every mode that would otherwise run forever ends
 * itself after [SELF_STOP_MILLIS]. No test starts a real ffmpeg.
 */
object FakeFfmpeg {
    private const val SELF_STOP_MILLIS = 120_000L
    private const val SELF_STOP_EXIT = 98
    private const val FAILED_EXIT = 254
    private const val OWN_ARGUMENTS = 2

    /** The first box of an MP4 file. */
    val MP4: ByteArray = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray(Charsets.US_ASCII) + ByteArray(12)

    @JvmStatic
    fun main(args: Array<String>) {
        fun write(bytes: ByteArray) = Files.write(Path.of("motion.mp4"), bytes)
        when (args[0]) {
            "ok" -> write(MP4)
            "record" -> {
                val here = Path.of("").toAbsolutePath()
                val lines =
                    listOf(
                        "cwd=" + here.fileName,
                        "parent=" + here.parent.fileName,
                        "siblings=" + names(here.parent),
                        "stdin=" + System.`in`.read(),
                        "ffreport=" + System.getenv("FFREPORT"),
                    ) + args.drop(OWN_ARGUMENTS)
                Files.writeString(Path.of(args[1]), lines.joinToString("\n"))
                write(MP4)
            }
            "fail-partial" -> {
                write(MP4)
                System.err.print("Error while decoding stream in /nowhere/at/all\n")
                System.err.flush()
                exitProcess(FAILED_EXIT)
            }
            "silent-zero" -> print("Nothing to do\n")
            "empty" -> write(ByteArray(0))
            "not-mp4" -> write("this is not a video at all".toByteArray())
            "extra" -> {
                write(MP4)
                Files.writeString(Path.of("ffreport.log"), "x")
            }
            "sleep" -> sleepBounded()
            "sleep-pid" -> {
                Files.writeString(Path.of(args[1]), ProcessHandle.current().pid().toString())
                sleepBounded()
            }
            "flood" -> flood { print(it) }
            "flood-stderr" -> flood { System.err.print(it) }
            "huge-file" -> {
                Files.write(Path.of("motion.mp4"), ByteArray(1 shl 20))
                sleepBounded()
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
