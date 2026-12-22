package dev.kstep.cli

import java.util.Base64

/**
 * Stand-in child process for [McpScriptRunnerTest] (test sources only). A Java program instead of `sh -c`, so the
 * tests run on every platform; lines travel base64-encoded because Windows does not escape inner quotes in arguments.
 *
 * Modes: `lines <base64>...` prints each decoded argument as one line, `exit <code> <base64>...` the same and then
 * ends with that exit code, `errexit <code> <base64 stderr> <base64>...` also writes stderr, `sleep` waits, `flood <bytes>` writes that many bytes.
 */
object FakeScriptChild {
    private const val SLEEP_MILLIS = 30_000L

    @JvmStatic
    fun main(args: Array<String>) {
        when (args.first()) {
            "lines" -> {
                for (encoded in args.drop(1)) print(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) + "\n")
                System.out.flush()
            }
            "exit" -> {
                for (encoded in args.drop(2)) print(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) + "\n")
                System.out.flush()
                kotlin.system.exitProcess(args[1].toInt())
            }
            "errexit" -> {
                // errexit <code> <base64 stderr text> <base64 stdout line>...
                System.err.print(String(Base64.getDecoder().decode(args[2]), Charsets.UTF_8) + "\n")
                System.err.flush()
                for (encoded in args.drop(3)) print(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) + "\n")
                System.out.flush()
                kotlin.system.exitProcess(args[1].toInt())
            }
            "sleep" -> Thread.sleep(SLEEP_MILLIS)
            "flood" -> {
                val chunk = ByteArray(64 * 1024) { 'a'.code.toByte() }
                var left = args[1].toInt()
                while (left > 0) {
                    System.out.write(chunk, 0, minOf(left, chunk.size))
                    left -= chunk.size
                }
                System.out.flush()
            }
        }
    }
}
