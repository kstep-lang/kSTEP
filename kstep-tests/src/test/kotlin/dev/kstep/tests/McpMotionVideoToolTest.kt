package dev.kstep.tests

import dev.kstep.cli.CliCommand
import dev.kstep.cli.resolveCommand
import dev.kstep.mcp.EntityStore
import dev.kstep.mcp.McpCapabilities
import dev.kstep.mcp.MotionVideoAnimation
import dev.kstep.mcp.MotionVideoFailureKind
import dev.kstep.mcp.MotionVideoLimits
import dev.kstep.mcp.MotionVideoRunRequest
import dev.kstep.mcp.MotionVideoRunResponse
import dev.kstep.mcp.MotionVideoRunner
import dev.kstep.mcp.MotionVideoShown
import dev.kstep.mcp.buildServer
import dev.kstep.mcp.tools.registerMotionVideoTool
import dev.kstep.preview.PictureAnimation
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.SectionAxis
import dev.kstep.render.RenderLimits
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private class FakeVideo(
    override val makesVideo: Boolean = false,
    var answer: suspend (MotionVideoRunRequest) -> MotionVideoRunResponse = { written() },
) : MotionVideoRunner {
    val requests = mutableListOf<MotionVideoRunRequest>()

    override suspend fun export(request: MotionVideoRunRequest): MotionVideoRunResponse {
        requests += request
        return answer(request)
    }
}

private fun written(
    shown: MotionVideoShown = MotionVideoShown.Turntable,
    video: Long? = null,
    warnings: List<String> = emptyList(),
) = MotionVideoRunResponse.Written(shown, 1234L, video, warnings)

private fun CallToolResult.all(): String =
    content.joinToString("\n") { (it as? TextContent)?.text ?: it.toString() } + structuredContent.toString()

private fun CallToolResult.string(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

/** The tool `motion_video` (ADR-0231) with a fake runner: arguments, paths, answers. */
@OptIn(ExperimentalMcpApi::class)
class McpMotionVideoToolTest :
    StringSpec({
        val limit = 120.seconds
        val base = Files.createTempDirectory("kstep-mcp-video-tool").toRealPath()
        val work = Files.createDirectory(base.resolve("work"))
        val outside = Files.createDirectory(base.resolve("outside"))
        Files.writeString(work.resolve("m.kstep.kts"), "// invented\n")
        Files.writeString(work.resolve("values.kstep-values.kstep.kts"), "{}\n")
        Files.writeString(work.resolve("note.txt"), "x")
        Files.writeString(work.resolve("file"), "x")
        Files.createDirectory(work.resolve("folder"))
        val posix = "posix" in base.fileSystem.supportedFileAttributeViews()
        if (posix) {
            Files.createSymbolicLink(work.resolve("dead"), work.resolve("nowhere"))
            Files.createSymbolicLink(work.resolve("away"), outside)
            Files.createSymbolicLink(work.resolve("link.kstep.kts"), work.resolve("m.kstep.kts"))
        }

        afterSpec { base.toFile().deleteRecursively() }

        suspend fun client(runner: MotionVideoRunner): Client {
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerMotionVideoTool(server, runner, work)
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "video-test", version = "test"))
            client.connect(clientTransport)
            return client
        }

        suspend fun Client.video(vararg args: Pair<String, Any?>): CallToolResult =
            callTool("motion_video", mapOf("path" to "m.kstep.kts", "out" to "new") + args)!!

        suspend fun Client.schema(): JsonObject =
            listTools()
                .tools
                .single()
                .inputSchema.properties!!
                .jsonObject

        suspend fun rejected(
            client: Client,
            fake: FakeVideo,
            args: Map<String, Any?>,
        ): String {
            val before = fake.requests.size
            val result = client.callTool("motion_video", args)!!
            withClue("$args ${result.all()}") {
                result.isError shouldBe true
                result.string("errorKind") shouldBe "malformed_input"
                result.all() shouldNotContain base.toString()
                fake.requests.size shouldBe before
            }
            return result.all()
        }

        fun arguments(vararg args: Pair<String, Any?>) =
            mapOf<String, Any?>("path" to "m.kstep.kts", "out" to "new") + args

        "the schema names no program and has fps only with a video".config(timeout = limit) {
            for (video in listOf(false, true)) {
                val schema = client(FakeVideo(video)).schema()
                val expected =
                    setOf("path", "out", "animation", "joint", "axis", "frames", "width", "height") +
                        if (video) setOf("fps") else emptySet()
                schema.keys shouldBe expected
                val axes = schema.getValue("axis").jsonObject.getValue("enum") as JsonArray
                axes.map { it.jsonPrimitive.content } shouldBe SectionAxis.entries.map { it.id }
                val animations =
                    schema
                        .getValue("animation")
                        .jsonObject
                        .getValue("enum")
                        .jsonArray
                animations.map { it.jsonPrimitive.content } shouldBe PictureAnimation.entries.map { it.id }
            }
        }

        "a program or any other unknown argument is rejected and never reaches the runner".config(timeout = limit) {
            val fake = FakeVideo(true)
            val client = client(fake)
            for (name in listOf("ffmpeg", "program", "command", "args", "log", "env")) {
                rejected(client, fake, arguments(name to "/bin/sh")) shouldContain "unknown argument: $name"
            }
            rejected(client(FakeVideo()), fake, arguments("fps" to 30)) shouldContain
                "fps is not available: the server was started without --ffmpeg"
        }

        "attacks on out are rejected".config(timeout = limit) {
            val fake = FakeVideo()
            val client = client(fake)
            val bad =
                mutableListOf(
                    "../out",
                    "folder/../../out",
                    outside.resolve("out").toString(),
                    "file",
                    "folder",
                    ".hidden",
                    "folder/.hidden",
                    ".",
                    "",
                    "a\nb",
                    "a\u0000b",
                    "missing/out",
                )
            if (posix) bad += listOf("dead", "away/out", "away")
            for (out in bad) rejected(client, fake, arguments("out" to out))
            rejected(client, fake, mapOf("path" to "m.kstep.kts")) shouldContain "out is required"
        }

        "attacks on path are rejected".config(timeout = limit) {
            val fake = FakeVideo()
            val client = client(fake)
            val bad = mutableListOf("values.kstep-values.kstep.kts", "note.txt", "missing.kstep.kts", "../m.kstep.kts")
            if (posix) bad += "link.kstep.kts"
            for (path in bad) rejected(client, fake, arguments("path" to path))
            rejected(client, fake, mapOf("out" to "new")) shouldContain "path is required"
        }

        "types and bounds are strict".config(timeout = limit) {
            val fake = FakeVideo()
            val client = client(fake)
            val bad: List<Pair<String, Any?>> =
                listOf(
                    "frames" to "150",
                    "frames" to 1.5,
                    "frames" to true,
                    "frames" to 1,
                    "frames" to 601,
                    "width" to 15,
                    "width" to 4097,
                    "height" to 15,
                    "height" to 4097,
                    "animation" to "fly",
                    "animation" to 1,
                    "joint" to "not a joint",
                    "joint" to 1,
                )
            for (arg in bad) rejected(client, fake, arguments(arg))
            rejected(client, fake, arguments("width" to 4096, "height" to 4096))
            rejected(client, fake, arguments("animation" to "turntable", "joint" to "a")) shouldContain
                "joint needs the animation motion"
            rejected(client, fake, arguments("axis" to "x")) shouldContain "axis needs the animation section"
            rejected(client, fake, arguments("animation" to "section", "axis" to "X")) shouldContain "x, y or z"
            // 4096 * 1953 is the largest picture here; 188 of them are more than one run may draw.
            rejected(client, fake, arguments("width" to 4096, "height" to 1953, "frames" to 188))
            client.video("width" to 4096, "height" to 1953, "frames" to 187).isError shouldBe null
        }

        "odd sides are refused only when a video is made".config(timeout = limit) {
            val plain = FakeVideo()
            client(plain).video("width" to 161, "height" to 121).isError shouldBe null
            val video = FakeVideo(true)
            rejected(client(video), video, arguments("width" to 161)) shouldContain "even"
            rejected(client(video), video, arguments("fps" to 61))
            rejected(client(video), video, arguments("fps" to 0))
        }

        "the defaults and the request".config(timeout = limit) {
            val fake = FakeVideo()
            client(fake).video().isError shouldBe null
            val request = fake.requests.single()
            request.scriptPath shouldBe work.resolve("m.kstep.kts")
            request.outFolder shouldBe work.resolve("new")
            request.animation shouldBe MotionVideoAnimation.MOTION
            request.joint shouldBe null
            request.axis shouldBe null
            request.frames shouldBe 150
            request.width shouldBe 1024
            request.height shouldBe 768
            request.fps shouldBe 30
        }

        "the answer names only the relative folder, without a picture".config(timeout = limit) {
            val fake =
                FakeVideo(true) {
                    written(MotionVideoShown.Travel("slide", "mm", 0.0, 250.0, listOf("turn")), 99L)
                }
            val result = client(fake).video("out" to "folder/pictures", "fps" to 12)
            result.isError shouldBe null
            val content = result.structuredContent!!
            content.getValue("written").jsonPrimitive.content shouldBe "folder/pictures"
            result.string("status") shouldBe "ok"
            result.string("video") shouldBe "true"
            result.string("fps") shouldBe "12"
            result.string("pictureBytes") shouldBe "1234"
            result.string("videoBytes") shouldBe "99"
            content
                .getValue("shown")
                .jsonObject
                .getValue("joint")
                .jsonPrimitive.content shouldBe "slide"
            result.content.size shouldBe 1
            result.all() shouldContain "Collisions are not checked; use motion."
            result.all() shouldContain "Joint slide: 0 to 250 mm. Held at 0: turn."
            result.all() shouldNotContain base.toString()

            val plain = client(FakeVideo()).video("animation" to "turntable")
            plain.structuredContent!!.containsKey("fps") shouldBe false
            plain.structuredContent!!.containsKey("videoBytes") shouldBe false
            plain.all() shouldNotContain "Collisions"
        }

        "hostile texts in warnings and errors show no path and stay short".config(timeout = limit) {
            val hostile = "see $work/secret.txt and /etc/passwd/x\u0007\u202E " + "y".repeat(10_000)
            val warned = FakeVideo { written(warnings = List(50) { "w: $hostile" }) }
            val ok = client(warned).video("animation" to "turntable")
            val warnings = ok.structuredContent!!.getValue("warnings").jsonArray
            warnings.size shouldBe 20
            warnings.forEach { (it.jsonPrimitive.content.length <= 300) shouldBe true }
            ok.all() shouldNotContain base.toString()
            ok.all() shouldNotContain "/etc/passwd"
            ok.all() shouldNotContain "\u202E"

            for (kind in MotionVideoFailureKind.entries) {
                val failing = FakeVideo { MotionVideoRunResponse.Failed(kind, hostile, "KSTEP-F-001") }
                val result = client(failing).video()
                result.isError shouldBe true
                result.string("errorKind") shouldBe kind.id
                result.string("code") shouldBe "KSTEP-F-001"
                result.all() shouldNotContain base.toString()
                result.all() shouldNotContain "/etc/passwd"
                (result.all().length < 1_500) shouldBe true
            }
        }

        "several movements point to the argument joint".config(timeout = limit) {
            val fake =
                FakeVideo {
                    MotionVideoRunResponse.Failed(MotionVideoFailureKind.VIDEO_ERROR, "choose one", "KSTEP-T-002")
                }
            client(fake).video().all() shouldContain "Use the argument `joint`"
        }

        "two parallel calls run one after the other".config(timeout = limit) {
            val active = AtomicInteger()
            val most = AtomicInteger()
            val fake =
                FakeVideo {
                    most.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                    delay(500)
                    active.decrementAndGet()
                    written()
                }
            val server = buildServer(EntityStore(), McpCapabilities(motionVideoRunner = fake))
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "video-serial", version = "test"))
            client.connect(clientTransport)
            // The server's working folder is the test's own: a script of the test resources is inside it. The fake
            // runner reads and writes nothing.
            val script = "src/test/resources/hello-box.kstep.kts"
            coroutineScope {
                (1..2)
                    .map { n ->
                        async {
                            client.callTool("motion_video", mapOf("path" to script, "out" to "video-serial-$n"))!!
                        }
                    }.awaitAll()
            }.forEach { withClue(it.all()) { it.isError shouldBe null } }
            fake.requests.size shouldBe 2
            most.get() shouldBe 1
        }

        "the bounds are those of kstep motion-video" {
            MotionVideoLimits.MIN_FRAMES shouldBe PreviewRenderer.MIN_MOTION_PICTURES
            MotionVideoLimits.MAX_FRAMES shouldBe PreviewRenderer.MAX_MOTION_PICTURES
            MotionVideoLimits.MIN_SIDE shouldBe RenderLimits.MIN_DIMENSION_PX
            MotionVideoLimits.MAX_SIDE shouldBe RenderLimits.MAX_DIMENSION_PX
            MotionVideoLimits.MAX_PICTURE_PIXELS shouldBe RenderLimits.MAX_TOTAL_PIXELS.toLong()
            MotionVideoAnimation.entries.map { it.id } shouldBe PictureAnimation.entries.map { it.id }

            fun cli(vararg options: String) = resolveCommand(arrayOf("motion-video", "s", "--out", "o", *options))
            val defaults = cli().shouldBeInstanceOf<CliCommand.MotionVideo>()
            defaults.frames shouldBe MotionVideoLimits.DEFAULT_FRAMES
            defaults.width shouldBe MotionVideoLimits.DEFAULT_WIDTH
            defaults.height shouldBe MotionVideoLimits.DEFAULT_HEIGHT
            defaults.fps shouldBe MotionVideoLimits.DEFAULT_FPS
            cli("--ffmpeg", "f", "--fps", "${MotionVideoLimits.MAX_FPS}").shouldBeInstanceOf<CliCommand.MotionVideo>()
            cli(
                "--ffmpeg",
                "f",
                "--fps",
                "${MotionVideoLimits.MAX_FPS + 1}",
            ).shouldBeInstanceOf<CliCommand.UsageError>()
            // the bound of a whole run, from both sides
            val height = MotionVideoLimits.MAX_PICTURE_PIXELS / MotionVideoLimits.MAX_SIDE
            val frames = MotionVideoLimits.MAX_SEQUENCE_PIXELS / (MotionVideoLimits.MAX_SIDE * height)
            val size = arrayOf("--width", "${MotionVideoLimits.MAX_SIDE}", "--height", "$height")
            cli(*size, "--frames", "$frames").shouldBeInstanceOf<CliCommand.MotionVideo>()
            cli(*size, "--frames", "${frames + 1}").shouldBeInstanceOf<CliCommand.UsageError>()
        }
    })
