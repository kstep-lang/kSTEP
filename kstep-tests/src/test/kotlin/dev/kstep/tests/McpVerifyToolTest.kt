package dev.kstep.tests

import dev.kstep.mcp.VerifyFailureKind
import dev.kstep.mcp.VerifyRunRequest
import dev.kstep.mcp.VerifyRunResponse
import dev.kstep.mcp.VerifyRunner
import dev.kstep.mcp.tools.registerVerifyTool
import dev.kstep.rules.report.Attestation
import dev.kstep.rules.report.Evidence
import dev.kstep.rules.report.ReportInput
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import dev.kstep.rules.report.Waiver
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private class SteppingClock(
    var now: Instant,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now
}

private class FakeVerify(
    var answer: (VerifyRunRequest) -> VerifyRunResponse,
) : VerifyRunner {
    val requests = mutableListOf<VerifyRunRequest>()

    override suspend fun verify(request: VerifyRunRequest): VerifyRunResponse {
        requests += request
        return answer(request)
    }
}

private fun result(
    status: RuleStatus,
    rule: String = "local#R",
    reason: String? = if (status == RuleStatus.SATISFIED) null else "because",
    waiver: Waiver? = null,
) = RuleResult(rule, "geometry", Subject("model", "R"), status, reason = reason, waiver = waiver)

private fun judged(results: List<RuleResult>): (VerifyRunRequest) -> VerifyRunResponse =
    { request ->
        VerifyRunResponse.Judged(
            VerifyReport.of(
                tool = ToolInfo("kstep", "test"),
                asOf = request.asOf,
                inputs = listOf(ReportInput("script", request.scriptPath.fileName.toString(), "0".repeat(64))),
                results = results,
            ),
        )
    }

@OptIn(ExperimentalMcpApi::class)
private suspend fun clientFor(
    runner: VerifyRunner,
    root: Path,
    clock: Clock,
): Client {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerVerifyTool(server, runner, root, clock)
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "verify-test", version = "test"))
    client.connect(clientTransport)
    return client
}

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.string(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

private fun CallToolResult.everything(): String = text() + structuredContent.toString()

private fun CallToolResult.bytes(): Int =
    structuredContent.toString().toByteArray().size + JsonPrimitive(text()).toString().toByteArray().size

/** The MCP tool `verify` (ADR-0199) against a fake runner: arguments, day, answer shape, size and path rules. */
@OptIn(ExperimentalMcpApi::class)
class McpVerifyToolTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-verify-tool").toRealPath()
        Files.writeString(root.resolve("a.kstep.kts"), "// a")
        Files.writeString(root.resolve("a.txt"), "x")
        Files.createDirectories(root.resolve("dir.kstep.kts"))
        val outside = Files.createTempDirectory("kstep-mcp-verify-outside").toRealPath()
        val outsideScript = Files.writeString(outside.resolve("evil.kstep.kts"), "// evil")
        val symlinks =
            try {
                Files.createSymbolicLink(root.resolve("link.kstep.kts"), outsideScript)
                true
            } catch (_: Exception) {
                false
            }
        val clock = SteppingClock(Instant.parse("2026-01-31T23:59:59Z"))
        val satisfied = judged(listOf(result(RuleStatus.SATISFIED)))

        suspend fun call(
            fake: FakeVerify,
            args: Map<String, Any?> = mapOf("path" to "a.kstep.kts"),
        ): CallToolResult = clientFor(fake, root, clock).callTool("verify", args)!!

        "the schema has path and as_of only and the description warns first" {
            val tool = clientFor(FakeVerify(satisfied), root, clock).listTools().tools.single()
            tool.inputSchema.properties!!
                .jsonObject.keys shouldBe setOf("path", "as_of")
            tool.description!! shouldStartWith "Executes the script as local code with your user rights."
        }

        "as_of is passed on; without it each call takes the day of the clock" {
            val fake = FakeVerify(satisfied)
            val client = clientFor(fake, root, clock)
            clock.now = Instant.parse("2026-01-31T23:59:59Z")
            client.callTool("verify", mapOf("path" to "a.kstep.kts"))
            clock.now = Instant.parse("2026-02-01T00:00:01Z")
            client.callTool("verify", mapOf("path" to "a.kstep.kts"))
            client
                .callTool("verify", mapOf("path" to "a.kstep.kts", "as_of" to "2025-12-24"))!!
                .string("asOf") shouldBe "2025-12-24"
            fake.requests.map { it.asOf } shouldBe
                listOf(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 1), LocalDate.of(2025, 12, 24))
        }

        "bad arguments never reach the runner" {
            val fake = FakeVerify(satisfied)
            val ok = "a.kstep.kts"
            val bad =
                listOfNotNull(
                    mapOf("path" to ok, "out" to "r.json"),
                    mapOf("path" to ok, "waive" to "R"),
                    mapOf("path" to ok, "attest" to "R"),
                    mapOf("path" to ok, "as_of" to "today"),
                    mapOf("path" to ok, "as_of" to "2026-02-30"),
                    mapOf("path" to ok, "as_of" to 20260101),
                    mapOf("path" to ok, "as_of" to null),
                    mapOf("path" to 1),
                    emptyMap<String, Any?>(),
                    mapOf("path" to outsideScript.toString()),
                    mapOf("path" to "../x.kstep.kts"),
                    mapOf("path" to "a.txt"),
                    mapOf("path" to "dir.kstep.kts"),
                    mapOf("path" to "link.kstep.kts").takeIf { symlinks },
                )
            for (args in bad) {
                val answer = call(fake, args)
                answer.isError shouldBe true
                answer.string("errorKind") shouldBe "malformed_input"
            }
            fake.requests.shouldBeEmpty()
        }

        "violated and incomplete are results with passed false, not errors" {
            val cases =
                listOf(
                    listOf(result(RuleStatus.SATISFIED)) to ("passed" to true),
                    listOf(
                        result(
                            RuleStatus.VIOLATED,
                            waiver = Waiver("ok", "me", LocalDate.of(2026, 1, 1)),
                        ),
                    ) to ("passed_with_waivers" to true),
                    listOf(result(RuleStatus.VIOLATED)) to ("violated" to false),
                    listOf(result(RuleStatus.NOT_CHECKED)) to ("incomplete" to false),
                    emptyList<RuleResult>() to ("incomplete" to false),
                )
            clock.now = Instant.parse("2026-01-31T12:00:00Z")
            for ((results, expected) in cases) {
                val answer = call(FakeVerify(judged(results)))
                answer.isError shouldBe null
                answer.string("status") shouldBe null
                answer.string("verdict") shouldBe expected.first
                answer.structuredContent!!["passed"]!!.jsonPrimitive.boolean shouldBe expected.second
                answer.text() shouldStartWith
                    "Verdict: ${expected.first}" + (if (expected.second) "\n" else " - NOT passed\n")
                val report = answer.structuredContent!!["report"]!!.jsonObject
                VerifyReportFormat.decode(report.toString()).results shouldBe results
            }
            call(FakeVerify(judged(emptyList()))).text() shouldContain "no requirement and no check was declared"
        }

        "a large report is left out as a whole, the counts stay" {
            // non-ASCII text: the bound counts bytes, not characters
            val many =
                List(60) { result(RuleStatus.VIOLATED, "local#V$it", "ü€\n".repeat(400)) } +
                    List(900) { result(RuleStatus.NOT_CHECKED, "local#N$it", "ü€".repeat(100)) }
            val answer = call(FakeVerify(judged(many)))
            answer.structuredContent!!["report"] shouldBe null
            answer.structuredContent!!["reportOmitted"]!!.jsonPrimitive.boolean shouldBe true
            (answer.structuredContent!!["reportBytes"]!!.jsonPrimitive.int > 64 * 1024) shouldBe true
            val counts = answer.structuredContent!!["counts"]!!.jsonObject
            counts["violated"]!!.jsonPrimitive.int shouldBe 60
            counts["not_checked"]!!.jsonPrimitive.int shouldBe 900
            answer.string("verdict") shouldBe "violated"
            answer.text() shouldContain "kstep verify --out"
            answer.text() shouldContain "... and 940 more"
            (answer.bytes() <= 64 * 1024 + 200) shouldBe true
            answer
                .text()
                .lines()
                .filter { it.startsWith("- ") }
                .size shouldBe 20
        }

        // ADR-0200.
        fun attested(on: LocalDate) =
            result(RuleStatus.SATISFIED, "local#A", reason = "stated, not measured: m")
                .copy(attestation = Attestation("A. T.", on, Evidence("e.txt", "a".repeat(64))))

        fun statements(answer: CallToolResult) =
            answer.structuredContent!!["statements"]!!.jsonObject.let { s ->
                listOf("waived", "waiversNotEffective", "attested").map { s[it]!!.jsonPrimitive.int }
            }

        "waivers and attestations are counted and named" {
            clock.now = Instant.parse("2026-01-31T12:00:00Z")
            val day = LocalDate.of(2026, 1, 1)
            val results =
                listOf(
                    attested(day),
                    result(RuleStatus.VIOLATED, "local#W", waiver = Waiver("fine", "me", day)),
                    result(RuleStatus.VIOLATED, "local#X", waiver = Waiver("old", "me", day, day)),
                )
            val answer = call(FakeVerify(judged(results)))
            statements(answer) shouldBe listOf(1, 1, 1)
            val lines = answer.text().lines()
            lines shouldContain "Statements (not checked by kSTEP): 1 waived, 1 waivers not effective, 1 attested"
            lines shouldContain "  waived by me on 2026-01-01, no end date: fine"
            lines shouldContain "  waiver EXPIRED on 2026-01-01, by me on 2026-01-01: old"
            lines shouldContain "  attested by A. T. on 2026-01-01, evidence e.txt sha256 " + "a".repeat(64)
            lines.filter { it.startsWith("- ") }.map { it.split(' ')[2] } shouldBe
                listOf("local#X", "local#W", "local#A")
        }

        "without statements the counts are zero and the text has no statement line" {
            val answer = call(FakeVerify(satisfied))
            statements(answer) shouldBe listOf(0, 0, 0)
            answer.text() shouldNotContain "Statements"
        }

        "a long reason does not cut off the waiver line" {
            val waived =
                result(
                    RuleStatus.VIOLATED,
                    reason = "r".repeat(3000),
                    waiver = Waiver("kept", "me", LocalDate.of(2026, 1, 1)),
                )
            call(FakeVerify(judged(listOf(waived)))).text() shouldContain
                "\n  waived by me on 2026-01-01, no end date: kept\n"
        }

        "the statement counts stay when the report is left out" {
            val many =
                List(900) { result(RuleStatus.NOT_CHECKED, "local#N$it", "ü€".repeat(100)) } +
                    attested(LocalDate.of(2026, 1, 1))
            val answer = call(FakeVerify(judged(many)))
            answer.structuredContent!!["reportOmitted"]!!.jsonPrimitive.boolean shouldBe true
            statements(answer) shouldBe listOf(0, 0, 1)
        }

        "a local path in a waiver reason refuses the report" {
            val waived =
                result(RuleStatus.VIOLATED, waiver = Waiver("see $root/x", "me", LocalDate.of(2026, 1, 1)))
            val answer = call(FakeVerify(judged(listOf(waived))))
            answer.string("errorKind") shouldBe "report_error"
            answer.everything() shouldNotContain root.fileName.toString()
        }

        "failure texts carry no path of this computer" {
            val texts =
                listOf(
                    "cannot open /Users/x y/a.txt",
                    "cannot open '/Users/x y/Zweites Gehirn/a.txt' today",
                    "cannot open C:\\Users\\someone\\a.txt",
                    "cannot open C:/Users/someone/a.txt",
                    "cannot open \\\\fileserver\\share\\a.txt",
                    "cannot open file:/Users/someone/a.txt",
                    "cannot open file:///Users/someone/a.txt",
                    "path=$root/sub/a.txt",
                    "home:${System.getProperty("user.home")}/a.txt",
                )
            for (text in texts) {
                val fake =
                    FakeVerify {
                        VerifyRunResponse.Failed(VerifyFailureKind.SCRIPT_FAILED, text, "KSTEP-S-003", listOf(text))
                    }
                val answer = call(fake)
                answer.isError shouldBe true
                answer.string("code") shouldBe "KSTEP-S-003"
                answer.everything() shouldContain "<path>"
                for (secret in listOf("Users", "someone", "Gehirn", "fileserver", "a.txt", root.toString())) {
                    answer.everything() shouldNotContain secret
                }
            }
        }

        "units, URLs, relative paths and comments are not paths; a foreign code is dropped" {
            val text = "speed mm/s at https://example.org/a/b in sub/dir/a.txt // note"
            val answer = call(FakeVerify { VerifyRunResponse.Failed(VerifyFailureKind.INPUT_ERROR, text, "/etc/x") })
            answer.string("message") shouldBe text
            answer.string("code") shouldBe null
        }

        "a report that holds a local path is refused without showing it" {
            val results = listOf(result(RuleStatus.NOT_CHECKED, reason = "see $root/data.json"))
            val answer = call(FakeVerify(judged(results)))
            answer.isError shouldBe true
            answer.string("errorKind") shouldBe "report_error"
            answer.everything() shouldNotContain root.fileName.toString()
        }

        "a report of another day or script is refused" {
            val other =
                FakeVerify { request ->
                    judged(listOf(result(RuleStatus.SATISFIED)))(request.copy(asOf = request.asOf.plusDays(1)))
                }
            call(other).string("errorKind") shouldBe "invalid_result"
            val renamed =
                FakeVerify { request ->
                    judged(listOf(result(RuleStatus.SATISFIED)))(
                        request.copy(scriptPath = request.scriptPath.resolveSibling("b.kstep.kts")),
                    )
                }
            call(renamed).string("errorKind") shouldBe "invalid_result"
        }

        "a throwing runner is an internal error" {
            val answer = call(FakeVerify { error("boom /Users/secret/x") })
            answer.string("errorKind") shouldBe "internal_error"
            answer.everything() shouldNotContain "secret"
        }

        "the server runs one verify at a time".config(timeout = 60.seconds) {
            val running = AtomicInteger()
            val highest = AtomicInteger()
            val runner =
                VerifyRunner { request ->
                    highest.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    delay(200)
                    running.decrementAndGet()
                    satisfied(request)
                }
            val server =
                dev.kstep.mcp.buildServer(
                    dev.kstep.mcp.EntityStore(),
                    dev.kstep.mcp.McpCapabilities(verifyRunner = runner),
                )
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "verify-serial-test", version = "test"))
            client.connect(clientTransport)
            // the server's working folder is the module folder of the test run
            val script = Files.createTempFile(Path.of("build").toAbsolutePath(), "serial", ".kstep.kts")
            try {
                val args =
                    mapOf(
                        "path" to
                            Path
                                .of("")
                                .toRealPath()
                                .relativize(script.toRealPath())
                                .toString(),
                    )
                coroutineScope {
                    val a = async { client.callTool("verify", args)!! }
                    val b = async { client.callTool("verify", args)!! }
                    a.await().isError shouldBe null
                    b.await().isError shouldBe null
                }
                highest.get() shouldBe 1
            } finally {
                Files.deleteIfExists(script)
            }
        }
    })
