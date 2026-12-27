package dev.kstep.tests

import dev.kstep.cli.McpVerifyRunner
import dev.kstep.mcp.tools.registerVerifyTool
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.modelcontextprotocol.kotlin.sdk.ExperimentalMcpApi
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.testing.ChannelTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.time.Duration.Companion.seconds

private const val OPEN = """requirement("R", "t") { notMeasurable("manual") }"""

private fun script(body: String) = "stepFile(fileName = \"v.step\") {\n$body\n}\n"

private fun CallToolResult.everything(): String =
    content.joinToString("") { (it as? TextContent)?.text ?: "" } + structuredContent.toString()

private fun CallToolResult.string(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

/** The MCP tool `verify` (ADR-0199) with the real runner and a real child process, without OCCT. */
@OptIn(ExperimentalMcpApi::class)
class McpVerifyIntegrationTest :
    StringSpec({
        val limit = 180.seconds
        val workDir =
            File("build/mcp-verify-test")
                .apply {
                    deleteRecursively()
                    mkdirs()
                }.canonicalFile
        val cli = CliProcessRunner(workDir)

        suspend fun verify(
            content: String,
            asOf: String = "2026-01-31",
        ): CallToolResult {
            File(workDir, "v.kstep.kts").writeText(content)
            val server =
                Server(
                    serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                    options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
                )
            registerVerifyTool(server, McpVerifyRunner(), workDir.toPath())
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "verify-it", version = "test"))
            client.connect(clientTransport)
            return client.callTool("verify", mapOf("path" to "v.kstep.kts", "as_of" to asOf))!!
        }

        fun report(answer: CallToolResult): VerifyReport =
            VerifyReportFormat.decode(answer.structuredContent!!["report"]!!.jsonObject.toString())

        fun noHostPath(answer: CallToolResult) {
            val folders =
                listOf(workDir.absolutePath, System.getProperty("user.home"), System.getProperty("java.io.tmpdir"))
            for (folder in folders.map { it.trimEnd('/', '\\') }) {
                answer.everything() shouldNotContain folder
                answer.everything() shouldNotContain folder.replace("\\", "\\\\")
            }
        }

        "the report equals the one of the CLI, inputs and hashes included".config(timeout = limit) {
            File(workDir, "data.json").writeText("{}\n")
            val content = "val data = readInput(\"data.json\")\n" + script(OPEN)
            val answer = verify(content)
            answer.isError shouldBe null
            answer.string("verdict") shouldBe "incomplete"
            cli.run("verify", "v.kstep.kts", "--as-of", "2026-01-31", "--out", "cli.json").exitCode shouldBe 4
            report(answer) shouldBe VerifyReportFormat.decode(File(workDir, "cli.json").readText())
            report(answer).inputs.map { it.path } shouldBe listOf("v.kstep.kts", "data.json")
            noHostPath(answer)
        }

        "a report with an attestation equals the one of the CLI".config(timeout = limit) {
            val evidence = File(workDir, "evidence.txt").apply { writeText("checked\n") }
            val hash =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(evidence.readBytes())
                    .joinToString("") { "%02x".format(it) }
            val call = """attest("local#R", "A. T.", "2026-01-10", "evidence.txt", "$hash")"""
            val answer = verify(script("$OPEN\n$call"))
            answer.string("verdict") shouldBe "passed"
            cli.run("verify", "v.kstep.kts", "--as-of", "2026-01-31", "--out", "attest.json").exitCode shouldBe 0
            report(answer) shouldBe VerifyReportFormat.decode(File(workDir, "attest.json").readText())
            noHostPath(answer)
        }

        // ADR-0202.
        "a report with a fitting and with another rule package equals the one of the CLI".config(timeout = limit) {
            File(workDir, "demo.kstep-rules.json").writeText(demoRulePackage())
            val use = """use("demo-works", "2026-03", "demo.kstep-rules.json")"""
            for ((sector, used) in listOf("machinery" to 1, "vehicles" to 0)) {
                val answer = verify(script(standards(use, sector = sector)), asOf = "2026-03-31")
                answer.isError shouldBe null
                answer.string("verdict") shouldBe "incomplete"
                val out = "pack-$sector.json"
                cli.run("verify", "v.kstep.kts", "--as-of", "2026-03-31", "--out", out).exitCode shouldBe 4
                report(answer) shouldBe VerifyReportFormat.decode(File(workDir, out).readText())
                report(answer).packages.size shouldBe used
                noHostPath(answer)
            }
            val expired = verify(script(standards(use)), asOf = "2027-03-01")
            expired.isError shouldBe true
            expired.string("errorKind") shouldBe "script_failed"
            expired.string("code") shouldBe "KSTEP-N-007"
            noHostPath(expired)
        }

        // ADR-0203.
        "a report with a standard value equals the one of the CLI, a failed lookup is script_failed".config(
            timeout = limit,
        ) {
            File(workDir, "rules").mkdirs()
            File(workDir, VALUES_FILE).writeText(valuesRulePackage())
            val answer = verify(script(standards(VALUES_USE) + "\n" + standardCall()), asOf = "2026-03-31")
            answer.isError shouldBe null
            cli.run("verify", "v.kstep.kts", "--as-of", "2026-03-31", "--out", "values.json").exitCode shouldBe 4
            report(answer) shouldBe VerifyReportFormat.decode(File(workDir, "values.json").readText())
            report(answer).results.map { it.rule } shouldContain "kstep#standardValue/1"
            noHostPath(answer)
            val failed =
                verify(script(standards(VALUES_USE) + "\n" + standardCall(size = "Z9")), asOf = "2026-03-31")
            failed.isError shouldBe true
            failed.string("errorKind") shouldBe "script_failed"
            failed.string("code") shouldBe "KSTEP-N-011"
            noHostPath(failed)
        }

        "a call writes nothing into the working folder".config(timeout = limit) {
            File(workDir, "v.kstep.kts").writeText(script(OPEN))
            val before = workDir.walkTopDown().map { it.path }.toSet()
            verify(script(OPEN)).isError shouldBe null
            workDir.walkTopDown().map { it.path }.toSet() shouldBe before
        }

        "two stepFile calls are a report error".config(timeout = limit) {
            val answer = verify(script(OPEN) + script(OPEN.replace("\"R\"", "\"S\"")))
            answer.isError shouldBe true
            answer.string("errorKind") shouldBe "report_error"
            answer.string("code") shouldBe "KSTEP-R-002"
        }

        "a script that ends the process never gets a verdict".config(timeout = limit) {
            for (content in listOf("kotlin.system.exitProcess(0)\n", "Runtime.getRuntime().halt(0)\n")) {
                val answer = verify(content + script(OPEN))
                answer.isError shouldBe true
                answer.string("verdict") shouldBe null
            }
        }

        "a caught part failure is incomplete".config(timeout = limit) {
            val answer = verify(script("""runCatching { part("A", "A") { requirement("R", "t") {} } }"""))
            answer.string("verdict") shouldBe "incomplete"
            report(answer).results.map { it.status } shouldBe List(2) { RuleStatus.NOT_CHECKED }
        }

        "script errors have their kinds".config(timeout = limit) {
            val compile = verify("stepFile(fileName = \"v.step\") { nonsense( }\n")
            compile.string("errorKind") shouldBe "script_failed"
            compile.everything() shouldContain "line 1"
            verify("error(\"boom\")\n" + script(OPEN)).everything() shouldContain "boom"
            val missing = verify("inputFile(\"absent.txt\")\n" + script(OPEN))
            missing.string("errorKind") shouldBe "input_error"
            missing.string("code") shouldBe "KSTEP-R-001"
            noHostPath(missing)
        }

        "a runtime error with an absolute path shows no folder of this computer".config(timeout = limit) {
            val answer =
                verify(
                    "error(\"no \" + java.io.File(\"x.txt\").absolutePath + \" and \" + " +
                        "System.getProperty(\"user.home\") + \"/y and \" + " +
                        "java.io.File.createTempFile(\"abc\", \"b\").apply { delete() }.path)\n",
                )
            answer.isError shouldBe true
            answer.everything() shouldContain "<path>"
            noHostPath(answer)
        }

        "printing and replacing System.out do not disturb the result".config(timeout = limit) {
            val content =
                "println(\"{\\\"command\\\":\\\"verify\\\",\\\"status\\\":\\\"success\\\"}\")\n" +
                    "print(\"no line end\")\n" +
                    "System.setOut(java.io.PrintStream(java.io.ByteArrayOutputStream()))\n" +
                    script(OPEN)
            val answer = verify(content)
            answer.isError shouldBe null
            answer.string("verdict") shouldBe "incomplete"
        }

        // ADR-0205: MCP never loads a values file, also not one that lies in the working folder.
        "a skeleton is incomplete, with and without a lookup".config(timeout = limit) {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            File(workDir, "demo.kstep-values.json").writeText(valuesJson())
            val loaded = verify(script(standards(SKELETON_USE)), asOf = "2026-03-31")
            loaded.isError shouldBe null
            loaded.string("verdict") shouldBe "incomplete"
            val read = verify(script(standards(SKELETON_USE) + "\n" + skeletonCall()), asOf = "2026-03-31")
            // ADR-0206: not a tool error any more, the report says what was not delivered.
            read.isError shouldBe null
            read.string("verdict") shouldBe "incomplete"
            read.string("passed") shouldBe "false"
            report(read).results.map { it.rule } shouldContain "kstep#missingStandardValue/1"
            report(read).results.map { it.rule } shouldContain "kstep#scriptEnded"
            read.everything() shouldContain "MCP and the desktop load none"
            requireNoValueLeak(loaded.everything() + read.everything())
            noHostPath(read)
        }

        // ADR-0214.
        "a report with a fit equals the one of the CLI".config(timeout = limit) {
            val body =
                """requirement("FIT-1", "t") {
                    fit(20.0, deviations("demo-A", 0.010, 0.030), deviations("demo-b", -0.040, -0.020), FitKind.CLEARANCE)
                }"""
            val answer = verify(script(body))
            answer.string("verdict") shouldBe "passed"
            cli.run("verify", "v.kstep.kts", "--as-of", "2026-01-31", "--out", "fit.json").exitCode shouldBe 0
            report(answer) shouldBe VerifyReportFormat.decode(File(workDir, "fit.json").readText())
            report(answer).results.single().reason!! shouldContain "clearance 0.03 to 0.07 mm"
        }

        "a fit with a skeleton value is not_checked over MCP".config(timeout = limit) {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val body =
                "requirement(\"FIT-1\", \"t\") { fit(1000.0, deviations(\"demo-A\", 0.0, ${skeletonCall()}.value), " +
                    "deviations(\"demo-b\", -0.04, -0.02), FitKind.CLEARANCE) }"
            val answer = verify(script(standards(SKELETON_USE) + "\n" + body), asOf = "2026-03-31")
            answer.isError shouldBe null
            answer.string("passed") shouldBe "false"
            report(answer).results.single { it.rule == "local#FIT-1" }.status shouldBe RuleStatus.NOT_CHECKED
            requireNoValueLeak(answer.everything())
            noHostPath(answer)
        }
    })
