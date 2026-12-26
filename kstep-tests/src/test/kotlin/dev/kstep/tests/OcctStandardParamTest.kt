package dev.kstep.tests

import dev.kstep.cli.McpScriptRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.tools.registerParameterTools
import dev.kstep.rules.report.RuleStatus
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

// A box whose edge `d` comes from the invented package: the value decides the geometry.
private fun boxScript(extra: String = "") =
    """
    |stepFile(fileName = "b.step") {
    |${standards(VALUES_USE)}
    |part("BOX", "box") {
    |val d by param(${standardCall()}, range = 5.0..20.0)
    |result(OcctKernel.makeBox(d, 10.0, 10.0))
    |$extra
    |}
    |export { step("b.step")
    |stl("b.stl") }
    |}
    """.trimMargin() + "\n"

@OptIn(ExperimentalMcpApi::class)
private suspend fun clientFor(root: Path): Client {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerParameterTools(server, McpScriptRunner(), root)
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "standard-test", version = "test"))
    client.connect(clientTransport)
    return client
}

/** ADR-0203 with real geometry. */
@OptIn(ExperimentalMcpApi::class)
class OcctStandardParamTest :
    StringSpec({
        val limit = 180.seconds
        val available = OcctKernel.availability() is OcctAvailability.Available
        val workDir = Files.createTempDirectory("kstep-occt-values").toFile()
        File(workDir, "rules").mkdirs()
        File(workDir, VALUES_FILE).writeText(valuesRulePackage())
        File(workDir, "box.kstep.kts").writeText(boxScript())
        val cli = CliProcessRunner(workDir)
        val day = LocalDate.of(2026, 6, 1)

        afterSpec { workDir.deleteRecursively() }

        fun eval(
            source: String,
            parameters: Map<String, Double> = emptyMap(),
        ) = KStepScriptHost
            .evalRecording(source, "box.kstep.kts", workDir, parameters, day)
            .outcome
            .shouldBeInstanceOf<KStepScriptOutcome.Success>()
            .model

        "the table value decides the geometry, an override deviates".config(enabled = available, timeout = limit) {
            val standard = eval(boxScript())
            val overridden = eval(boxScript(), mapOf("BOX.d" to 15.0))
            try {
                standard.shapes
                    .single()
                    .shape.measurement.volume shouldBe (1250.0 plusOrMinus 1e-6)
                overridden.shapes
                    .single()
                    .shape.measurement.volume shouldBe (1500.0 plusOrMinus 1e-6)
                standard.ruleResults.none { it.rule.startsWith("kstep#standardDeviation/") } shouldBe true
                val deviation = overridden.ruleResults.single { it.rule == "kstep#standardDeviation/1" }
                deviation.status shouldBe RuleStatus.VIOLATED
                deviation.subject.id shouldBe "BOX.d"
                overridden.parameters.single().deviates shouldBe true
            } finally {
                (standard.shapes + overridden.shapes).forEach { it.shape.close() }
            }
        }

        "export --set reports the deviation in text and JSON".config(enabled = available, timeout = limit) {
            val text = cli.run("export", "box.kstep.kts", "--out", "box.step", "--set", "BOX.d=15")
            text.exitCode shouldBe 0
            text.stdout shouldContain
                "Deviation: BOX.d = 15.0 mm, standard 12.5 mm from demo-values@2026-03#demo-holes"
            val json =
                cli.run("export", "box.kstep.kts", "--out", "box.step", "--set", "BOX.d=15", "--output", "json")
            val standards = Json.parseToJsonElement(json.stdout.trim()).jsonObject["standards"]!!.jsonObject
            standards["deviationCount"]!!.jsonPrimitive.content shouldBe "1"
            standards["deviations"]!!
                .jsonArray
                .single()
                .jsonObject["key"]!!
                .jsonPrimitive.content shouldBe "BOX.d"
        }

        "export --target reports the deviation of the first evaluation".config(enabled = available, timeout = limit) {
            File(workDir, "out").mkdirs()
            val result =
                cli.run(
                    "export",
                    "box.kstep.kts",
                    "--all-targets",
                    "--out-dir",
                    "out",
                    "--set",
                    "BOX.d=15",
                    "--force",
                    "--output",
                    "json",
                )
            result.exitCode shouldBe 0
            val standards = Json.parseToJsonElement(result.stdout.trim()).jsonObject["standards"]!!.jsonObject
            standards["deviationCount"]!!.jsonPrimitive.content shouldBe "1"
            val text =
                cli.run("export", "box.kstep.kts", "--all-targets", "--out-dir", "out", "--set", "BOX.d=15", "--force")
            text.stdout shouldContain "Deviation: BOX.d = 15.0 mm"
        }

        "set_parameters shows deviates and deviatesFromStandard".config(enabled = available, timeout = limit) {
            val client = clientFor(workDir.toPath())
            val arguments =
                JsonObject(
                    mapOf(
                        "script" to JsonPrimitive("box.kstep.kts"),
                        "values" to JsonObject(mapOf("BOX.d" to JsonPrimitive(15))),
                    ),
                )
            val answer = client.callTool("set_parameters", arguments) as CallToolResult
            val content = answer.structuredContent!!
            content["changed"]!!
                .jsonArray
                .single()
                .jsonObject["deviatesFromStandard"]!!
                .jsonPrimitive.content shouldBe "true"
            val parameter =
                content["parts"]!!
                    .jsonArray
                    .single()
                    .jsonObject["parameters"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            parameter["deviates"]!!.jsonPrimitive.content shouldBe "true"
            parameter["standard"]!!.jsonObject["package"]!!.jsonPrimitive.content shouldBe "demo-values"
            (answer.content.single() as TextContent).text!! shouldContain "DEVIATES"
            client.close()
        }

        "verify with a fulfilled requirement still passes".config(enabled = available, timeout = limit) {
            val requirement = "requirement(\"R\", \"small\") { volume() lessOrEqual 2000.0 }"
            File(workDir, "verify.kstep.kts").writeText(boxScript(requirement))
            val result = cli.run("verify", "verify.kstep.kts", "--as-of", "2026-06-01")
            result.exitCode shouldBe 0
            result.stdout shouldContain "kstep#standardValue/1"
        }
    })
