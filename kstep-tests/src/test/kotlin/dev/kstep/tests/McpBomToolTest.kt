package dev.kstep.tests

import dev.kstep.mcp.BomFailureKind
import dev.kstep.mcp.BomRunRequest
import dev.kstep.mcp.BomRunResponse
import dev.kstep.mcp.BomRunner
import dev.kstep.mcp.tools.registerBillOfMaterialsTool
import dev.kstep.script.MassReason
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private class FakeBom(
    var answer: (BomRunRequest) -> BomRunResponse,
) : BomRunner {
    val requests = mutableListOf<BomRunRequest>()

    override suspend fun list(request: BomRunRequest): BomRunResponse {
        requests += request
        return answer(request)
    }
}

private fun listed(document: JsonObject) = FakeBom { BomRunResponse.Listed(document) }

private fun num(value: Number?): JsonElement = value?.let { JsonPrimitive(it) } ?: JsonNull

private fun text(value: String?): JsonElement = value?.let { JsonPrimitive(it) } ?: JsonNull

/** A line in the key order and with the `missing` list of `kstep bom`. */
private fun line(
    position: String,
    level: Int,
    kind: String = "part",
    partNumber: String? = "P-$position",
    name: String? = "n",
    quantity: Long = 1,
    total: Long = quantity,
    material: String? = null,
    each: Double? = null,
    totalKg: Double? = null,
    status: String = if (each == null) "missing" else "complete",
    reason: String? = if (status == "missing") "no_part_block" else null,
    known: Double? = null,
    body: Boolean = false,
    purchased: JsonElement = JsonNull,
): JsonObject =
    buildJsonObject {
        put("position", position)
        put("level", level)
        put("kind", kind)
        put("partNumber", text(partNumber))
        put("name", text(name))
        put("quantity", quantity)
        put("totalQuantity", total)
        put("material", text(material))
        put("purchased", purchased)
        put("massEachKg", num(each))
        put("massTotalKg", num(totalKg))
        put("massStatus", status)
        put("massReason", text(reason))
        put("knownMassTotalKg", num(known))
        put("includesOwnBody", body)
        put("missing", missing(partNumber, name, material, kind == "part", totalKg))
    }

private fun missing(
    partNumber: String?,
    name: String?,
    material: String?,
    isPart: Boolean,
    totalKg: Double?,
) = JsonArray(
    listOfNotNull(
        "partNumber".takeIf { partNumber == null },
        "name".takeIf { name == null },
        "material".takeIf { isPart && material == null },
        "mass".takeIf { totalKg == null },
    ).map { JsonPrimitive(it) },
)

private fun totalRow(
    partNumber: String? = "P-1",
    quantity: Long = 2,
    each: Double? = null,
    totalKg: Double? = null,
    status: String = if (each == null) "missing" else "complete",
    reason: String? = if (status == "missing") "no_part_block" else null,
    purchased: JsonElement = JsonNull,
): JsonObject =
    buildJsonObject {
        put("partNumber", text(partNumber))
        put("name", "n")
        put("totalQuantity", quantity)
        put("material", JsonNull)
        put("purchased", purchased)
        put("massEachKg", num(each))
        put("massTotalKg", num(totalKg))
        put("massStatus", status)
        put("massReason", text(reason))
        put("missing", missing(partNumber, "n", null, true, totalKg))
    }

private fun bought(
    designation: String? = "Demo screw X-1",
    supplier: String? = null,
    orderNumber: String? = null,
): JsonObject =
    buildJsonObject {
        put("designation", text(designation))
        put("supplier", text(supplier))
        put("orderNumber", text(orderNumber))
    }

private val incompleteRoot =
    line("0", 0, "assembly", "FRM-001", "frame", status = "incomplete", known = 0.785)

private fun assembly(
    root: JsonObject = incompleteRoot,
    items: List<JsonObject> = listOf(line("1", 1, quantity = 2)),
    totals: List<JsonObject> = listOf(totalRow()),
    massComplete: Boolean = false,
    partsWithoutMass: Int = 1,
): JsonObject =
    buildJsonObject {
        put("root", root)
        put("massComplete", massComplete)
        put("partsWithoutMass", partsWithoutMass)
        put("items", JsonArray(items))
        put("totals", JsonArray(totals))
    }

private fun document(
    vararg assemblies: JsonObject = arrayOf(assembly()),
    unused: List<JsonObject> = emptyList(),
): JsonObject =
    buildJsonObject {
        put("schema", "bill-of-materials/0")
        put("assemblies", JsonArray(assemblies.toList()))
        put("unusedParts", JsonArray(unused))
    }

private fun JsonObject.with(vararg pairs: Pair<String, JsonElement>) = JsonObject(this + pairs)

/** The same entry with "revision" after "partNumber", or unchanged for `null`. */
private fun JsonObject.revision(value: JsonElement?): JsonObject =
    if (value == null) {
        this
    } else {
        JsonObject(
            entries
                .flatMap { (key, element) ->
                    if (key == "partNumber") listOf(key to element, "revision" to value) else listOf(key to element)
                }.toMap(),
        )
    }

private fun items(vararg lines: JsonObject) = document(assembly(items = lines.toList(), totals = emptyList()))

@OptIn(ExperimentalMcpApi::class)
private suspend fun clientFor(
    runner: BomRunner,
    root: Path,
): Client {
    val server =
        Server(
            serverInfo = Implementation(name = "kstep-mcp", version = "test"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
        )
    registerBillOfMaterialsTool(server, runner, root)
    val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
    server.createSession(serverTransport)
    val client = Client(clientInfo = Implementation(name = "bom-test", version = "test"))
    client.connect(clientTransport)
    return client
}

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.string(key: String): String? = structuredContent?.get(key)?.jsonPrimitive?.content

private fun CallToolResult.everything(): String = text() + structuredContent.toString()

private fun CallToolResult.bytes(): Int =
    structuredContent.toString().toByteArray().size + JsonPrimitive(text()).toString().toByteArray().size

private fun CallToolResult.bom(): JsonObject = structuredContent!!["bom"]!!.jsonObject

private fun CallToolResult.firstItem(): JsonObject =
    bom()["assemblies"]!!
        .jsonArray[0]
        .jsonObject["items"]!!
        .jsonArray[0]
        .jsonObject

/** The MCP tool `bill_of_materials` (ADR-0212) against a fake runner: arguments, rebuild, paths and size rules. */
@OptIn(ExperimentalMcpApi::class)
class McpBomToolTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-bom-tool").toRealPath()
        Files.writeString(root.resolve("a.kstep.kts"), "// a")
        Files.writeString(root.resolve("a.txt"), "x")
        Files.writeString(root.resolve("v.kstep-values.kstep.kts"), "{}")
        val outside = Files.createTempDirectory("kstep-mcp-bom-outside").toRealPath()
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
            fake: BomRunner,
            args: Map<String, Any?> = mapOf("path" to "a.kstep.kts"),
        ): CallToolResult = clientFor(fake, root).callTool("bill_of_materials", args)!!

        "the schema has only path and the description warns first" {
            val tool = clientFor(listed(document()), root).listTools().tools.single()
            tool.inputSchema.properties!!
                .jsonObject.keys shouldBe setOf("path")
            tool.description!! shouldStartWith "Executes the script as local code with your user rights."
        }

        "bad arguments, foreign paths and values files never reach the runner" {
            val fake = listed(document())
            val ok = "a.kstep.kts"
            val bad =
                listOfNotNull(
                    mapOf("path" to ok, "out" to "r.json"),
                    mapOf("path" to ok, "set" to "p.x=1"),
                    mapOf("path" to ok, "standard_values" to "v.json"),
                    mapOf("path" to ok, "format" to "csv"),
                    mapOf("path" to ok, "totals" to true),
                    mapOf("path" to 1),
                    emptyMap<String, Any?>(),
                    mapOf("path" to outsideScript.toString()),
                    mapOf("path" to "../x.kstep.kts"),
                    mapOf("path" to "a.txt"),
                    mapOf("path" to "v.kstep-values.kstep.kts"),
                    mapOf("path" to "link.kstep.kts").takeIf { symlinks },
                )
            for (args in bad) {
                val answer = call(fake, args)
                answer.isError shouldBe true
                answer.string("errorKind") shouldBe "malformed_input"
            }
            fake.requests.shouldBeEmpty()
        }

        "a valid list arrives unchanged, unknown keys vanish on every level" {
            val items =
                listOf(
                    line("1", 1, "assembly", quantity = 2, status = "incomplete"),
                    line("1.1", 2, quantity = 3, total = 6, material = "Steel", each = 0.5, totalKg = 3.0),
                    line("1.2", 2, total = 2, status = "withheld"),
                    line("2", 1, partNumber = null, name = null),
                )
            val unused =
                buildJsonObject {
                    put("partNumber", "U")
                    put("name", JsonNull)
                }
            val doc = document(assembly(items = items), unused = listOf(unused))
            val answer = call(listed(doc))
            answer.isError shouldBe null
            answer.bom() shouldBe doc
            answer.structuredContent!!["assemblyCount"]!!.jsonPrimitive.int shouldBe 1
            answer.structuredContent!!["lineCount"]!!.jsonPrimitive.int shouldBe 5
            answer.structuredContent!!["unusedPartCount"]!!.jsonPrimitive.int shouldBe 1

            val extra = "zzz" to JsonPrimitive("SECRET")
            val noisy =
                document(
                    assembly(
                        root = incompleteRoot.with(extra),
                        items = items.map { it.with(extra) },
                        totals = listOf(totalRow().with(extra)),
                    ).with(extra),
                    unused = listOf(unused.with(extra)),
                ).with(extra)
            val cleaned = call(listed(noisy))
            cleaned.bom() shouldBe doc
            cleaned.everything() shouldNotContain "SECRET"
        }

        "a document that is not the documented form is invalid_result" {
            val part = line("1", 1, quantity = 2)
            val e2 = Json.parseToJsonElement("1e2")
            val complete = line("0", 0, "assembly", "T", each = 1.0, totalKg = 1.0)
            val bad =
                mapOf(
                    "string number" to items(part.with("quantity" to JsonPrimitive("2"))),
                    "exponent" to items(part.with("quantity" to e2, "totalQuantity" to e2)),
                    "zero" to items(part.with("quantity" to num(0), "totalQuantity" to num(0))),
                    "negative" to items(part.with("quantity" to num(-1))),
                    "too large" to items(part.with("quantity" to num(1_000_000_001), "totalQuantity" to num(1))),
                    "wrong product" to items(part.with("totalQuantity" to num(3))),
                    "level jump" to items(line("1.1.1", 3)),
                    "level zero item" to items(line("1", 0)),
                    "wrong position" to items(line("1", 1, "assembly", status = "incomplete"), line("2.1", 2)),
                    "duplicate position" to items(part, part),
                    "positions out of order" to items(line("2", 1), line("1", 1)),
                    "gap in the positions" to items(part, line("3", 1)),
                    "duplicate nested position" to
                        items(
                            line("1", 1, "assembly", status = "incomplete"),
                            line("1.1", 2),
                            line("1.1", 2),
                        ),
                    "complete subassembly with a missing child" to
                        items(
                            line("1", 1, "assembly", each = 5.0, totalKg = 5.0),
                            line("1.1", 2),
                        ),
                    "child of a part" to items(part, line("1.1", 2, total = 2)),
                    "complete without mass" to items(part.with("massStatus" to JsonPrimitive("complete"))),
                    "negative mass" to items(line("1", 1, each = -1.0, totalKg = -1.0)),
                    "string mass" to items(part.with("massEachKg" to JsonPrimitive("1"))),
                    "reason without missing" to
                        items(line("1", 1, each = 1.0, totalKg = 1.0, reason = "no_material")),
                    "incomplete part" to items(line("1", 1, status = "incomplete")),
                    "own body of a part" to items(line("1", 1, body = true)),
                    "text is no string" to items(part.with("name" to num(1))),
                    "missing key" to items(JsonObject(part - "material")),
                    "incomplete total" to
                        document(assembly(totals = listOf(totalRow(status = "incomplete")))),
                    "too many totals" to document(assembly(totals = List(3) { totalRow() })),
                    "claims complete" to document(assembly(massComplete = true)),
                    "denies complete" to
                        document(assembly(root = complete, items = emptyList(), totals = emptyList())),
                    "complete root with a missing child" to
                        document(assembly(root = complete, massComplete = true, partsWithoutMass = 0)),
                    "complete root with parts without mass" to
                        document(
                            assembly(
                                root = complete,
                                items = emptyList(),
                                totals = emptyList(),
                                massComplete = true,
                            ),
                        ),
                    "root is a part" to document(assembly(root = line("0", 0, "part", "T"))),
                    "4097 lines" to items(*Array(4096) { line("${it + 1}", 1) }),
                    "wrong schema" to document().with("schema" to JsonPrimitive("bill-of-materials/1")),
                    "no assembly" to document(*emptyArray()),
                    "not an array" to document().with("assemblies" to JsonNull),
                )
            for ((name, doc) in bad) {
                val answer = call(listed(doc))
                withClue("$name ${answer.everything().take(300)}") {
                    answer.isError shouldBe true
                    answer.string("errorKind") shouldBe "invalid_result"
                    answer.structuredContent!!["bom"] shouldBe null
                }
            }
        }

        "purchase data arrives unchanged and unknown keys inside it vanish" {
            val full = bought("Demo screw X-1", "Demo Supplier", "DEMO-0001")

            fun doc(info: JsonObject) =
                document(
                    assembly(
                        items = listOf(line("1", 1, purchased = info), line("2", 1, purchased = bought())),
                        totals = listOf(totalRow(purchased = info)),
                    ),
                )
            val answer = call(listed(doc(full)))
            answer.isError shouldBe null
            answer.bom() shouldBe doc(full)
            val cleaned = call(listed(doc(full.with("zzz" to JsonPrimitive("SECRET")))))
            cleaned.bom() shouldBe doc(full)
            cleaned.everything() shouldNotContain "SECRET"
        }

        "purchase data that is not the documented form is invalid_result" {
            fun on(info: JsonElement) = items(line("1", 1, purchased = info))
            val bad =
                mapOf(
                    "key missing" to items(JsonObject(line("1", 1) - "purchased")),
                    "string" to on(JsonPrimitive("Demo screw X-1")),
                    "array" to on(JsonArray(listOf(bought()))),
                    "designation null" to on(bought(designation = null)),
                    "designation empty" to on(bought(designation = "")),
                    "designation blank" to on(bought(designation = "   ")),
                    "number as supplier" to on(bought().with("supplier" to num(1))),
                    "designation key missing" to on(JsonObject(bought() - "designation")),
                    "supplier key missing" to on(JsonObject(bought() - "supplier")),
                    "order number key missing" to on(JsonObject(bought() - "orderNumber")),
                    "bought assembly" to
                        items(line("1", 1, "assembly", status = "incomplete", purchased = bought())),
                    "bad total" to
                        document(assembly(totals = listOf(totalRow(purchased = bought(designation = null))))),
                    "total without key" to
                        document(assembly(totals = listOf(JsonObject(totalRow() - "purchased")))),
                )
            for ((name, doc) in bad) {
                val answer = call(listed(doc))
                withClue("$name ${answer.everything().take(300)}") {
                    answer.isError shouldBe true
                    answer.string("errorKind") shouldBe "invalid_result"
                    answer.structuredContent!!["bom"] shouldBe null
                }
            }
        }

        "purchase texts are limited, without paths and invisible characters" {
            val tooLong =
                listOf(
                    bought(designation = "d".repeat(257)),
                    bought(supplier = "s".repeat(129)),
                    bought(orderNumber = "o".repeat(129)),
                )
            for (info in tooLong) {
                call(listed(items(line("1", 1, purchased = info)))).string("omittedReason") shouldBe "text_too_long"
            }
            val longest = bought("d".repeat(256), "s".repeat(128), "o".repeat(128))
            call(listed(items(line("1", 1, purchased = longest)))).string("omittedReason") shouldBe null

            val path = "see /Users/someone/a.txt"
            val dirty = "a\u202Eb"
            for (key in listOf("designation", "supplier", "orderNumber")) {
                for ((raw, clean) in listOf(path to "see <path>", dirty to "a\uFFFDb")) {
                    val info = bought("d", "s", "o").with(key to JsonPrimitive(raw))
                    val answer = call(listed(items(line("1", 1, purchased = info))))
                    withClue("$key $clean") {
                        answer.isError shouldBe null
                        answer
                            .firstItem()["purchased"]!!
                            .jsonObject[key]!!
                            .jsonPrimitive.content shouldBe clean
                        answer.everything() shouldNotContain "someone"
                    }
                }
            }
        }

        "invisible characters become U+FFFD and paths are removed" {
            val answer = call(listed(items(line("1", 1, name = "a\u202Eb\u0007c\nd\u2028e\uD800f"))))
            answer.firstItem()["name"]!!.jsonPrimitive.content shouldBe
                "a\uFFFDb\uFFFDc\uFFFDd\uFFFDe\uFFFDf"

            val paths =
                listOf(
                    "/Users/someone/a.txt",
                    "C:\\Users\\someone\\a.txt",
                    "\\\\fileserver\\share\\a.txt",
                    "file:/Users/someone/a.txt",
                    "/Us\u0001ers/someone/a.txt",
                    "$root/a.txt",
                )
            for (path in paths) {
                val line = line("1", 1, partNumber = path, name = "see $path", material = path)
                val result = call(listed(items(line)))
                result.isError shouldBe null
                result.firstItem()["partNumber"]!!.jsonPrimitive.content shouldBe "<path>"
                result.firstItem()["name"]!!.jsonPrimitive.content shouldBe "see <path>"
                for (secret in listOf("someone", "fileserver", "a.txt", root.fileName.toString())) {
                    result.everything() shouldNotContain secret
                }
            }
        }

        "a revision is rebuilt when the key is in every line and total" {
            val doc =
                document(
                    assembly(
                        root = incompleteRoot.revision(JsonPrimitive("B")),
                        items = listOf(line("1", 1, quantity = 2).revision(JsonNull)),
                        totals = listOf(totalRow().revision(JsonPrimitive("=1+1"))),
                    ),
                )
            val answer = call(listed(doc))
            answer.isError shouldBe null
            answer.bom() shouldBe doc
        }

        "a revision that is not the documented form is invalid_result" {
            fun doc(
                root: JsonElement?,
                item: JsonElement?,
                total: JsonElement?,
            ) = document(
                assembly(
                    root = incompleteRoot.revision(root),
                    items = listOf(line("1", 1, quantity = 2).revision(item)),
                    totals = listOf(totalRow().revision(total)),
                ),
            )
            val b = JsonPrimitive("B")
            val bad =
                mapOf(
                    "only the root" to doc(b, null, null),
                    "missing in a total" to doc(b, b, null),
                    "missing in the root" to doc(null, b, b),
                    "all null" to doc(JsonNull, JsonNull, JsonNull),
                    "empty" to doc(b, JsonPrimitive(""), b),
                    "number" to doc(b, num(1), b),
                    "object" to doc(b, b, buildJsonObject { }),
                )
            for ((name, document) in bad) {
                val answer = call(listed(document))
                withClue(name) {
                    answer.isError shouldBe true
                    answer.string("errorKind") shouldBe "invalid_result"
                }
            }
            val long = call(listed(doc(b, JsonPrimitive("r".repeat(257)), b)))
            long.string("omittedReason") shouldBe "text_too_long"
            call(listed(doc(b, JsonPrimitive("r".repeat(256)), b))).string("omittedReason") shouldBe null
        }

        "a text that is too long leaves the whole list out, the mass status stays" {
            for (line in listOf(
                line("1", 1, partNumber = "p".repeat(201)),
                line("1", 1, name = "n".repeat(257)),
                line("1", 1, material = "m".repeat(129)),
            )) {
                val answer = call(listed(items(line)))
                answer.isError shouldBe null
                answer.structuredContent!!["bom"] shouldBe null
                answer.structuredContent!!["itemsOmitted"]!!.jsonPrimitive.boolean shouldBe true
                answer.string("omittedReason") shouldBe "text_too_long"
                answer.structuredContent!!["bomBytes"] shouldBe null
                answer.structuredContent!!["massComplete"]!!.jsonPrimitive.boolean shouldBe false
                answer.text() shouldContain "FRM-001: total mass INCOMPLETE, known part 0.785 kg"
                answer.text() shouldContain "kstep bom --out"
                (answer.bytes() <= 64 * 1024) shouldBe true
            }
            call(listed(items(line("1", 1, partNumber = "p".repeat(200))))).string("omittedReason") shouldBe null
        }

        "the list is whole up to 64 KiB and left out as a whole above".config(timeout = 120.seconds) {
            fun doc(count: Int) =
                document(
                    assembly(
                        items = List(count) { line("${it + 1}", 1, name = "ü€".repeat(100)) },
                        totals = emptyList(),
                    ),
                )
            var low = 1
            var high = 1000
            while (low + 1 < high) {
                val middle = (low + high) / 2
                if (call(listed(doc(middle))).structuredContent!!["bom"] != null) low = middle else high = middle
            }
            val fits = call(listed(doc(low)))
            fits.bom() shouldBe doc(low)
            (fits.bytes() <= 64 * 1024) shouldBe true
            (fits.bytes() > 60 * 1024) shouldBe true
            val over = call(listed(doc(high)))
            over.structuredContent!!["bom"] shouldBe null
            over.string("omittedReason") shouldBe "too_large"
            (over.structuredContent!!["bomBytes"]!!.jsonPrimitive.int > 60 * 1024) shouldBe true
            over.structuredContent!!["lineCount"]!!.jsonPrimitive.int shouldBe high + 1
            over.structuredContent!!["massComplete"]!!.jsonPrimitive.boolean shouldBe false
            over.text() shouldContain "total mass INCOMPLETE"
            (over.bytes() <= 64 * 1024) shouldBe true
        }

        "the text names at most 20 assemblies and says what the mass is" {
            fun top(
                number: String,
                status: String,
                totalKg: Double? = null,
            ) = assembly(
                root =
                    line("0", 0, "assembly", number, each = totalKg, totalKg = totalKg, status = status, reason = null),
                items = emptyList(),
                totals = emptyList(),
                massComplete = status == "complete",
                partsWithoutMass = 0,
            )
            val many =
                listOf(top("A", "complete", 0.785), top("B", "withheld"), top("C", "incomplete")) +
                    List(20) { top("D$it", "complete", 1.0) }
            val answer = call(listed(document(*many.toTypedArray())))
            answer.structuredContent!!["massComplete"]!!.jsonPrimitive.boolean shouldBe false
            val lines = answer.text().lines()
            lines[0] shouldBe "Parts list: 23 assemblies, 23 lines, 0 unused parts."
            lines[1] shouldBe "1. A: 0.785 kg"
            lines[2] shouldBe "2. B: total mass withheld"
            lines[3] shouldBe "3. C: total mass INCOMPLETE"
            lines.size shouldBe 22
            lines.last() shouldBe "... and 3 more"
        }

        "long assembly numbers are never cut in the text" {
            val numbers = listOf("A", "B").map { "p".repeat(199) + it }
            val tops =
                numbers.map {
                    assembly(
                        root = line("0", 0, "assembly", it, status = "incomplete"),
                        items = emptyList(),
                        totals = emptyList(),
                    )
                }
            val lines = call(listed(document(*tops.toTypedArray()))).text().lines()
            lines[1] shouldBe "1. ${numbers[0]}: total mass INCOMPLETE"
            lines[2] shouldBe "2. ${numbers[1]}: total mass INCOMPLETE"
        }

        "every mass reason passes, an unknown one is unknown" {
            val reasons = MassReason.entries.map { it.id } + "no_part_block"
            for (reason in reasons + "evil reason") {
                val answer = call(listed(items(line("1", 1, reason = reason))))
                answer.firstItem()["massReason"]!!.jsonPrimitive.content shouldBe
                    if (reason in reasons) reason else "unknown"
            }
        }

        "failures of the runner keep their kind and show no path" {
            val fake =
                FakeBom {
                    BomRunResponse.Failed(
                        BomFailureKind.BOM_ERROR,
                        "cannot open /Users/someone/a.txt",
                        "KSTEP-B-001",
                        listOf("in $root/x"),
                    )
                }
            val answer = call(fake)
            answer.isError shouldBe true
            answer.string("errorKind") shouldBe "bom_error"
            answer.string("code") shouldBe "KSTEP-B-001"
            answer.text() shouldStartWith "bill_of_materials failed (bom_error): "
            for (secret in listOf("someone", root.fileName.toString())) answer.everything() shouldNotContain secret
        }

        "a throwing runner is an internal error" {
            val answer = call(FakeBom { error("boom /Users/secret/x") })
            answer.string("errorKind") shouldBe "internal_error"
            answer.everything() shouldNotContain "secret"
        }

        "the server runs one parts list at a time".config(timeout = 60.seconds) {
            val running = AtomicInteger()
            val highest = AtomicInteger()
            val runner =
                BomRunner {
                    highest.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    delay(200)
                    running.decrementAndGet()
                    BomRunResponse.Listed(document())
                }
            val server =
                dev.kstep.mcp.buildServer(
                    dev.kstep.mcp.EntityStore(),
                    dev.kstep.mcp.McpCapabilities(bomRunner = runner),
                )
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            val client = Client(clientInfo = Implementation(name = "bom-serial-test", version = "test"))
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
                    val a = async { client.callTool("bill_of_materials", args)!! }
                    val b = async { client.callTool("bill_of_materials", args)!! }
                    a.await().isError shouldBe null
                    b.await().isError shouldBe null
                }
                highest.get() shouldBe 1
            } finally {
                Files.deleteIfExists(script)
            }
        }
    })
