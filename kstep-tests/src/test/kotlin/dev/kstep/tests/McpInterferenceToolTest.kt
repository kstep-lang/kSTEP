package dev.kstep.tests

import dev.kstep.geometry.UndeterminedReason
import dev.kstep.mcp.EntityStore
import dev.kstep.mcp.InterferenceCheckRunner
import dev.kstep.mcp.InterferenceFailureKind
import dev.kstep.mcp.InterferenceRunRequest
import dev.kstep.mcp.InterferenceRunResponse
import dev.kstep.mcp.McpCapabilities
import dev.kstep.mcp.buildServer
import dev.kstep.mcp.tools.registerInterferenceTool
import dev.kstep.shape.AssemblyInterference
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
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
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private const val LIMIT_BYTES = 64 * 1024

private class FakeCheck(
    var answer: (InterferenceRunRequest) -> InterferenceRunResponse,
) : InterferenceCheckRunner {
    val requests = mutableListOf<InterferenceRunRequest>()

    override suspend fun check(request: InterferenceRunRequest): InterferenceRunResponse {
        requests += request
        return answer(request)
    }
}

private fun checked(document: JsonObject) = FakeCheck { InterferenceRunResponse.Checked(document) }

@OptIn(ExperimentalSerializationApi::class)
private fun n(text: String): JsonElement = JsonUnquotedLiteral(text)

private fun s(value: String): JsonElement = JsonPrimitive(value)

private fun i(value: Number): JsonElement = JsonPrimitive(value)

private fun instance(
    index: Int,
    path: String = "U-$index",
    partNumber: String = "P-$index",
): JsonObject =
    buildJsonObject {
        put("index", index)
        put("path", path)
        put("partNumber", partNumber)
    }

private fun pair(
    first: Int,
    second: Int,
    state: String,
    finding: Boolean = state == "overlap",
    volume: String? = null,
    distance: String? = null,
    reason: String? = null,
): JsonObject =
    buildJsonObject {
        put("first", first)
        put("second", second)
        put("state", state)
        put("finding", finding)
        put("volumeMm3", volume?.let { n(it) } ?: JsonNull)
        put("distanceMm", distance?.let { n(it) } ?: JsonNull)
        put("reason", reason)
    }

private fun contact(
    first: Int = 1,
    second: Int = 2,
    finding: Boolean = false,
) = pair(first, second, "contact", finding)

private fun separate(
    distance: String,
    finding: Boolean = false,
    first: Int = 1,
    second: Int = 3,
) = pair(first, second, "separate", finding, distance = distance)

private fun unchecked(
    label: String = "U-G",
    partNumber: String? = "VIS-900",
    reason: String = "no_shape",
): JsonObject =
    buildJsonObject {
        put("label", label)
        put("partNumber", partNumber)
        put("reason", reason)
    }

/** A report like `kstep interference --format json`; the verdict follows from the entries unless it is given. */
private fun report(
    instances: List<JsonObject> = (1..3).map { instance(it) },
    pairs: List<JsonObject> = listOf(contact(), separate("5.0")),
    parts: List<JsonObject> = emptyList(),
    clearance: String = "0.0",
    boxSeparated: Int? = null,
    pairCount: Int? = null,
    verdict: String? = null,
    complete: Boolean? = null,
): JsonObject {
    val count = instances.size
    val separated = boxSeparated ?: (count * (count - 1) / 2 - pairs.size)
    val findings = pairs.any { it["finding"]!!.jsonPrimitive.content == "true" }
    val allChecked = parts.isEmpty() && pairs.none { it["state"]!!.jsonPrimitive.content == "not_checked" }
    val computed =
        when {
            findings -> "findings"
            !allChecked -> "incomplete"
            else -> "clear"
        }
    return buildJsonObject {
        put("schema", "interference-report/0")
        put("verdict", verdict ?: computed)
        put("complete", complete ?: allChecked)
        put("clearanceMm", n(clearance))
        put("contactToleranceMm", n("0.0001"))
        put("instanceCount", count)
        put("pairCount", pairCount ?: (pairs.size + separated))
        put("instances", JsonArray(instances))
        put("pairs", JsonArray(pairs))
        put("boxSeparatedPairs", separated)
        put("boxSeparatedMinimumMm", n(maxOf(10.0, clearance.toDouble()).toString()))
        put("uncheckedParts", JsonArray(parts))
    }
}

private fun findingsReport() = report(pairs = listOf(pair(1, 2, "overlap", volume = "64.0"), separate("5.0")))

private fun incompleteReport() = report(parts = listOf(unchecked()))

private fun JsonObject.with(vararg entries: Pair<String, JsonElement>) = JsonObject(this + entries)

private fun JsonObject.without(key: String) = JsonObject(this - key)

private fun JsonObject.first(
    key: String,
    change: (JsonObject) -> JsonObject,
): JsonObject {
    val list = this[key]!!.jsonArray
    return with(key to JsonArray(listOf(change(list[0].jsonObject)) + list.drop(1)))
}

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.string(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

private fun CallToolResult.everything(): String = text() + structuredContent.toString()

private fun CallToolResult.bytes(): Int =
    structuredContent.toString().toByteArray().size + JsonPrimitive(text()).toString().toByteArray().size

private fun CallToolResult.report(): JsonObject = structuredContent!!["report"]!!.jsonObject

@OptIn(ExperimentalMcpApi::class)
private suspend fun clientFor(
    runner: InterferenceCheckRunner,
    root: Path,
): Client {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerInterferenceTool(server, runner, root)
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "interference-test", version = "test"))
    client.connect(clientTransport)
    return client
}

/** The MCP tool `interference` (ADR-0216) against a fake runner: arguments, rebuild, verdict, paths and size rules. */
@OptIn(ExperimentalMcpApi::class)
class McpInterferenceToolTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-interference-tool").toRealPath()
        Files.writeString(root.resolve("a.kstep.kts"), "// a")
        Files.writeString(root.resolve("a.txt"), "x")
        Files.writeString(root.resolve("v.kstep-values.kstep.kts"), "{}")
        val outside = Files.createTempDirectory("kstep-mcp-interference-outside").toRealPath()
        val outsideScript = Files.writeString(outside.resolve("evil.kstep.kts"), "// evil")
        val symlinks =
            try {
                Files.createSymbolicLink(root.resolve("link.kstep.kts"), outsideScript)
                true
            } catch (_: Exception) {
                false
            }

        afterSpec {
            root.toFile().deleteRecursively()
            outside.toFile().deleteRecursively()
        }

        suspend fun call(
            fake: InterferenceCheckRunner,
            args: Map<String, Any?> = mapOf("path" to "a.kstep.kts"),
        ): CallToolResult = clientFor(fake, root).callTool("interference", args)!!

        suspend fun answerTo(
            document: JsonObject,
            clearance: Double? = null,
        ): CallToolResult =
            call(
                checked(document),
                mapOf("path" to "a.kstep.kts") + (clearance?.let { mapOf("clearance" to it) } ?: emptyMap()),
            )

        suspend fun rejected(
            document: JsonObject,
            clearance: Double? = null,
        ) {
            val answer = answerTo(document, clearance)
            withClue("$document ${answer.everything().take(400)}") {
                answer.isError shouldBe true
                answer.string("errorKind") shouldBe "invalid_result"
                answer.string("code") shouldBe "KSTEP-X-006"
                for (key in listOf("verdict", "complete", "report")) answer.structuredContent!![key] shouldBe null
                answer.everything() shouldNotContain "no interference found"
            }
        }

        "the schema has exactly path and clearance and the description warns first" {
            val tool = clientFor(checked(report()), root).listTools().tools.single()
            tool.inputSchema.properties!!
                .jsonObject.keys shouldBe setOf("path", "clearance")
            tool.description!! shouldStartWith "Executes the script as local code with your user rights."
            tool.description!!.lowercase() shouldNotContain "free"
            tool.description!! shouldNotContain "no interference found"
        }

        "bad arguments, foreign paths and values files never reach the runner" {
            val fake = checked(report())
            val ok = "a.kstep.kts"
            val bad =
                listOfNotNull(
                    mapOf("path" to ok, "out" to "r.json"),
                    mapOf("path" to ok, "format" to "json"),
                    mapOf("path" to ok, "standard_values" to "v.json"),
                    mapOf("path" to ok, "set" to "p.x=1"),
                    mapOf("path" to 1),
                    emptyMap<String, Any?>(),
                    mapOf("path" to outsideScript.toString()),
                    mapOf("path" to "../x.kstep.kts"),
                    mapOf("path" to "a.txt"),
                    mapOf("path" to "v.kstep-values.kstep.kts"),
                    mapOf("path" to "link.kstep.kts").takeIf { symlinks },
                    mapOf("path" to ok, "clearance" to "1"),
                    mapOf("path" to ok, "clearance" to true),
                    mapOf("path" to ok, "clearance" to null),
                    mapOf("path" to ok, "clearance" to -1),
                    mapOf("path" to ok, "clearance" to 1000001),
                    mapOf("path" to ok, "clearance" to n("1e999")),
                    mapOf("path" to ok, "clearance" to buildJsonObject { put("mm", 1) }),
                )
            for (args in bad) {
                val answer = call(fake, args)
                withClue("$args ${answer.everything()}") {
                    answer.isError shouldBe true
                    answer.string("errorKind") shouldBe "malformed_input"
                }
            }
            fake.requests.shouldBeEmpty()
        }

        "the clearance reaches the runner as given, 0 by default" {
            val given = listOf(null to 0.0, 0.0 to 0.0, -0.0 to 0.0, 0.5 to 0.5, 1e6 to 1e6)
            for ((value, expected) in given) {
                val fake = checked(report())
                call(fake, mapOf("path" to "a.kstep.kts") + (value?.let { mapOf("clearance" to it) } ?: emptyMap()))
                val request = fake.requests.single()
                request.clearanceMm.toString() shouldBe expected.toString()
                request.scriptPath shouldBe root.resolve("a.kstep.kts")
            }
        }

        "the three verdicts arrive unchanged, as results and not as errors" {
            val cases =
                listOf(
                    Triple(report(), "clear", "Verdict: clear - everything was checked, no interference found."),
                    Triple(findingsReport(), "findings", "Verdict: findings - 1 finding(s)."),
                    Triple(
                        incompleteReport(),
                        "incomplete",
                        "Verdict: incomplete - NOT clear: no finding, but 1 part(s) and 0 pair(s) were not checked.",
                    ),
                )
            for ((document, verdict, first) in cases) {
                val answer = answerTo(document)
                answer.isError shouldBe null
                answer.string("verdict") shouldBe verdict
                answer.string("complete") shouldBe (verdict != "incomplete").toString()
                answer.string("instanceCount") shouldBe "3"
                answer.string("pairCount") shouldBe "3"
                answer.report() shouldBe document
                answer.text().lines().first() shouldBe first
                answer.everything().lowercase() shouldNotContain "free"
                if (verdict != "clear") answer.everything() shouldNotContain "no interference found"
            }
        }

        "findings are listed first, then unchecked parts and pairs" {
            val document =
                report(
                    pairs =
                        listOf(
                            pair(1, 2, "not_checked", reason = "time_budget"),
                            pair(1, 3, "overlap", volume = "64.0"),
                            separate("0.0002", finding = false, first = 2, second = 3),
                        ),
                    parts = listOf(unchecked()),
                )
            val answer = answerTo(document)
            answer.string("findingCount") shouldBe "1"
            answer.string("notCheckedPairCount") shouldBe "1"
            answer.string("uncheckedPartCount") shouldBe "1"
            val lines = answer.text().lines()
            lines[0] shouldBe
                "Verdict: findings - 1 finding(s). The check is also incomplete: 1 part(s) and 1 pair(s) " +
                "were not checked."
            lines[1] shouldBe "Clearance 0.0 mm, 3 instances, 3 pairs."
            lines[2] shouldBe "- overlap: #1 U-1 (P-1) <-> #3 U-3 (P-3): volume 64.0 mm^3"
            lines[3] shouldBe "- not checked part: U-G (VIS-900): no_shape"
            lines[4] shouldBe "- not checked pair: #1 U-1 (P-1) <-> #2 U-2 (P-2): time_budget"
        }

        "unknown keys vanish on every level" {
            val extra = "zzz" to s("SECRET")
            val noisy =
                report(parts = listOf(unchecked()))
                    .with(extra)
                    .first("instances") { it.with(extra) }
                    .first("pairs") { it.with(extra) }
                    .first("uncheckedParts") { it.with(extra) }
            val answer = answerTo(noisy)
            answer.report() shouldBe incompleteReport()
            answer.everything() shouldNotContain "SECRET"
        }

        "a report that is not in the documented form is refused, whatever the rule it breaks" {
            val base = report()
            rejected(base.with("schema" to s("interference-report/1")))
            rejected(base.without("schema"))
            rejected(base, clearance = 0.5)
            rejected(base.with("clearanceMm" to s("0.0")))
            rejected(base.with("clearanceMm" to n("0")))
            rejected(base.with("contactToleranceMm" to n("0.001")))
            rejected(base.with("boxSeparatedMinimumMm" to n("11.0")))
            rejected(base.with("boxSeparatedMinimumMm" to n("1.0E1")))
            rejected(base.without("instances"))
            rejected(base.with("instanceCount" to i(0)))
            rejected(base.with("instanceCount" to i(2)))
            rejected(base.with("instanceCount" to s("3")))
            rejected(base.first("instances") { it.with("index" to i(2)) })
            rejected(base.first("instances") { it.with("path" to JsonNull) })
            rejected(base.first("instances") { it.with("partNumber" to i(1)) })
            rejected(base.first("instances") { it.without("partNumber") })
        }

        "a report of a position does not belong to a call of the tool and is refused" {
            val position =
                buildJsonObject {
                    put("joint", "slide")
                    put("value", 250.0)
                }
            rejected(report().with("position" to position))
        }

        "a pair that is not in the documented form is refused" {
            fun one(p: JsonObject) = report(pairs = listOf(p))
            rejected(one(pair(2, 2, "contact")))
            rejected(one(pair(2, 1, "contact")))
            rejected(one(pair(1, 4, "contact")))
            rejected(one(pair(0, 1, "contact")))
            rejected(report(pairs = listOf(separate("5.0"), contact())))
            rejected(report(pairs = listOf(contact(), contact())))
            rejected(one(pair(1, 2, "overlap", finding = false)))
            rejected(one(pair(1, 2, "overlap", distance = "1.0")))
            rejected(one(pair(1, 2, "overlap", reason = "x")))
            rejected(one(contact(finding = true)))
            rejected(report(pairs = listOf(contact(finding = false)), clearance = "0.5"), clearance = 0.5)
            rejected(one(pair(1, 2, "contact", volume = "1.0")))
            rejected(one(pair(1, 2, "separate")))
            rejected(one(separate("0.00001")))
            rejected(one(separate("5.0", finding = true)))
            rejected(one(pair(1, 2, "separate", distance = "5.0", volume = "1.0")))
            rejected(report(pairs = listOf(separate("2.0", finding = true)), clearance = "1.0"), clearance = 1.0)
            rejected(one(pair(1, 2, "not_checked", finding = true, reason = "time_budget")))
            rejected(one(pair(1, 2, "not_checked")))
            rejected(one(pair(1, 2, "not_checked", volume = "1.0", reason = "time_budget")))
            rejected(one(pair(1, 2, "touching")))
            rejected(report().first("pairs") { it.with("finding" to s("false")) })
            rejected(report().first("pairs") { it.without("volumeMm3") })
        }

        "counts and unchecked parts that do not add up are refused" {
            rejected(report().with("uncheckedParts" to JsonObject(emptyMap())))
            rejected(incompleteReport().first("uncheckedParts") { it.without("label") })
            rejected(incompleteReport().first("uncheckedParts") { it.with("partNumber" to i(1)) })
            rejected(incompleteReport().first("uncheckedParts") { it.without("reason") })
            rejected(report(parts = List(4097) { unchecked() }))
            rejected(report().with("boxSeparatedPairs" to n("-1")))
            rejected(report().with("pairCount" to i(2)))
            rejected(report().with("pairCount" to i(4)))
            rejected(report(boxSeparated = 2))
            // A pair that is missing without any unchecked part was lost silently.
            rejected(report(boxSeparated = 0))
        }

        "a verdict that does not follow from the entries is refused" {
            val clear = "clear"
            rejected(report(pairs = listOf(pair(1, 2, "overlap")), verdict = clear, complete = true))
            rejected(report(pairs = listOf(pair(1, 2, "not_checked", reason = "time_budget")), verdict = clear))
            rejected(report(parts = listOf(unchecked()), verdict = clear))
            rejected(report(boxSeparated = 0, verdict = clear))
            rejected(report(verdict = "findings"))
            rejected(report(verdict = "incomplete"))
            rejected(report(complete = false))
            rejected(incompleteReport().with("complete" to JsonPrimitive(true)))
            rejected(report(verdict = "fine"))
        }

        "a distance rounded just below a long clearance value is accepted, a really smaller one is not" {
            fun doc(distance: String) =
                report(
                    pairs = listOf(separate(distance)),
                    clearance = "1.00000005",
                )
            answerTo(doc("1.0"), clearance = 1.00000005).string("verdict") shouldBe "clear"
            rejected(report(pairs = listOf(separate("0.9")), clearance = "1.0"), clearance = 1.0)
        }

        "a report without a part may miss pairs when parts are unchecked" {
            val document = report(parts = listOf(unchecked()), boxSeparated = 0)
            answerTo(document).string("verdict") shouldBe "incomplete"
        }

        "unknown reasons read unknown, all known ones stay" {
            val known = UndeterminedReason.entries.map { it.id } + "time_budget"
            for (reason in known + "made up") {
                val answer = answerTo(report(pairs = listOf(pair(1, 2, "not_checked", reason = reason))))
                answer
                    .report()["pairs"]!!
                    .jsonArray[0]
                    .jsonObject["reason"]!!
                    .jsonPrimitive.content shouldBe if (reason in known) reason else "unknown"
            }
            val parts =
                listOf(
                    "no_shape",
                    "unsupported_usage",
                    "no_solid",
                    "invalid_shape",
                    "geometry_error",
                    "not_in_assembly",
                )
            for (reason in parts + "made up") {
                val answer = answerTo(report(parts = listOf(unchecked(partNumber = null, reason = reason))))
                val part = answer.report()["uncheckedParts"]!!.jsonArray[0].jsonObject
                part["partNumber"] shouldBe JsonNull
                part["reason"]!!.jsonPrimitive.content shouldBe if (reason in parts) reason else "unknown"
            }
        }

        "invisible characters and paths of this computer are removed" {
            val home = System.getProperty("user.home")
            val document =
                report(
                    instances =
                        listOf(
                            instance(1, path = "a\u200Bb\u0007c"),
                            instance(2, path = "$home/secret/a.step", partNumber = ""),
                            instance(3, path = "U-UNIT/U-KNOB1"),
                        ),
                    pairs = listOf(pair(1, 2, "overlap"), contact(1, 3)),
                    parts = listOf(unchecked(label = "/var/secret/x y", partNumber = "")),
                )
            val answer = answerTo(document)
            val instances = answer.report()["instances"]!!.jsonArray.map { it.jsonObject }
            instances[0]["path"]!!.jsonPrimitive.content shouldBe "a\uFFFDb\uFFFDc"
            instances[1]["partNumber"]!!.jsonPrimitive.content shouldBe ""
            instances[2]["path"]!!.jsonPrimitive.content shouldBe "U-UNIT/U-KNOB1"
            answer.everything() shouldNotContain home
            answer.everything() shouldNotContain "secret"
            answer.everything() shouldContain "<path>"
        }

        "a text that is too long leaves the report out and keeps the verdict and counts" {
            val long = "x".repeat(1025)
            for (document in listOf(
                findingsReport().first("instances") { it.with("path" to s(long)) },
                findingsReport().first("instances") { it.with("partNumber" to s("p".repeat(201))) },
                incompleteReport().first("uncheckedParts") { it.with("label" to s(long)) },
            )) {
                val answer = answerTo(document)
                answer.isError shouldBe null
                answer.string("verdict") shouldNotBe "clear"
                answer.string("instanceCount") shouldBe "3"
                answer.string("reportOmitted") shouldBe "true"
                answer.string("omittedReason") shouldBe "text_too_long"
                answer.structuredContent!!["report"] shouldBe null
                answer.structuredContent!!["reportBytes"] shouldBe null
                answer.text() shouldContain "kstep interference --format json"
                answer.everything() shouldNotContain long
                answer.text() shouldNotContain "--out"
            }
        }

        "a report that does not fit the answer is left out whole, at the exact limit" {
            val count = 256

            // [padding] characters spread over the paths of clear instances: the answer grows one byte per character.
            fun padded(padding: Int): JsonObject {
                var left = padding
                val instances =
                    (1..count).map {
                        val add = minOf(left, 1000)
                        left -= add
                        instance(it, path = "U" + "x".repeat(add))
                    }
                return report(instances = instances, pairs = emptyList())
            }

            var low = 0
            var high = count * 1000
            while (low < high) {
                val middle = (low + high + 1) / 2
                if (answerTo(padded(middle)).structuredContent!!["report"] != null) low = middle else high = middle - 1
            }
            val fits = answerTo(padded(low))
            fits.report() shouldBe padded(low)
            fits.bytes() shouldBe LIMIT_BYTES
            val over = answerTo(padded(low + 1))
            over.string("omittedReason") shouldBe "too_large"
            over.string("verdict") shouldBe "clear"
            over.string("reportBytes") shouldBe
                padded(low + 1)
                    .toString()
                    .toByteArray()
                    .size
                    .toString()
            over.structuredContent!!["report"] shouldBe null
            over.text() shouldContain "kstep interference --format json"
            over.bytes() shouldBeLessThanOrEqual LIMIT_BYTES
        }

        "the text lists whole lines within its limits, also with very long names" {
            val count = 64
            val instances = (1..count).map { instance(it, path = "\u20AC".repeat(1000) + it) }
            val pairs = (2..count).map { pair(1, it, "overlap", volume = "1.0") }
            val answer = answerTo(report(instances = instances, pairs = pairs))
            answer.isError shouldBe null
            answer.string("findingCount") shouldBe "63"
            val lines = answer.text().lines()
            val listed = lines.filter { it.startsWith("- ") }
            listed.all { it.endsWith("volume 1.0 mm^3") } shouldBe true
            listed.joinToString("\n").toByteArray().size shouldBeLessThanOrEqual 16 * 1024
            val rest = lines.single { it.startsWith("... and ") }
            rest shouldBe "... and ${63 - listed.size} more"
            answer.bytes() shouldBeLessThanOrEqual LIMIT_BYTES
            // Short names: at most 20 lines.
            val short = (1..count).map { instance(it) }
            val many = answerTo(report(instances = short, pairs = pairs))
            many.text().lines().count { it.startsWith("- ") } shouldBe 20
            many.text() shouldContain "... and 43 more"
        }

        "the limits are those of the check" {
            val most = AssemblyInterference.MAX_INSTANCES
            most shouldBe 256
            answerTo(report(instances = (1..most).map { instance(it) }, pairs = emptyList())).isError shouldBe null
            rejected(report(instances = (1..most + 1).map { instance(it) }, pairs = emptyList()))

            val exact = AssemblyInterference.MAX_EXACT_PAIRS
            val all = (1..100).flatMap { a -> (a + 1..100).map { b -> pair(a, b, "separate", distance = "5.0") } }
            val instances = (1..100).map { instance(it) }
            answerTo(report(instances = instances, pairs = all.take(exact))).isError shouldBe null
            rejected(report(instances = instances, pairs = all.take(exact + 1)))

            val near = AssemblyInterference.NEAR_DISTANCE_MM
            answerTo(report().with("boxSeparatedMinimumMm" to n(near.toString()))).isError shouldBe null
        }

        "every failure is a tool error without a verdict" {
            val codes =
                mapOf(
                    InterferenceFailureKind.SCRIPT_FAILED to null,
                    InterferenceFailureKind.INTERFERENCE_ERROR to "KSTEP-X-002",
                    InterferenceFailureKind.GEOMETRY_UNAVAILABLE to "KSTEP-X-004",
                    InterferenceFailureKind.TIMEOUT to "KSTEP-X-006",
                    InterferenceFailureKind.LIMIT_EXCEEDED to "KSTEP-X-005",
                    InterferenceFailureKind.WORKER_FAILED to "KSTEP-X-006",
                    InterferenceFailureKind.INVALID_RESULT to "KSTEP-X-006",
                )
            codes.keys shouldBe InterferenceFailureKind.entries.toSet()
            for ((kind, code) in codes) {
                val fake =
                    FakeCheck {
                        InterferenceRunResponse.Failed(kind, "no result in /Users/x/secret/s", code, listOf("d"))
                    }
                val answer = call(fake)
                answer.isError shouldBe true
                answer.string("errorKind") shouldBe kind.id
                answer.string("code") shouldBe code
                for (key in listOf("verdict", "complete", "report")) answer.structuredContent!![key] shouldBe null
                answer.everything() shouldNotContain "secret"
                answer.everything() shouldNotContain "no interference found"
                answer.everything().lowercase() shouldNotContain "free"
            }
        }

        "a throwing runner is an internal error" {
            val answer = call(FakeCheck { error("boom /Users/secret/x") })
            answer.string("errorKind") shouldBe "internal_error"
            answer.everything() shouldNotContain "secret"
        }

        "the server runs one check at a time".config(timeout = 60.seconds) {
            val running = AtomicInteger()
            val highest = AtomicInteger()
            val runner =
                InterferenceCheckRunner {
                    highest.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    delay(200)
                    running.decrementAndGet()
                    InterferenceRunResponse.Checked(report())
                }
            val server = buildServer(EntityStore(), McpCapabilities(interferenceRunner = runner))
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "interference-serial", version = "test"))
            client.connect(clientTransport)
            // the server's working folder is the module folder of the test run
            val script = Files.createTempFile(Path.of("build").toAbsolutePath(), "serial", ".kstep.kts")
            try {
                val args =
                    mapOf(
                        "path" to
                            Path
                                .of("")
                                .toAbsolutePath()
                                .toRealPath()
                                .relativize(script.toRealPath())
                                .toString(),
                    )
                coroutineScope {
                    val a = async { client.callTool("interference", args)!! }
                    val b = async { client.callTool("interference", args)!! }
                    a.await().isError shouldBe null
                    b.await().isError shouldBe null
                }
                highest.get() shouldBe 1
            } finally {
                Files.deleteIfExists(script)
            }
        }

        "a declared contact is read, shown and judged; an overlap stays a finding" {
            fun declared(pair: JsonObject) = pair.with("contactDeclared" to JsonPrimitive(true))
            val accepted =
                report(pairs = listOf(declared(contact(finding = false)), separate("5.0")), clearance = "2.0")
            val answer = call(checked(accepted), mapOf("path" to "a.kstep.kts", "clearance" to 2.0))
            answer.string("verdict") shouldBe "clear"
            answer.text() shouldContain "contact declared"
            answer
                .report()["pairs"]!!
                .jsonArray
                .first()
                .jsonObject["contactDeclared"] shouldBe JsonPrimitive(true)

            val overlap = pair(1, 2, "overlap", finding = false, volume = "1.0")
            rejected(report(pairs = listOf(declared(overlap), separate("5.0"))))
            rejected(report(pairs = listOf(contact().with("contactDeclared" to s("yes")), separate("5.0"))))
        }
    })
