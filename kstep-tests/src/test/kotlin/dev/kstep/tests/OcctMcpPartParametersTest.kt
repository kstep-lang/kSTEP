package dev.kstep.tests

import dev.kstep.cli.McpScriptRunner
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.mcp.tools.registerParameterTools
import dev.kstep.script.FeatureOutcome
import dev.kstep.script.KStepPartCodes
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.time.Duration.Companion.seconds

private val plateScript =
    """
    stepFile(fileName = "plate.step") {
        part("PLT-001", "plate") {
            val width by param(80.0, range = 40.0..200.0)
            val holeCount by param(1, range = 1..3)
            var blank = OcctKernel.makeBox(width, 40.0, 5.0)
            try {
                feature("caught") { error("not here") }
            } catch (_: IllegalStateException) {
            }
            feature("drill") {
                for (i in 1..holeCount) {
                    val drill =
                        OcctKernel.makeCylinder(3.0, 7.0, i * width / (holeCount + 1), 20.0, -1.0, 0.0, 0.0, 1.0)
                    blank = OcctKernel.cut(blank, drill)
                }
            }
            result(blank)
        }
    }
    """.trimIndent()

private val umlautScript =
    """
    stepFile(fileName = "u.step") {
        part("Teil.1-\u00e4", "plate") {
            val w by param(10.0, range = 1.0..50.0)
            result(OcctKernel.makeBox(w, 10.0, 10.0))
        }
    }
    """.trimIndent()

private val steelScript =
    """
    stepFile(fileName = "s.step") {
        part("S", "block") {
            val width by param(100.0, range = 10.0..500.0)
            material("Steel S235", 7850.0)
            result(OcctKernel.makeBox(width, 50.0, 10.0))
        }
    }
    """.trimIndent()

private fun CallToolResult.massKg(): Double =
    structuredContent!!["parts"]!!
        .jsonArray
        .single()
        .jsonObject["massKg"]!!
        .jsonPrimitive.double

private fun volumeOfPlate(
    width: Double,
    holes: Int,
): Double = width * 40.0 * 5.0 - holes * PI * 9.0 * 5.0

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
    val client = Client(clientInfo = Implementation(name = "occt-parameter-test", version = "test"))
    client.connect(clientTransport)
    return client
}

private fun CallToolResult.parameters(): Map<String, JsonObject> =
    structuredContent!!["parts"]!!
        .jsonArray
        .flatMap { it.jsonObject["parameters"]!!.jsonArray }
        .map { it.jsonObject }
        .associateBy { it["key"]!!.jsonPrimitive.content }

/** `list_parameters` and `set_parameters` (ADR-0193) with the real worker and real geometry. */
class OcctMcpPartParametersTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val root = Files.createTempDirectory("kstep-mcp-occt-params").toRealPath()
        Files.writeString(root.resolve("plate.kstep.kts"), plateScript)
        Files.writeString(root.resolve("u.kstep.kts"), umlautScript)
        Files.writeString(root.resolve("s.kstep.kts"), steelScript)

        suspend fun call(
            tool: String,
            file: String,
            values: String? = null,
        ): CallToolResult {
            val extra = values?.let { ""","values":$it""" }.orEmpty()
            val arguments = Json.parseToJsonElement("""{"script":"$file"$extra}""").jsonObject
            return clientFor(root).callTool(tool, arguments)!!
        }

        fun CallToolResult.volume(): Double =
            structuredContent!!["measurements"]!!
                .jsonObject["totals"]!!
                .jsonObject["volume"]!!
                .jsonPrimitive.double

        "list, set and list again: nothing is kept".config(enabled = available, timeout = limit) {
            val listed = call("list_parameters", "plate.kstep.kts")
            listed.parameters().getValue("PLT-001.width")["value"] shouldBe JsonPrimitive(80.0)
            listed.parameters().getValue("PLT-001.holeCount")["value"] shouldBe JsonPrimitive(1)
            val features =
                listed.structuredContent!!["parts"]!!
                    .jsonArray
                    .single()
                    .jsonObject["features"]!!
                    .jsonArray
                    .map { it.jsonObject["outcome"]!!.jsonPrimitive.content }
            features shouldBe listOf("failed", "ok")

            val changed = call("set_parameters", "plate.kstep.kts", """{"PLT-001.width":120,"PLT-001.holeCount":2}""")
            changed.isError shouldBe null
            changed.volume() shouldBe (volumeOfPlate(120.0, 2) plusOrMinus 1e-6)
            changed.parameters().getValue("PLT-001.width")["overridden"] shouldBe JsonPrimitive(true)

            val again = call("list_parameters", "plate.kstep.kts")
            again.parameters().getValue("PLT-001.width")["value"] shouldBe JsonPrimitive(80.0)
            again.parameters().getValue("PLT-001.width")["overridden"] shouldBe JsonPrimitive(false)
            Files.readString(root.resolve("plate.kstep.kts")) shouldBe plateScript
        }

        "list_parameters and set_parameters report the mass".config(enabled = available, timeout = limit) {
            // list_parameters runs without measurement; the mass does not depend on it (ADR-0194).
            call("list_parameters", "s.kstep.kts").massKg() shouldBe (0.3925 plusOrMinus 1e-9)
            call("set_parameters", "s.kstep.kts", """{"S.width":200}""").massKg() shouldBe (0.785 plusOrMinus 1e-9)
        }

        "the host codes of real overrides".config(enabled = available, timeout = limit) {
            for ((values, code) in listOf(
                """{"PLT-001.depth":1}""" to KStepPartCodes.UNKNOWN_PARAMETER,
                """{"PLT-001.holeCount":1.5}""" to KStepPartCodes.PARAMETER_TYPE,
                """{"PLT-001.width":500}""" to KStepPartCodes.PARAMETER_RANGE,
            )) {
                val result = call("set_parameters", "plate.kstep.kts", values)
                result.isError shouldBe true
                result.structuredContent!!["code"]!!.jsonPrimitive.content shouldBe code
                result.structuredContent!!["errorKind"]!!.jsonPrimitive.content shouldBe "parameter_error"
            }
        }

        "a part id with a dot and an umlaut works from the reported key".config(enabled = available, timeout = limit) {
            val key =
                call("list_parameters", "u.kstep.kts")
                    .parameters()
                    .keys
                    .single()
            key shouldBe "Teil.1-\u00e4.w"
            val result = call("set_parameters", "u.kstep.kts", """{"$key":20}""")
            result.isError shouldBe null
            result.volume() shouldBe (2000.0 plusOrMinus 1e-6)
        }

        "the model lists the finished parts and their features".config(enabled = available, timeout = limit) {
            val model =
                KStepScriptHost
                    .eval(plateScript, "plate.kstep.kts")
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model
            val part = model.parts.single()
            part.id shouldBe "PLT-001"
            part.name shouldBe "plate"
            part.features.map { it.name } shouldBe listOf("caught", "drill")
            part.features
                .first()
                .outcome
                .shouldBeInstanceOf<FeatureOutcome.Failed>()
        }

        "set_parameters on a part fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = limit,
        ) {
            val result = call("set_parameters", "plate.kstep.kts", """{"PLT-001.width":120}""")
            result.isError shouldBe true
            result.structuredContent!!["message"]!!.jsonPrimitive.content shouldContain "OCCT"
        }
    })
