package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StdioClientTransport
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

// Stands in for ffmpeg: writes the head of an MP4 file, whatever the pictures are.
private val FFMPEG_STAND_IN =
    """
    #!/bin/sh
    printf '\000\000\000\030ftypisom\000\000\000\000\000\000\000\000\000\000\000\000' > motion.mp4
    """.trimIndent()

/**
 * The MCP tool `motion_video` (ADR-0231) with the real `kstep mcp` process and geometry kernel. The class name carries
 * `Occt` for the CI skip gate.
 */
@OptIn(ExperimentalMcpApi::class)
class OcctMcpMotionVideoTest :
    StringSpec({
        val limit = 180.seconds
        val root = Files.createTempDirectory("kstep-mcp-motion-video-occt").toFile().canonicalFile
        val workDir = File(root, "project").apply { mkdirs() }
        val available = OcctKernel.availability() is OcctAvailability.Available
        val posix = "posix" in root.toPath().fileSystem.supportedFileAttributeViews()
        val servers = mutableListOf<Process>()

        for (name in listOf("linear-axis.kstep.kts", "export-golden-placed-assembly.kstep.kts")) {
            requireNotNull(OcctMcpMotionVideoTest::class.java.getResourceAsStream("/$name")).use { input ->
                File(workDir, name).outputStream().use { input.copyTo(it) }
            }
        }

        afterSpec {
            for (server in servers) {
                server.descendants().forEach { it.destroyForcibly() }
                server.destroyForcibly().waitFor()
            }
            root.deleteRecursively()
        }

        suspend fun start(vararg flags: String): Pair<Process, Client> {
            val java = File(File(System.getProperty("java.home"), "bin"), "java").absolutePath
            val process =
                ProcessBuilder(
                    listOf(java) + SHORT_LIVED_JVM_ARGS +
                        listOf("-cp", System.getProperty("java.class.path"), "dev.kstep.cli.MainKt", "mcp") + flags,
                ).directory(workDir)
                    .redirectError(File(root, "stderr-${servers.size}.txt"))
                    .start()
            servers += process
            val client = Client(clientInfo = Implementation(name = "video-it", version = "test"))
            client.connect(
                StdioClientTransport(
                    process.inputStream.asSource().buffered(),
                    process.outputStream.asSink().buffered(),
                ),
            )
            return process to client
        }

        suspend fun Client.video(args: Map<String, Any?>): CallToolResult =
            callTool("motion_video", args, options = RequestOptions(timeout = 170.seconds))!!

        fun CallToolResult.all(): String =
            content.joinToString("\n") { (it as? TextContent)?.text ?: it.toString() } + structuredContent.toString()

        fun arguments(
            animation: String,
            out: String,
            script: String = "export-golden-placed-assembly.kstep.kts",
        ): Map<String, Any?> =
            mapOf(
                "path" to script,
                "out" to out,
                "animation" to animation,
                "frames" to 2,
                "width" to 160,
                "height" to 120,
            )

        fun names(folder: File): List<String> = folder.list().orEmpty().sorted()

        "all four animations write their pictures; an existing folder is never replaced"
            .config(enabled = available, timeout = 600.seconds) {
                val (_, client) = start("--allow-motion-video")
                val cases =
                    listOf(
                        arguments("motion", "moved", "linear-axis.kstep.kts"),
                        arguments("explosion", "exploded"),
                        arguments("turntable", "turned"),
                        arguments("section", "cut"),
                    )
                for (args in cases) {
                    val result = client.video(args)
                    withClue(result.all()) {
                        result.isError shouldBe null
                        result.all() shouldNotContain root.path
                        names(File(workDir, args.getValue("out") as String)) shouldBe
                            listOf("frame-0001.png", "frame-0002.png")
                    }
                }
                val before = File(workDir, "cut/frame-0001.png").readBytes()
                val again = client.video(arguments("turntable", "cut"))
                again.isError shouldBe true
                File(workDir, "cut/frame-0001.png").readBytes().contentEquals(before) shouldBe true
                (workDir.list().orEmpty().none { it.startsWith(".") }) shouldBe true
            }

        // The stand-in for ffmpeg is a shell script. (ADR-0244: not registered, so it does not count as a skip.)
        if (posix) {
            "with --ffmpeg the video is made by the program of the server start"
                .config(enabled = available, timeout = limit) {
                    val program = File(root, "ffmpeg").apply { writeText(FFMPEG_STAND_IN) }
                    program.setExecutable(true)
                    val (_, client) = start("--allow-motion-video", "--ffmpeg", program.path)
                    val result = client.video(arguments("turntable", "with-video"))
                    withClue(result.all()) {
                        result.isError shouldBe null
                        result.structuredContent!!
                            .getValue("video")
                            .jsonPrimitive.content shouldBe "true"
                        result.all() shouldNotContain root.path
                        names(File(workDir, "with-video")) shouldBe
                            listOf("frame-0001.png", "frame-0002.png", "motion.mp4")
                    }
                }
        }

        "a server with an unusable ffmpeg does not start".config(timeout = limit) {
            val java = File(File(System.getProperty("java.home"), "bin"), "java").absolutePath
            val errors = File(root, "stderr-refused.txt")
            val process =
                ProcessBuilder(
                    listOf(java) + SHORT_LIVED_JVM_ARGS +
                        listOf(
                            "-cp",
                            System.getProperty("java.class.path"),
                            "dev.kstep.cli.MainKt",
                            "mcp",
                            "--allow-motion-video",
                            "--ffmpeg",
                            File(root, "no-such-program").path,
                        ),
                ).directory(workDir)
                    .redirectError(errors)
                    .redirectOutput(File(root, "stdout-refused.txt"))
                    .start()
            servers += process
            process.waitFor(90, TimeUnit.SECONDS) shouldBe true
            process.exitValue() shouldBe 1
            errors.readText() shouldContain "kstep mcp: --ffmpeg is not a program file"
            errors.readText() shouldNotContain root.path
        }

        // Signal handling of the server itself: POSIX only.
        if (posix) {
            "ending the server during a run leaves no process and no folder"
                .config(enabled = available, timeout = limit) {
                    File(workDir, "slow.kstep.kts").writeText("Thread.sleep(120_000)\n")
                    val (server, client) = start("--allow-motion-video")
                    coroutineScope {
                        val call =
                            async { runCatching { client.video(arguments("turntable", "ended", "slow.kstep.kts")) } }

                        fun workers() = server.descendants().toList().filter { it.isAlive }

                        val deadline = System.nanoTime() + 90_000_000_000L
                        while (workers().isEmpty() && System.nanoTime() < deadline) delay(100)
                        val running = workers()
                        running.isNotEmpty() shouldBe true
                        names(workDir).any { it.startsWith(".ended.motion-video-mcp-") } shouldBe true
                        server.destroy()
                        server.waitFor(60, TimeUnit.SECONDS) shouldBe true
                        val gone = System.nanoTime() + 30_000_000_000L
                        while (running.any { it.isAlive } && System.nanoTime() < gone) delay(100)
                        running.none { it.isAlive } shouldBe true
                        call.cancelAndJoin()
                    }
                    names(workDir).none { it.startsWith(".ended") || it == "ended" } shouldBe true
                }
        }
    })
