package dev.kstep.tests

import dev.kstep.geometry.UndeterminedReason
import dev.kstep.mcp.EntityStore
import dev.kstep.mcp.JointListResponse
import dev.kstep.mcp.McpCapabilities
import dev.kstep.mcp.MotionCheckRunner
import dev.kstep.mcp.MotionFailureKind
import dev.kstep.mcp.MotionRunRequest
import dev.kstep.mcp.MotionRunResponse
import dev.kstep.mcp.buildServer
import dev.kstep.mcp.tools.registerJointListTool
import dev.kstep.mcp.tools.registerMotionTool
import dev.kstep.shape.AssemblyInterference
import dev.kstep.shape.kinematics.KinematicsLimits
import dev.kstep.shape.kinematics.TravelProof
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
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

private class FakeMotion(
    var answer: (MotionRunRequest) -> MotionRunResponse,
) : MotionCheckRunner {
    val requests = mutableListOf<MotionRunRequest>()
    val listed = mutableListOf<Path>()
    var list: (Path) -> JointListResponse = { JointListResponse.Failed(MotionFailureKind.WORKER_FAILED, "unused") }

    override suspend fun joints(scriptPath: Path): JointListResponse {
        listed.add(scriptPath)
        return list(scriptPath)
    }

    override suspend fun check(request: MotionRunRequest): MotionRunResponse {
        requests += request
        return answer(request)
    }
}

private fun checked(document: JsonObject) = FakeMotion { MotionRunResponse.Checked(document) }

@OptIn(ExperimentalSerializationApi::class)
private fun num(text: String): JsonElement = JsonUnquotedLiteral(text)

private fun str(value: String): JsonElement = JsonPrimitive(value)

private fun int(value: Number): JsonElement = JsonPrimitive(value)

private fun bool(value: Boolean): JsonElement = JsonPrimitive(value)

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
    declared: Boolean = false,
    method: String? = if (state == "separate" || state == "contact") "sampled" else null,
    lowerBound: String? = if (state == "separate") "1.0" else null,
    smallest: String? = null,
    foundAt: String? = if (finding) "240.01" else null,
    clearBefore: String? = null,
    unprovenFrom: String? = if (state == "unproven") "10.0" else null,
    unprovenTo: String? = if (state == "unproven") "20.0" else null,
    reason: String? =
        when (state) {
            "unproven" -> "too_close"
            "not_checked" -> "time_budget"
            else -> null
        },
    samples: Int = 17,
): JsonObject {
    fun optional(value: String?) = value?.let { num(it) } ?: JsonNull
    return buildJsonObject {
        put("first", first)
        put("second", second)
        put("state", state)
        put("finding", finding)
        put("contactDeclared", declared)
        put("method", method)
        put("distanceLowerBoundMm", optional(lowerBound))
        put("smallestSampledMm", optional(smallest))
        put("foundAt", optional(foundAt))
        put("clearBefore", optional(clearBefore))
        put("unprovenFrom", optional(unprovenFrom))
        put("unprovenTo", optional(unprovenTo))
        put("reason", reason)
        put("samples", samples)
    }
}

private fun jointEntry(
    id: String,
    unit: String = "mm",
    from: String = "0.0",
    to: String = "250.0",
): JsonObject =
    buildJsonObject {
        put("id", id)
        put("unit", unit)
        put("from", num(from))
        put("to", num(to))
    }

private fun strings(values: List<String>) = JsonArray(values.map { JsonPrimitive(it) })

private fun travel(
    joint: String = "slide",
    joints: List<JsonObject> = listOf(jointEntry("slide"), jointEntry("spindle", "deg", "0.0", "-18000.0")),
    limited: List<String> = emptyList(),
    held: List<String> = emptyList(),
    mechanism: String = "axis",
    unit: String = "mm",
    from: String = "0.0",
    to: String = "250.0",
): JsonObject =
    buildJsonObject {
        put("mechanism", mechanism)
        put("joint", joint)
        put("unit", unit)
        put("from", num(from))
        put("to", num(to))
        put("joints", JsonArray(joints))
        put("limitedJoints", strings(limited))
        put("heldJoints", strings(held))
    }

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

/** A report like `kstep motion --format json`; the verdict follows from the entries unless it is given. */
private fun report(
    instances: List<JsonObject> = (1..3).map { instance(it) },
    pairs: List<JsonObject> = listOf(pair(1, 2, "separate"), pair(1, 3, "separate")),
    parts: List<JsonObject> = emptyList(),
    travel: JsonObject = travel(),
    boxSeparated: Int? = null,
    pairCount: Int? = null,
    verdict: String? = null,
    complete: Boolean? = null,
): JsonObject {
    val count = instances.size
    val separated = boxSeparated ?: (count * (count - 1) / 2 - pairs.size)
    val states = pairs.map { it["state"]!!.jsonPrimitive.content }
    val findings = pairs.any { it["finding"]!!.jsonPrimitive.content == "true" }
    val allChecked = parts.isEmpty() && "not_checked" !in states
    val computed =
        when {
            findings -> "findings"
            !allChecked -> "incomplete"
            "unproven" in states || travel["heldJoints"]!!.jsonArray.isNotEmpty() -> "unproven"
            else -> "clear"
        }
    return buildJsonObject {
        put("schema", "motion-report/0")
        put("verdict", verdict ?: computed)
        put("complete", complete ?: allChecked)
        put("contactToleranceMm", num("0.0001"))
        put("marginMm", num("0.0001"))
        put("travel", travel)
        put("instanceCount", count)
        put("pairCount", pairCount ?: (pairs.size + separated))
        put("instances", JsonArray(instances))
        put("pairs", JsonArray(pairs))
        put("boxSeparatedPairs", separated)
        put("boxSeparatedMinimumMm", num("10.0"))
        put("uncheckedParts", JsonArray(parts))
    }
}

private fun findingsReport() = report(pairs = listOf(pair(1, 2, "overlap"), pair(1, 3, "separate")))

private fun unprovenReport() = report(pairs = listOf(pair(1, 2, "unproven"), pair(1, 3, "separate")))

private fun heldReport() = report(travel = travel(held = listOf("feed")))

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

private fun JsonObject.inTravel(change: (JsonObject) -> JsonObject) =
    with(
        "travel" to change(this["travel"]!!.jsonObject),
    )

private fun listedJoint(
    id: String = "slide",
    kind: String = "prismatic",
    unit: String = "mm",
    from: Double? = 0.0,
    to: Double? = 250.0,
    freedom: Boolean = true,
): JsonObject =
    buildJsonObject {
        put("id", id)
        put("kind", kind)
        put("unit", unit)
        put("from", from)
        put("to", to)
        put("freedom", freedom)
    }

private fun jointDocument(
    vararg mechanisms: Pair<String, List<JsonObject>> =
        arrayOf(
            "axis" to
                listOf(
                    listedJoint(),
                    listedJoint("spindle", "revolute", "deg", -18000.0, 0.0, false),
                    listedJoint("nut", "screw", "deg", null, null, false),
                ),
        ),
): JsonObject =
    buildJsonObject {
        put("command", "motion-joints")
        put("status", "success")
        put(
            "mechanisms",
            JsonArray(
                mechanisms.map { (name, joints) ->
                    buildJsonObject {
                        put("name", name)
                        put("joints", JsonArray(joints))
                    }
                },
            ),
        )
    }

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.string(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

private fun CallToolResult.everything(): String = text() + structuredContent.toString()

private fun CallToolResult.bytes(): Int =
    structuredContent.toString().toByteArray().size + JsonPrimitive(text()).toString().toByteArray().size

private fun CallToolResult.report(): JsonObject = structuredContent!!["report"]!!.jsonObject

@OptIn(ExperimentalMcpApi::class)
private suspend fun jointClientFor(
    runner: MotionCheckRunner,
    root: Path,
): Client {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerJointListTool(server, runner, root)
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "joint-test", version = "test"))
    client.connect(clientTransport)
    return client
}

@OptIn(ExperimentalMcpApi::class)
private suspend fun clientFor(
    runner: MotionCheckRunner,
    root: Path,
): Client {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerMotionTool(server, runner, root)
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "motion-test", version = "test"))
    client.connect(clientTransport)
    return client
}

/** The MCP tool `motion` (ADR-0226) against a fake runner: arguments, rebuild, verdict, paths and size rules. */
@OptIn(ExperimentalMcpApi::class)
class McpMotionToolTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-motion-tool").toRealPath()
        Files.writeString(root.resolve("a.kstep.kts"), "// a")
        Files.writeString(root.resolve("a.txt"), "x")
        Files.writeString(root.resolve("v.kstep-values.kstep.kts"), "{}")
        val outside = Files.createTempDirectory("kstep-mcp-motion-outside").toRealPath()
        val outsideScript = Files.writeString(outside.resolve("evil.kstep.kts"), "// evil")

        afterSpec {
            root.toFile().deleteRecursively()
            outside.toFile().deleteRecursively()
        }

        suspend fun call(
            fake: MotionCheckRunner,
            args: Map<String, Any?> = mapOf("path" to "a.kstep.kts"),
        ): CallToolResult = clientFor(fake, root).callTool("motion", args)!!

        suspend fun answerTo(
            document: JsonObject,
            joint: String? = null,
        ): CallToolResult =
            call(
                checked(document),
                mapOf("path" to "a.kstep.kts") + (joint?.let { mapOf("joint" to it) } ?: emptyMap()),
            )

        // With `joint` set: held joints need a chosen joint.
        suspend fun heldAnswer(document: JsonObject) = answerTo(document, "slide")

        suspend fun rejected(
            document: JsonObject,
            joint: String? = null,
        ) {
            val answer = answerTo(document, joint)
            withClue("$document ${answer.everything().take(400)}") {
                answer.isError shouldBe true
                answer.string("errorKind") shouldBe "invalid_result"
                answer.string("code") shouldBe "KSTEP-X-006"
                for (key in listOf("verdict", "complete", "report")) answer.structuredContent!![key] shouldBe null
                answer.everything() shouldNotContain "no collision"
            }
        }

        "the schema has exactly path and joint and the description warns first" {
            val tool = clientFor(checked(report()), root).listTools().tools.single()
            val properties = tool.inputSchema.properties!!.jsonObject
            properties.keys shouldBe setOf("path", "joint")
            properties["joint"]!!.jsonObject["maxLength"]!!.jsonPrimitive.content shouldBe "64"
            properties["joint"]!!.jsonObject["pattern"]!!.jsonPrimitive.content shouldBe
                "^[A-Za-z][A-Za-z0-9_-]{0,63}$"
            val description = tool.description!!
            description shouldStartWith "Executes the script as local code with your user rights."
            description shouldContain "Only the verdict `clear` means proven over the whole checked travel"
            description shouldContain "Values files are never loaded"
            description.lowercase() shouldNotContain "free"
        }

        "bad arguments, foreign paths and values files never reach the runner" {
            val fake = checked(report())
            val ok = "a.kstep.kts"
            val bad =
                listOf(
                    mapOf("path" to ok, "out" to "r.json"),
                    mapOf("path" to ok, "format" to "json"),
                    mapOf("path" to ok, "at" to "slide=1"),
                    mapOf("path" to ok, "standard_values" to "v.json"),
                    mapOf("path" to 1),
                    emptyMap(),
                    mapOf("path" to outsideScript.toString()),
                    mapOf("path" to "../x.kstep.kts"),
                    mapOf("path" to "a.txt"),
                    mapOf("path" to "v.kstep-values.kstep.kts"),
                )
            for (args in bad) {
                val answer = call(fake, args)
                withClue("$args ${answer.everything()}") {
                    answer.isError shouldBe true
                    answer.string("errorKind") shouldBe "malformed_input"
                }
            }
            val joints =
                listOf("a b", "a\n", "SEKRET\n", "a".repeat(65), "--out", "1a", "", "a.b")
            for (joint in joints) {
                val answer = call(fake, mapOf("path" to ok, "joint" to joint))
                withClue(joint) {
                    answer.string("errorKind") shouldBe "malformed_input"
                    answer.everything() shouldNotContain "SEKRET"
                    answer.everything() shouldContain "joint must be"
                }
            }
            for (joint in listOf<Any?>(1, true, null)) {
                call(fake, mapOf("path" to ok, "joint" to joint)).string("errorKind") shouldBe "malformed_input"
            }
            fake.requests.shouldBeEmpty()
        }

        "the joint reaches the runner, none by default" {
            for (joint in listOf(null, "slide", "a".repeat(64))) {
                val fake = checked(report())
                call(fake, mapOf("path" to "a.kstep.kts") + (joint?.let { mapOf("joint" to it) } ?: emptyMap()))
                fake.requests.single().joint shouldBe joint
                fake.requests.single().scriptPath shouldBe root.resolve("a.kstep.kts")
            }
        }

        "the four verdicts arrive unchanged, as results and not as errors" {
            val cases =
                listOf(
                    Triple(
                        report(),
                        "clear",
                        "Verdict: clear - no collision over the whole travel of joint 'slide' from 0.0 to 250.0 mm.",
                    ),
                    Triple(findingsReport(), "findings", "Verdict: findings - 1 finding(s)."),
                    Triple(
                        unprovenReport(),
                        "unproven",
                        "Verdict: unproven - NOT clear: no finding, but 1 pair(s) not proven.",
                    ),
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
                answer.string("joint") shouldBe "slide"
                answer.string("unit") shouldBe "mm"
                answer.string("from") shouldBe "0.0"
                answer.string("to") shouldBe "250.0"
                answer.string("instanceCount") shouldBe "3"
                answer.string("pairCount") shouldBe "3"
                answer.report() shouldBe document
                answer.text().lines().first() shouldBe first
                answer.everything().lowercase() shouldNotContain "free"
                if (verdict != "clear") answer.everything() shouldNotContain "no collision"
            }
        }

        "a held joint alone gives unproven, never clear" {
            val answer = heldAnswer(heldReport())
            answer.string("verdict") shouldBe "unproven"
            answer.string("complete") shouldBe "true"
            answer.string("heldJointCount") shouldBe "1"
            val first = answer.text().lines().first()
            first shouldBe
                "Verdict: unproven - NOT clear: no finding, but travel of `feed` not checked (held at 0)."
            answer.everything() shouldNotContain "no collision"
        }

        "findings are listed first, with limited and held joints named" {
            val document =
                report(
                    pairs =
                        listOf(
                            pair(1, 2, "not_checked"),
                            pair(1, 3, "overlap", declared = true),
                            pair(2, 3, "unproven"),
                        ),
                    parts = listOf(unchecked()),
                    travel = travel(limited = listOf("spindle"), held = listOf("feed")),
                )
            val answer = heldAnswer(document)
            answer.string("findingCount") shouldBe "1"
            answer.string("unprovenPairCount") shouldBe "1"
            answer.string("notCheckedPairCount") shouldBe "1"
            answer.string("uncheckedPartCount") shouldBe "1"
            val lines = answer.text().lines()
            lines[0] shouldContain "Verdict: findings - 1 finding(s). The check is also not complete:"
            lines[0] shouldContain "travel of `feed` not checked (held at 0)"
            lines[0] shouldContain "Declared range not travelled completely: `spindle`."
            lines[1] shouldBe "Joint 'slide' from 0.0 to 250.0 mm, 3 instances, 3 pairs."
            lines[2] shouldBe
                "- overlap: #1 U-1 (P-1) <-> #3 U-3 (P-3): first found at slide=240.01 (contact declared)"
            lines[3] shouldBe
                "- unproven: #2 U-2 (P-2) <-> #3 U-3 (P-3): too_close between slide=10.0 and slide=20.0"
            lines[4] shouldBe "- not checked part: U-G (VIS-900): no_shape"
            lines[5] shouldBe "- not checked pair: #1 U-1 (P-1) <-> #2 U-2 (P-2): time_budget"
        }

        "a declared contact without a finding is listed last" {
            val document =
                report(
                    pairs =
                        listOf(
                            pair(1, 2, "contact", declared = true, method = "slab", finding = false),
                            pair(1, 3, "separate"),
                        ),
                )
            val answer = answerTo(document)
            answer.string("verdict") shouldBe "clear"
            answer.text() shouldContain "- contact declared: #1 U-1 (P-1) <-> #2 U-2 (P-2): contact"
        }

        "unknown keys vanish on every level" {
            val extra = "zzz" to str("SECRET")
            val noisy =
                report(parts = listOf(unchecked()))
                    .with(extra)
                    .inTravel { it.with(extra).first("joints") { j -> j.with(extra) } }
                    .first("instances") { it.with(extra) }
                    .first("pairs") { it.with(extra) }
                    .first("uncheckedParts") { it.with(extra) }
            val answer = answerTo(noisy)
            answer.report() shouldBe incompleteReport()
            answer.everything() shouldNotContain "SECRET"
        }

        "a head or travel that is not in the documented form is refused" {
            val base = report()
            rejected(base.with("schema" to str("motion-report/1")))
            rejected(base.without("schema"))
            rejected(base.with("contactToleranceMm" to num("0.001")))
            rejected(base.with("marginMm" to num("0.001")))
            rejected(base.with("boxSeparatedMinimumMm" to num("11.0")))
            rejected(base.with("instanceCount" to int(0)))
            rejected(base.without("travel"))
            rejected(base.inTravel { it.with("joint" to str("a b")) })
            rejected(base, joint = "lift")
            rejected(base.inTravel { it.with("unit" to str("m")) })
            rejected(base.inTravel { it.with("from" to num("250.0")) })
            rejected(base.inTravel { it.with("from" to num("1.0")) })
            rejected(base.inTravel { it.with("to" to str("250.0")) })
            rejected(base.inTravel { it.with("joints" to JsonArray(emptyList())) })
            rejected(base.inTravel { it.with("joints" to JsonArray(listOf(jointEntry("spindle", "deg")))) })
            rejected(base.inTravel { it.with("joints" to JsonArray(listOf(jointEntry("slide"), jointEntry("slide")))) })
            rejected(base.inTravel { it.with("joints" to JsonArray(listOf(jointEntry("slide", "deg")))) })
            rejected(base.inTravel { it.with("joints" to JsonArray(listOf(jointEntry("slide", to = "240.0")))) })
            rejected(base.inTravel { it.first("joints") { j -> j.with("id" to str("a b")) } })
            rejected(base.inTravel { it.with("limitedJoints" to strings(listOf("feed"))) })
            rejected(base.inTravel { it.with("limitedJoints" to strings(listOf("slide", "slide"))) })
            rejected(base.inTravel { it.without("heldJoints") })
            rejected(report(travel = travel(held = listOf("slide"))), joint = "slide")
            rejected(report(travel = travel(held = listOf("feed", "feed"))), joint = "slide")
            rejected(report(travel = travel(held = listOf("x y"))), joint = "slide")
            // Without a chosen joint the worker had to report KSTEP-T-002.
            rejected(heldReport())
            rejected(base.first("instances") { it.with("index" to int(2)) })
        }

        "a pair that is not in the documented form is refused" {
            fun one(p: JsonObject) = report(pairs = listOf(p, pair(1, 3, "separate")))
            answerTo(one(pair(1, 2, "separate"))).string("verdict") shouldBe "clear"
            rejected(one(pair(2, 2, "separate")))
            rejected(one(pair(1, 4, "separate")))
            rejected(report(pairs = listOf(pair(1, 3, "separate"), pair(1, 2, "separate"))))
            rejected(report(pairs = listOf(pair(1, 2, "separate"), pair(1, 2, "separate"))))
            rejected(one(pair(1, 2, "separate", finding = true, foundAt = null)))
            rejected(one(pair(1, 2, "separate", method = null)))
            rejected(one(pair(1, 2, "separate", method = "magic")))
            rejected(one(pair(1, 2, "separate", lowerBound = null)))
            rejected(one(pair(1, 2, "separate", lowerBound = "0.00001")))
            rejected(one(pair(1, 2, "separate", foundAt = "1.0")))
            rejected(one(pair(1, 2, "separate", reason = "too_close")))
            rejected(one(pair(1, 2, "separate", unprovenFrom = "1.0")))
            rejected(one(pair(1, 2, "separate", samples = 4097)))
            rejected(one(pair(1, 2, "contact", finding = false, declared = false)))
            rejected(one(pair(1, 2, "contact", finding = true, declared = true)))
            rejected(one(pair(1, 2, "contact", finding = true, foundAt = null)))
            rejected(one(pair(1, 2, "contact", finding = false, declared = true, foundAt = "1.0")))
            rejected(one(pair(1, 2, "contact", finding = false, declared = true, method = null)))
            rejected(one(pair(1, 2, "contact", finding = true, method = "slab")))
            rejected(one(pair(1, 2, "overlap", finding = false, foundAt = "1.0")))
            rejected(one(pair(1, 2, "overlap", foundAt = null)))
            rejected(one(pair(1, 2, "overlap", method = "sampled")))
            rejected(one(pair(1, 2, "overlap", lowerBound = "1.0")))
            rejected(one(pair(1, 2, "overlap", foundAt = "251.0")))
            rejected(one(pair(1, 2, "overlap", foundAt = "-1.0")))
            rejected(one(pair(1, 2, "overlap", foundAt = "1.0", clearBefore = "2.0")))
            rejected(one(pair(1, 2, "separate", clearBefore = "1.0")))
            rejected(one(pair(1, 2, "unproven", finding = true)))
            rejected(one(pair(1, 2, "unproven", reason = null)))
            rejected(one(pair(1, 2, "unproven", unprovenFrom = null)))
            rejected(one(pair(1, 2, "unproven", unprovenFrom = "30.0")))
            rejected(one(pair(1, 2, "unproven", lowerBound = "1.0")))
            rejected(one(pair(1, 2, "not_checked", reason = null)))
            rejected(one(pair(1, 2, "not_checked", smallest = "1.0")))
            rejected(one(pair(1, 2, "fine")))
            rejected(report().first("pairs") { it.with("finding" to str("false")) })
            rejected(report().first("pairs") { it.without("contactDeclared") })
            rejected(report().first("pairs") { it.without("foundAt") })
            rejected(report().first("pairs") { it.without("reason") })
            rejected(report().first("pairs") { it.without("samples") })
        }

        "counts, unchecked parts and verdicts that do not add up are refused" {
            rejected(report().with("pairCount" to int(2)))
            rejected(report().with("boxSeparatedPairs" to num("-1")))
            rejected(report(boxSeparated = 0))
            rejected(incompleteReport().first("uncheckedParts") { it.without("label") })
            rejected(report(parts = List(4097) { unchecked() }))
            // A forged clear.
            rejected(report(travel = travel(held = listOf("feed")), verdict = "clear"), joint = "slide")
            rejected(report(pairs = listOf(pair(1, 2, "unproven"), pair(1, 3, "separate")), verdict = "clear"))
            rejected(report(pairs = listOf(pair(1, 2, "separate")), boxSeparated = 0, verdict = "clear"))
            rejected(report(pairs = listOf(pair(1, 2, "overlap"), pair(1, 3, "separate")), verdict = "clear"))
            rejected(report(parts = listOf(unchecked()), verdict = "clear"))
            rejected(report(verdict = "unproven"))
            rejected(report(verdict = "fine"))
            rejected(report(complete = false))
            rejected(incompleteReport().with("complete" to bool(true)))
        }

        "a position rounded just outside of the travel is accepted" {
            val document =
                report(
                    travel = travel(from = "0.0", to = "250.0"),
                    pairs = listOf(pair(1, 2, "overlap", foundAt = "1.0", clearBefore = "-0.0000000001")),
                    boxSeparated = 2,
                )
            answerTo(document).string("verdict") shouldBe "findings"
        }

        "unknown reasons read unknown, all known ones stay" {
            val known =
                UndeterminedReason.entries.map { it.id } +
                    listOf("time_budget", "sample_budget", "touching", "too_close")
            for (reason in known + "made up") {
                val answer = answerTo(report(pairs = listOf(pair(1, 2, "unproven", reason = reason)), boxSeparated = 2))
                answer
                    .report()["pairs"]!!
                    .jsonArray[0]
                    .jsonObject["reason"]!!
                    .jsonPrimitive.content shouldBe if (reason in known) reason else "unknown"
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
                            instance(3),
                        ),
                    parts = listOf(unchecked(label = "/var/secret/x y", partNumber = "")),
                    travel = travel(mechanism = "$home/secret/m"),
                )
            val answer = answerTo(document)
            answer
                .report()["instances"]!!
                .jsonArray[0]
                .jsonObject["path"]!!
                .jsonPrimitive.content shouldBe
                "a\uFFFDb\uFFFDc"
            answer.everything() shouldNotContain home
            answer.everything() shouldNotContain "secret"
            answer.everything() shouldContain "<path>"
        }

        "a text that is too long leaves the report out and keeps the verdict" {
            val long = "x".repeat(1025)
            for (document in listOf(
                findingsReport().first("instances") { it.with("path" to str(long)) },
                findingsReport().inTravel { it.with("mechanism" to str("m".repeat(KinematicsLimits.MAX_NAME + 1))) },
            )) {
                val answer = answerTo(document)
                answer.isError shouldBe null
                answer.string("verdict") shouldBe "findings"
                answer.string("reportOmitted") shouldBe "true"
                answer.string("omittedReason") shouldBe "text_too_long"
                answer.structuredContent!!["report"] shouldBe null
                answer.text() shouldContain "kstep motion --format json"
                answer.everything() shouldNotContain long
            }
        }

        "a report that does not fit the answer is left out whole" {
            val count = 256
            val instances = (1..count).map { instance(it, path = "U" + "x".repeat(300) + it) }
            val answer = answerTo(report(instances = instances, pairs = emptyList()))
            answer.string("omittedReason") shouldBe "too_large"
            answer.string("verdict") shouldBe "clear"
            answer.string("reportBytes")!!.toInt() shouldBe
                report(instances = instances, pairs = emptyList()).toString().toByteArray().size
            answer.bytes() shouldBeLessThanOrEqual LIMIT_BYTES
        }

        "very many held joints fit the answer, with and without the report" {
            val held = (1..512).map { "h".repeat(60) + "%03d".format(it) }
            val answer = heldAnswer(report(travel = travel(held = held)))
            answer.isError shouldBe null
            answer.string("verdict") shouldBe "unproven"
            answer.string("heldJointCount") shouldBe "512"
            answer.structuredContent!!["heldJoints"]!!.jsonArray.size shouldBe 64
            answer.text() shouldContain "and 504 more"
            answer.bytes() shouldBeLessThanOrEqual LIMIT_BYTES
            val long =
                heldAnswer(
                    report(travel = travel(held = held)).first("instances") {
                        it.with(
                            "path" to str("x".repeat(1025)),
                        )
                    },
                )
            long.string("reportOmitted") shouldBe "true"
            long.bytes() shouldBeLessThanOrEqual LIMIT_BYTES
        }

        "the text lists whole lines within its limits, also with very long names" {
            val count = 64
            val instances = (1..count).map { instance(it, path = "\u20AC".repeat(1000) + it) }
            val pairs = (2..count).map { pair(1, it, "overlap") }
            val answer = answerTo(report(instances = instances, pairs = pairs))
            answer.string("findingCount") shouldBe "63"
            val lines = answer.text().lines()
            val listed = lines.filter { it.startsWith("- ") }
            listed.joinToString("\n").toByteArray().size shouldBeLessThanOrEqual 16 * 1024
            lines.single { it.startsWith("... and ") } shouldBe "... and ${63 - listed.size} more"
            answer.bytes() shouldBeLessThanOrEqual LIMIT_BYTES
            val many = answerTo(report(instances = (1..count).map { instance(it) }, pairs = pairs))
            many.text().lines().count { it.startsWith("- ") } shouldBe 20
        }

        "the limits are those of the check" {
            val margin =
                java.math.BigDecimal
                    .valueOf(TravelProof.MARGIN_MM)
                    .toPlainString()
            answerTo(report().with("marginMm" to num(margin))).isError shouldBe null

            fun sampled(samples: Int) =
                report(pairs = listOf(pair(1, 2, "separate", samples = samples)), boxSeparated = 2)
            answerTo(sampled(TravelProof.MAX_SAMPLES_PER_PAIR)).isError shouldBe null
            rejected(sampled(TravelProof.MAX_SAMPLES_PER_PAIR + 1))

            val joints = KinematicsLimits.MAX_JOINTS

            fun withJoints(count: Int) =
                report(travel = travel(joints = listOf(jointEntry("slide")) + (2..count).map { jointEntry("j$it") }))
            answerTo(withJoints(joints)).isError shouldBe null
            rejected(withJoints(joints + 1))
            val most = KinematicsLimits.MAX_MECHANISMS * KinematicsLimits.MAX_JOINTS
            heldAnswer(report(travel = travel(held = (1..most).map { "h$it" }))).isError shouldBe null
            rejected(report(travel = travel(held = (1..most + 1).map { "h$it" })), joint = "slide")

            val instances = AssemblyInterference.MAX_INSTANCES
            answerTo(report(instances = (1..instances).map { instance(it) }, pairs = emptyList())).isError shouldBe null
            rejected(report(instances = (1..instances + 1).map { instance(it) }, pairs = emptyList()))
            val exact = AssemblyInterference.MAX_EXACT_PAIRS
            val all = (1..100).flatMap { a -> (a + 1..100).map { b -> pair(a, b, "separate") } }
            val hundred = (1..100).map { instance(it) }
            answerTo(report(instances = hundred, pairs = all.take(exact))).isError shouldBe null
            rejected(report(instances = hundred, pairs = all.take(exact + 1)))
        }

        suspend fun joints(
            document: JsonObject,
            args: Map<String, Any?> = mapOf("path" to "a.kstep.kts"),
        ): CallToolResult {
            val fake = checked(report())
            fake.list = { JointListResponse.Listed(document) }
            return jointClientFor(fake, root).callTool("list_joints", args)!!
        }

        "list_joints has only path, runs the script and says that nothing was checked" {
            val tool = jointClientFor(checked(report()), root).listTools().tools.single()
            tool.inputSchema.properties!!
                .jsonObject.keys shouldBe setOf("path")
            tool.description!! shouldStartWith "Executes the script as local code with your user rights."

            val answer = joints(jointDocument())
            answer.isError shouldBe null
            answer.string("jointCount") shouldBe "3"
            answer.string("freedomCount") shouldBe "1"
            answer.structuredContent!!["mechanisms"] shouldBe jointDocument()["mechanisms"]
            answer.text().lines().first() shouldBe
                "Listed only: nothing was checked. 1 mechanism(s), 3 joint(s), 1 independent movement(s)."
            answer.text() shouldContain "- slide (prismatic): range 0.0..250.0 mm, names a movement"
            answer.text() shouldContain "- nut (screw): no range declared"
            answer.structuredContent!!["verdict"] shouldBe null

            val empty = joints(jointDocument(*emptyArray()))
            empty.isError shouldBe null
            empty.string("jointCount") shouldBe "0"
        }

        "bad arguments of list_joints never reach the runner" {
            val fake = checked(report())
            for (args in listOf(
                mapOf("path" to "a.kstep.kts", "joint" to "slide"),
                mapOf("path" to "a.txt"),
                emptyMap(),
            )) {
                val answer = jointClientFor(fake, root).callTool("list_joints", args)!!
                answer.string("errorKind") shouldBe "malformed_input"
            }
            fake.listed.shouldBeEmpty()
        }

        "a list that is not in the documented form is refused" {
            suspend fun refused(document: JsonObject) {
                val answer = joints(document)
                withClue("$document ${answer.everything().take(300)}") {
                    answer.string("errorKind") shouldBe "invalid_result"
                    answer.structuredContent!!["mechanisms"] shouldBe null
                }
            }

            fun one(joint: JsonObject) = jointDocument("m" to listOf(joint))
            refused(buildJsonObject { })
            refused(one(listedJoint(id = "a b")))
            refused(one(listedJoint(kind = "ball")))
            refused(one(listedJoint(unit = "deg")))
            refused(one(listedJoint(kind = "screw", unit = "mm")))
            refused(one(listedJoint(to = null)))
            refused(one(listedJoint(from = 1.0)))
            refused(one(listedJoint(to = -1.0)))
            refused(one(listedJoint().with("from" to str("0.0"))))
            refused(one(listedJoint().without("freedom")))
            refused(jointDocument("m" to listOf(listedJoint()), "n" to listOf(listedJoint())))
            refused(jointDocument(*Array(KinematicsLimits.MAX_MECHANISMS + 1) { "m$it" to emptyList() }))
            refused(jointDocument("m" to (1..KinematicsLimits.MAX_JOINTS + 1).map { listedJoint("j$it") }))
            joints(jointDocument(*Array(KinematicsLimits.MAX_MECHANISMS) { "m$it" to emptyList() })).isError shouldBe
                null
            joints(jointDocument("m" to (1..KinematicsLimits.MAX_JOINTS).map { listedJoint("j$it") })).isError shouldBe
                null
        }

        "a long or hostile name of a mechanism does not leave, and a large list is left out" {
            val home = System.getProperty("user.home")
            val hostile = joints(jointDocument("$home/secret/m\u0007" to listOf(listedJoint())))
            hostile.everything() shouldNotContain home
            hostile.everything() shouldNotContain "secret"

            val long = joints(jointDocument("m".repeat(KinematicsLimits.MAX_NAME + 1) to listOf(listedJoint())))
            long.string("omittedReason") shouldBe "text_too_long"
            long.structuredContent!!["mechanisms"] shouldBe null

            val all =
                Array(KinematicsLimits.MAX_MECHANISMS) { m ->
                    "n".repeat(200) to
                        (1..KinematicsLimits.MAX_JOINTS).map { listedJoint("j".repeat(55) + "${m}_$it") }
                }
            val large = joints(jointDocument(*all))
            large.isError shouldBe null
            large.string("omittedReason") shouldBe "too_large"
            large.string("jointCount") shouldBe "512"
            large.bytes() shouldBeLessThanOrEqual LIMIT_BYTES
        }

        "every failure of list_joints is a tool error" {
            for (kind in MotionFailureKind.entries) {
                val fake = checked(report())
                fake.list = { JointListResponse.Failed(kind, "no result in /var/secret/s", "KSTEP-X-006") }
                val answer = jointClientFor(fake, root).callTool("list_joints", mapOf("path" to "a.kstep.kts"))!!
                answer.isError shouldBe true
                answer.string("errorKind") shouldBe kind.id
                answer.text() shouldStartWith "list_joints failed"
                answer.everything() shouldNotContain "secret"
            }
        }

        "every failure is a tool error without a verdict" {
            for (kind in MotionFailureKind.entries) {
                val fake =
                    FakeMotion {
                        MotionRunResponse.Failed(kind, "no result in /var/secret/s", "KSTEP-X-006", listOf("d"))
                    }
                val answer = call(fake)
                answer.isError shouldBe true
                answer.string("errorKind") shouldBe kind.id
                answer.string("code") shouldBe "KSTEP-X-006"
                for (key in listOf("verdict", "complete", "report")) answer.structuredContent!![key] shouldBe null
                answer.everything() shouldNotContain "secret"
                answer.everything() shouldNotContain "no collision"
            }
        }

        "several movements point at the argument joint, also with a long message" {
            val long = "there are 64 independent movements; choose one with --joint: " + "j".repeat(2000)
            val fake = FakeMotion { MotionRunResponse.Failed(MotionFailureKind.MOTION_ERROR, long, "KSTEP-T-002") }
            val answer = call(fake)
            answer.string("errorKind") shouldBe "motion_error"
            answer.string("message")!! shouldContain "Use the argument `joint`; `list_joints` shows the ids."
        }

        "a throwing runner is an internal error" {
            val answer = call(FakeMotion { error("boom /var/secret/x") })
            answer.string("errorKind") shouldBe "internal_error"
            answer.everything() shouldNotContain "secret"
        }

        "the server runs one motion worker at a time, for both tools".config(timeout = 60.seconds) {
            val running = AtomicInteger()
            val highest = AtomicInteger()
            val runner =
                object : MotionCheckRunner {
                    override suspend fun check(request: MotionRunRequest): MotionRunResponse {
                        highest.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                        delay(200)
                        running.decrementAndGet()
                        return MotionRunResponse.Checked(report())
                    }

                    override suspend fun joints(scriptPath: Path): JointListResponse {
                        highest.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                        delay(200)
                        running.decrementAndGet()
                        return JointListResponse.Listed(jointDocument())
                    }
                }
            val server = buildServer(EntityStore(), McpCapabilities(motionRunner = runner))
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "motion-serial", version = "test"))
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
                    val a = async { client.callTool("motion", args)!! }
                    val b = async { client.callTool("list_joints", args)!! }
                    a.await().isError shouldBe null
                    b.await().isError shouldBe null
                }
                highest.get() shouldBe 1
            } finally {
                Files.deleteIfExists(script)
            }
        }
    })
