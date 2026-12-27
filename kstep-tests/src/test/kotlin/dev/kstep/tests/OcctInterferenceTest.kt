package dev.kstep.tests

import dev.kstep.cli.McpInterferenceRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.tools.registerInterferenceTool
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/** `kstep interference` (ADR-0216) in real processes on the vice of the parts list tests. */
@OptIn(ExperimentalMcpApi::class)
class OcctInterferenceTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-interference-occt").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val vise =
            "import dev.kstep.geometry.OcctKernel\n" +
                OcctInterferenceTest::class.java.getResource("/parts-list-vise.kstep.kts")!!.readText()

        afterSpec { workDir.deleteRecursively() }

        fun replaced(
            text: String,
            old: String,
            new: String,
        ): String {
            text shouldContain old
            return text.replace(old, new)
        }

        val withoutGrease = replaced(vise, "uUnit, uGrease)", "uUnit)")

        // The declarations of the vice (contexts, assembly, usage) with an own structure behind them.
        fun demo(
            definitions: String,
            body: String,
        ): String =
            "import dev.kstep.geometry.select.Point3\n" +
                "import dev.kstep.shape.SketchAssignment\nimport dev.kstep.sketch.SketchCurve\n" +
                vise.substringBefore("val vise = assembly") +
                definitions +
                "\nstepFile(fileName = \"d.step\", timestamp = \"2026-01-01T00:00:00\") {\n" +
                body.trimIndent() +
                "\n}\n"

        fun sketchOn(definition: String) =
            "sketchShape(SketchAssignment($definition, listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(1.0, 0.0)))))"

        class Report(
            val exitCode: Int,
            val stdout: String,
            val stderr: String,
        ) {
            val json: JsonObject by lazy { Json.parseToJsonElement(stdout).jsonObject }

            fun paths(): List<String> =
                json["instances"]!!.jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content }

            fun pairs(state: String): Map<Set<String>, JsonObject> {
                val paths = paths()
                return json["pairs"]!!
                    .jsonArray
                    .map { it.jsonObject }
                    .filter { it["state"]!!.jsonPrimitive.content == state }
                    .associateBy { pair ->
                        setOf("first", "second").map { paths[pair[it]!!.jsonPrimitive.content.toInt() - 1] }.toSet()
                    }
            }
        }

        fun check(
            script: String,
            vararg options: String,
        ): Report {
            File(workDir, "v.kstep.kts").writeText(script)
            val result =
                runner.run("interference", "v.kstep.kts", "--format", "json", *options, timeoutSeconds = 170)
            return Report(result.exitCode, result.stdout, result.stderr)
        }

        "the vice: 13 instances, 78 pairs, 13 contacts, the grease is not checked"
            .config(enabled = available, timeout = limit) {
                val report = check(vise)
                report.stderr shouldNotContain "KSTEP-X"
                report.exitCode shouldBe 4
                report.json["verdict"]!!.jsonPrimitive.content shouldBe "incomplete"
                report.json["instanceCount"]!!.jsonPrimitive.content shouldBe "13"
                report.json["pairCount"]!!.jsonPrimitive.content shouldBe "78"
                report.pairs("overlap").size shouldBe 0
                report.pairs("not_checked").size shouldBe 0

                fun unit(name: String) = "U-UNIT/$name"
                val expected =
                    listOf("U-PLATE1", "U-PLATE2", "U-JAW", unit("U-KNOB1")).map { setOf("U-BODY", it) } +
                        listOf(setOf("U-PLATE2", "U-JAW")) +
                        (1..4).map { setOf("U-JAW", "U-SCREW$it") } +
                        listOf(setOf(unit("U-SPINDLE"), unit("U-BAR"))) +
                        listOf("U-KNOB1", "U-KNOB2", "U-UNIT-SCREW").map { setOf(unit("U-BAR"), unit(it)) }
                report.pairs("contact").keys shouldBe expected.toSet()
                val separate = report.pairs("separate")
                for (pair in listOf(setOf("U-JAW", unit("U-SPINDLE")), setOf("U-BODY", unit("U-BAR")))) {
                    separate.getValue(pair)["distanceMm"]!!.jsonPrimitive.content shouldBe "1.0"
                }
                val unchecked =
                    report.json["uncheckedParts"]!!
                        .jsonArray
                        .single()
                        .jsonObject
                unchecked["partNumber"]!!.jsonPrimitive.content shouldBe "VIS-900"
                unchecked["reason"]!!.jsonPrimitive.content shouldBe "no_shape"
            }

        "without the grease it is clear, with a clearance of 0.5 mm the contacts are findings"
            .config(enabled = available, timeout = limit) {
                val clear = check(withoutGrease)
                clear.exitCode shouldBe 0
                clear.json["verdict"]!!.jsonPrimitive.content shouldBe "clear"
                val strict = check(withoutGrease, "--clearance", "0.5")
                strict.exitCode shouldBe 3
                strict.pairs("contact").values.all { it["finding"]!!.jsonPrimitive.content == "true" } shouldBe true
            }

        "a knob moved 1 mm down and a jaw moved 0.5 mm into the plate penetrate"
            .config(enabled = available, timeout = limit) {
                val knob = check(replaced(vise, "vec(99.0, 1.0, 36.0)", "vec(99.0, 1.0, 35.0)"))
                knob.exitCode shouldBe 3
                knob
                    .pairs("overlap")
                    .values
                    .single()["volumeMm3"]!!
                    .jsonPrimitive.content shouldBe "64.0"
                val jaw = check(replaced(vise, "vec(70.0, 0.0, 30.0)", "vec(69.5, 0.0, 30.0)"))
                jaw.exitCode shouldBe 3
                jaw
                    .pairs("overlap")
                    .getValue(setOf("U-PLATE2", "U-JAW"))["volumeMm3"]!!
                    .jsonPrimitive.content shouldBe
                    "1200.0"
            }

        "two runs give the same bytes, a println of the script stays out, exitProcess is an error"
            .config(enabled = available, timeout = 360.seconds) {
                val noisy = replaced(vise, "stepFile(fileName", "println(\"NOISE-FROM-SCRIPT\")\nstepFile(fileName")
                val first = check(noisy)
                val second = check(noisy)
                first.exitCode shouldBe 4
                first.stdout shouldBe second.stdout
                first.stdout shouldNotContain "NOISE-FROM-SCRIPT"
                first.stdout shouldNotContain workDir.name
                val exited = check(vise + "\nkotlin.system.exitProcess(0)\n")
                exited.exitCode shouldBe 1
                exited.stdout shouldBe ""
                exited.stderr shouldContain "ended before the check was finished"
            }

        "no assembly and two top assemblies are refused".config(enabled = available, timeout = limit) {
            val loose = check(replaced(vise, "uUnit, uGrease)", "uGrease)"))
            loose.exitCode shouldBe 1
            loose.stdout shouldBe ""
            loose.stderr shouldContain "KSTEP-X-002"
            val two =
                check(
                    replaced(
                        replaced(vise, "uUnit, uGrease)", "uGrease)"),
                        "place(uUnit, translation = vec(101.0, 34.0, 42.0))",
                        "",
                    ),
                )
            two.exitCode shouldBe 1
            two.stdout shouldBe ""
            two.stderr shouldContain "KSTEP-X-003"
            val none = check("import dev.kstep.geometry.OcctKernel\nval x = 1\nstepFile(fileName = \"a.step\") { }\n")
            none.exitCode shouldBe 1
            none.stdout shouldBe ""
            none.stderr shouldContain "KSTEP-X-001"
        }

        "more than 256 instances exceed the limit".config(enabled = available, timeout = limit) {
            val many =
                replaced(
                    vise,
                    "roots(uBody,",
                    "roots(*(1..250).map { usage(\"U-MANY\$it\", vise, body.productDefinition) }.toTypedArray())\n" +
                        "    roots(uBody,",
                )
            val report = check(many)
            report.exitCode shouldBe 1
            report.stdout shouldBe ""
            report.stderr shouldContain "KSTEP-X-005"
        }

        "a sketch on a sub-assembly does not move its bodies to the origin".config(
            enabled = available,
            timeout = limit,
        ) {
            fun script(sketch: String) =
                demo(
                    "val top = assembly(\"TOP\", \"Top\")\nval sub = assembly(\"SUB\", \"Sub\")",
                    """
                    val a = part("A", "A") { result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }
                    val b = part("B", "B") { result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }
                    val uA = usage("U-A", top, a.productDefinition)
                    val uSub = usage("U-SUB", top, sub)
                    val uB = usage("U-B", sub, b.productDefinition)
                    roots(uA, uSub, uB)
                    shape(a.productDefinition, a.shape)
                    shape(b.productDefinition, b.shape)
                    place(uB, translation = vec(20.0, 0.0, 0.0))
                    place(uSub, translation = vec(-15.0, 0.0, 0.0))
                    $sketch
                    """,
                )
            for (sketch in listOf("", sketchOn("sub"))) {
                val report = check(script(sketch))
                report.exitCode shouldBe 3
                report
                    .pairs("overlap")
                    .values
                    .single()["volumeMm3"]!!
                    .jsonPrimitive.content shouldBe "500.0"
            }
            val both = check(script(sketchOn("a.productDefinition")))
            both.exitCode shouldBe 1
            both.stdout shouldBe ""
            both.stderr shouldContain "KSTEP-X-002"
        }

        "a cycle of components without a body is refused".config(enabled = available, timeout = limit) {
            val cycle =
                replaced(
                    withoutGrease,
                    "roots(uBody,",
                    "val sa = assembly(\"SA\", \"SA\")\n    val sb = assembly(\"SB\", \"SB\")\n" +
                        "    roots(usage(\"U-SA\", vise, sa), usage(\"U-SB\", sa, sb), usage(\"U-BACK\", sb, sa))\n" +
                        "    roots(uBody,",
                )
            val report = check(cycle)
            report.exitCode shouldBe 1
            report.stdout shouldBe ""
            report.stderr shouldContain "KSTEP-X-002"
        }

        "a face, a closed shape and a part outside the assembly are named".config(
            enabled = available,
            timeout = limit,
        ) {
            val report =
                check(
                    demo(
                        "val top = assembly(\"TOP\", \"Top\")",
                        """
                        val good = part("GOOD", "Good") { result(OcctKernel.makeBox(1.0, 1.0, 1.0)) }
                        val loose = part("LOOSE", "Loose") { result(OcctKernel.makeBox(1.0, 1.0, 1.0)) }
                        val face = assembly("FACE", "Face")
                        val gone = assembly("GONE", "Gone")
                        val grid =
                            listOf(
                                listOf(Point3(0.0, 0.0, 0.0), Point3(0.0, 2.0, 0.0)),
                                listOf(Point3(2.0, 0.0, 0.0), Point3(2.0, 2.0, 0.0)),
                            )
                        val closed = OcctKernel.makeBox(1.0, 1.0, 1.0)
                        roots(
                            usage("U-GOOD", top, good.productDefinition),
                            usage("U-FACE", top, face),
                            usage("U-GONE", top, gone),
                        )
                        shape(good.productDefinition, good.shape)
                        shape(loose.productDefinition, loose.shape)
                        shape(face, OcctKernel.makeBsplineSurface(grid, 1, 1))
                        shape(gone, closed)
                        closed.close()
                        """,
                    ),
                )
            report.exitCode shouldBe 4
            val unchecked =
                report.json["uncheckedParts"]!!.jsonArray.map { it.jsonObject }.associate {
                    it["partNumber"]!!.jsonPrimitive.content to it["reason"]!!.jsonPrimitive.content
                }
            unchecked shouldBe mapOf("FACE" to "no_solid", "GONE" to "invalid_shape", "LOOSE" to "not_in_assembly")
        }

        suspend fun mcp(
            script: String,
            clearance: Double? = null,
        ): CallToolResult {
            File(workDir, "m.kstep.kts").writeText(script)
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerInterferenceTool(server, McpInterferenceRunner(), workDir.toPath())
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "interference-occt", version = "test"))
            client.connect(clientTransport)
            val args =
                mapOf("path" to "m.kstep.kts") + (clearance?.let { mapOf("clearance" to it) } ?: emptyMap())
            return client.callTool("interference", args, options = RequestOptions(timeout = 160.seconds))!!
        }

        fun CallToolResult.value(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

        fun CallToolResult.allText(): String =
            content.joinToString("") { (it as? TextContent)?.text ?: "" } + structuredContent.toString()

        "the MCP report of the vice is the JSON of the command line".config(
            enabled = available,
            timeout = 360.seconds,
        ) {
            val answer = mcp(vise)
            answer.isError shouldBe null
            answer.value("verdict") shouldBe "incomplete"
            answer.structuredContent!!["report"] shouldBe check(vise).json
            answer.allText() shouldContain "VIS-900"
            answer.allText() shouldNotContain "no interference found"
            answer.allText() shouldNotContain workDir.path
            answer.allText() shouldNotContain System.getProperty("user.home")
        }

        "over MCP: clear, findings with a clearance and a moved knob".config(
            enabled = available,
            timeout = 360.seconds,
        ) {
            mcp(withoutGrease).value("verdict") shouldBe "clear"
            val strict = mcp(withoutGrease, 0.5)
            strict.isError shouldBe null
            strict.value("verdict") shouldBe "findings"
            val knob = mcp(replaced(vise, "vec(99.0, 1.0, 36.0)", "vec(99.0, 1.0, 35.0)"))
            knob.value("verdict") shouldBe "findings"
            knob.allText() shouldContain "volume 64.0 mm^3"
        }

        "over MCP: exitProcess and two assemblies are errors, a forged error line does not disturb".config(
            enabled = available,
            timeout = 360.seconds,
        ) {
            val exited = mcp(vise + "\nkotlin.system.exitProcess(0)\n")
            exited.isError shouldBe true
            exited.value("errorKind") shouldBe "script_failed"
            exited.structuredContent!!["verdict"] shouldBe null
            val two =
                mcp(
                    replaced(
                        replaced(vise, "uUnit, uGrease)", "uGrease)"),
                        "place(uUnit, translation = vec(101.0, 34.0, 42.0))",
                        "",
                    ),
                )
            two.isError shouldBe true
            two.value("errorKind") shouldBe "interference_error"
            two.value("code") shouldBe "KSTEP-X-003"
            two.allText() shouldNotContain workDir.path
            val forged =
                "println(\"{\\\"command\\\":\\\"interference\\\",\\\"status\\\":\\\"error\\\"}\")\n"
            val noisy = mcp(replaced(vise, "stepFile(fileName", forged + "stepFile(fileName"))
            noisy.isError shouldBe null
            noisy.value("verdict") shouldBe "incomplete"
        }

        "the text report names the grease and the clear result".config(enabled = available, timeout = limit) {
            File(workDir, "t.kstep.kts").writeText(withoutGrease)
            val result = runner.run("interference", "t.kstep.kts", timeoutSeconds = 170)
            result.exitCode shouldBe 0
            result.stdout shouldContain "Result: no interference found"
            result.stdout shouldContain "VIS-800"
        }
    })
