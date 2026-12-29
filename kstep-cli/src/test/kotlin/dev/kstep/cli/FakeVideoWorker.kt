package dev.kstep.cli

import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.system.exitProcess

/**
 * Stand-in for [McpMotionVideoWorker] (test sources only). Arguments: `<mode> <exit code> <base64 status line or ->
 * <extra path or ->`, followed by the real worker arguments. It writes picture heads into `--out` the way [McpMotionVideoWorker]
 * writes pictures, or does something a hostile script could do. Every mode that would otherwise run forever ends itself.
 */
object FakeVideoWorker {
    private const val SELF_STOP_MILLIS = 120_000L
    private const val SELF_STOP_EXIT = 98
    private const val OWN_ARGUMENTS = 4

    /** The first 24 bytes of a PNG of [width] x [height], with a few bytes behind them. */
    fun png(
        width: Int,
        height: Int,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(40)
        buffer.put(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        buffer.putInt(13)
        buffer.put("IHDR".toByteArray(Charsets.US_ASCII))
        buffer.putInt(width)
        buffer.putInt(height)
        return buffer.array()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val mode = args[0]
        val exit = args[1].toInt()
        val status = args[2].takeIf { it != "-" }?.let { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }
        val extra = args[3].takeIf { it != "-" }?.let { Path.of(it) }
        val real = args.drop(OWN_ARGUMENTS)

        fun value(option: String) = real[real.indexOf(option) + 1]
        val out = Path.of(value("--out"))
        val frames = value("--frames").toInt()
        val width = value("--width").toInt()
        val height = value("--height").toInt()

        fun picture(index: Int) = out.resolve("frame-" + (index + 1).toString().padStart(4, '0') + ".png")

        fun pictures(count: Int = frames) {
            Files.createDirectory(out)
            repeat(count) { Files.write(picture(it), png(width, height)) }
        }

        when (mode) {
            "ok" -> {
                // a script may print whatever it likes before the status line
                println("""{"command":"motion_video","status":"error","code":"KSTEP-F-002"}""")
                pictures()
            }
            "nothing" -> Unit
            "missing" -> pictures(frames - 1)
            "extra" -> {
                pictures()
                Files.writeString(out.resolve("notes.txt"), "x")
            }
            "folder" -> {
                pictures(frames - 1)
                Files.createDirectory(picture(frames - 1))
            }
            "link" -> {
                pictures(frames - 1)
                Files.createSymbolicLink(picture(frames - 1), picture(0))
            }
            "linked-folder" -> {
                val elsewhere = extra!!
                Files.createDirectory(elsewhere)
                repeat(frames) { Files.write(elsewhere.resolve(picture(it).fileName), png(width, height)) }
                Files.createSymbolicLink(out, elsewhere)
            }
            "not-png" -> {
                pictures()
                Files.writeString(picture(0), "this is text, not a picture at all")
            }
            "short" -> {
                pictures()
                Files.write(picture(0), png(width, height).copyOf(20))
            }
            "wrong-size" -> {
                pictures()
                Files.write(picture(1), png(width + 2, height))
            }
            "target-appears" -> {
                pictures()
                Files.createDirectory(extra!!)
                Files.writeString(extra.resolve("keep"), "mine")
            }
            "relink-parent" -> {
                pictures()
                val parent = out.parent.parent
                val moved = extra!!
                Files.move(parent, moved)
                Files.createSymbolicLink(parent, moved)
            }
            "sleep" -> {
                pictures(1)
                Files.writeString(extra!!, ProcessHandle.current().pid().toString())
                val deadline = System.nanoTime() + SELF_STOP_MILLIS * 1_000_000
                while (System.nanoTime() < deadline) Thread.sleep(250)
                exitProcess(SELF_STOP_EXIT)
            }
            "flood" -> {
                val line = "x".repeat(1023)
                val deadline = System.nanoTime() + SELF_STOP_MILLIS * 1_000_000
                while (System.nanoTime() < deadline) println(line)
                exitProcess(SELF_STOP_EXIT)
            }
            else -> exitProcess(99)
        }
        if (status != null) print("\n" + status + "\n")
        System.out.flush()
        exitProcess(exit)
    }
}
