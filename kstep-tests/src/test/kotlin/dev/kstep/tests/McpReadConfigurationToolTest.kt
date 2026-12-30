package dev.kstep.tests

import dev.kstep.mcp.ConfigurationDataReader
import dev.kstep.mcp.ConfigurationReadRequest
import dev.kstep.mcp.ConfigurationReadResponse
import dev.kstep.mcp.tools.registerReadConfigurationTool
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Files

private class FakeConfigurationReader(
    var json: JsonObject?,
) : ConfigurationDataReader {
    var calls = 0

    override suspend fun read(request: ConfigurationReadRequest): ConfigurationReadResponse {
        calls++
        return ConfigurationReadResponse(json)
    }
}

private const val SECRET = "Ada Lovelace"

private fun revision(
    id: String = "B",
    earlier: List<JsonObject>? = null,
    approverName: String? = null,
): JsonObject =
    buildJsonObject {
        put("id", id)
        put("description", JsonNull)
        putJsonObject("approval") {
            put("state", "read")
            put("status", "approved")
            put("text", "approved")
            put("count", 1)
            if (approverName != null) {
                putJsonObject("approver") {
                    put("state", "read")
                    put("personId", "p-1")
                    put("lastName", approverName)
                    put("firstName", JsonNull)
                    put("organization", JsonNull)
                    put("role", JsonNull)
                }
            }
        }
        if (earlier != null) {
            putJsonObject("sequence") {
                put("state", "read")
                put("earlier", JsonArray(earlier))
                put("laterStated", false)
            }
        }
    }

private fun item(
    index: Int,
    productId: String?,
    revision: JsonObject = revision(),
    name: String = "part $index",
): JsonObject =
    buildJsonObject {
        put("kind", "part")
        put("index", index)
        put("productId", productId?.let { JsonPrimitive(it) } ?: JsonNull)
        put("name", name)
        put("revision", revision)
    }

private fun usage(
    index: Int,
    assembly: String? = "A",
    child: String? = "P$index",
): JsonObject =
    buildJsonObject {
        put("assemblyIndex", 0)
        put("assemblyProductId", assembly?.let { JsonPrimitive(it) } ?: JsonNull)
        put("name", "usage $index")
        put("usageId", "U$index")
        putJsonObject("child") {
            put("kind", "part")
            put("index", index)
            put("productId", child?.let { JsonPrimitive(it) } ?: JsonNull)
        }
        putJsonObject("effectivity") {
            put("state", "read")
            putJsonArray("ids") { add("E-$index") }
        }
    }

private fun configuration(
    index: Int,
    vararg designs: String,
): JsonObject =
    buildJsonObject {
        put("id", "CI-$index")
        put("name", "configuration $index")
        putJsonArray("designs") { designs.forEach { d -> addJsonObject { put("productId", d) } } }
    }

private fun request(
    index: Int,
    vararg products: String,
): JsonObject =
    buildJsonObject {
        put("id", "CR-$index")
        putJsonArray("revisions") { products.forEach { p -> addJsonObject { put("productId", p) } } }
    }

private fun order(
    index: Int,
    vararg requests: String,
): JsonObject =
    buildJsonObject {
        put("id", "CO-$index")
        putJsonArray("requests") { requests.forEach { add(it) } }
    }

private fun block(
    status: String,
    extra: Map<String, Any> = emptyMap(),
    lists: Map<String, List<JsonObject>> = emptyMap(),
): JsonObject =
    buildJsonObject {
        put("status", status)
        if (status == "not_read") put("reason", "too large")
        extra.forEach { (k, v) -> if (v is Boolean) put(k, v) else put(k, v as Int) }
        lists.forEach { (k, v) -> put(k, JsonArray(v)) }
    }

private fun document(
    items: List<JsonObject> = emptyList(),
    usages: List<JsonObject> = emptyList(),
    configurations: List<JsonObject> = emptyList(),
    requests: List<JsonObject> = emptyList(),
    orders: List<JsonObject> = emptyList(),
    productIds: List<String> =
        items.mapNotNull {
            (it["productId"] as? JsonPrimitive)
                ?.takeIf { p ->
                    p.isString
                }?.content
        },
    revisions: JsonObject = block(if (items.isEmpty()) "none" else "read"),
    effectivities: JsonObject = block(if (usages.isEmpty()) "none" else "read"),
    configurationBlock: JsonObject? = null,
    changesBlock: JsonObject? = null,
): JsonObject =
    buildJsonObject {
        put("status", "success")
        put("command", "configuration")
        put("items", JsonArray(items))
        put("itemsWithoutRevision", 2)
        put("usages", JsonArray(usages))
        put("productIds", buildJsonArray { productIds.forEach { add(it) } })
        put("revisions", revisions)
        put("effectivities", effectivities)
        put(
            "configurations",
            configurationBlock
                ?: if (configurations.isEmpty()) {
                    block("none")
                } else {
                    block("read", lists = mapOf("items" to configurations))
                },
        )
        put(
            "changes",
            changesBlock
                ?: if (requests.isEmpty() && orders.isEmpty()) {
                    block("none")
                } else {
                    block("read", lists = mapOf("requests" to requests, "orders" to orders))
                },
        )
    }

private fun CallToolResult.text(): String = content.joinToString("") { (it as? TextContent)?.text ?: "" }

private fun CallToolResult.data(): JsonObject = structuredContent!!

private fun CallToolResult.kind(): String? = structuredContent?.get("errorKind")?.jsonPrimitive?.content

private fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject

private fun JsonObject.list(key: String): JsonArray = getValue(key).jsonArray

private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content

private fun JsonObject.section(name: String): JsonObject = obj("sections").obj(name)

private val SECTIONS = listOf("items", "usages", "configurations", "requests", "orders")

private fun JsonObject.listOfSection(section: String): JsonArray? =
    when (section) {
        "items", "usages" -> this[section]?.jsonArray
        "configurations" -> obj("configurations")["items"]?.jsonArray
        else -> obj("changes")[section]?.jsonArray
    }

private fun bytes(element: JsonElement) = element.toString().toByteArray(Charsets.UTF_8).size

@OptIn(ExperimentalMcpApi::class)
class McpReadConfigurationToolTest :
    StringSpec({
        val root = Files.createTempDirectory("kstep-mcp-config").toRealPath()
        Files.writeString(root.resolve("a.step"), "ISO-10303-21;")
        Files.writeString(root.resolve("plain.txt"), "x")
        val outside = Files.createTempDirectory("kstep-mcp-config-out").toRealPath()
        val outsideStep = Files.writeString(outside.resolve("evil.step"), "x")
        val symlinks =
            try {
                Files.createSymbolicLink(root.resolve("link.step"), outsideStep)
                true
            } catch (_: Exception) {
                false
            }
        val reader = FakeConfigurationReader(null)
        val server =
            Server(
                serverInfo = Implementation(name = "kstep-mcp", version = "test"),
                options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
            )
        registerReadConfigurationTool(server, reader, root)
        val client = Client(clientInfo = Implementation(name = "config-test", version = "test"))

        beforeSpec {
            val (clientTransport, serverTransport) = ChannelTransport.createLinkedPair()
            server.createSession(serverTransport)
            client.connect(clientTransport)
        }
        afterSpec {
            client.close()
            root.toFile().deleteRecursively()
            outside.toFile().deleteRecursively()
        }

        suspend fun call(vararg args: Pair<String, Any?>): CallToolResult =
            client.callTool("read_configuration", mapOf("path" to "a.step") + args.toMap())!!

        suspend fun read(
            json: JsonObject,
            vararg args: Pair<String, Any?>,
        ): CallToolResult {
            reader.json = json
            return call(*args)
        }

        fun full(count: Int) =
            document(
                items = (0 until count).map { item(it, if (it % 7 == 0) null else "P$it") },
                usages = (0 until count).map { usage(it) },
                configurations = (0 until count).map { configuration(it, "P$it") },
                requests = (0 until count).map { request(it, "P$it") },
                orders = (0 until count).map { order(it, "CR-$it") },
            )

        "stated is true, false or null, and a reading limit is never false" {
            read(document(items = listOf(item(0, "P0")))).data().str("stated") shouldBe "true"
            val none = read(document())
            none.data().str("stated") shouldBe "false"
            none.text() shouldBe "The file states no configuration data."
            for (flag in listOf("truncated", "detailsTruncated", "sequenceTruncated")) {
                val answer = read(document(revisions = block("read", mapOf(flag to true))))
                withClue(flag) {
                    answer.data().getValue("stated") shouldBe JsonNull
                    answer.text() shouldBe "No configuration data was found, but not all of it was read."
                }
            }
            val notRead = read(document(changesBlock = block("not_read")))
            notRead.data().getValue("stated") shouldBe JsonNull
            val counted = read(document(effectivities = block("read", mapOf("notEvaluated" to 2))))
            counted.data().str("stated") shouldBe "true"
            counted.text() shouldContain "could not be read or assigned"
        }

        "a block that was not read is named, never a zero" {
            val answer = read(document(items = listOf(item(0, "P0")), changesBlock = block("not_read")))
            answer.text() shouldContain "change requests and orders not read"
            answer.text() shouldNotContain "0 change"
            answer.text() shouldContain "Some configuration data was not read"
            answer.text() shouldContain "Statements of the file, not verified."
            answer.data().obj("changes").str("status") shouldBe "not_read"
            answer.data().obj("changes").containsKey("requests") shouldBe false
            answer.data().obj("changes").containsKey("orders") shouldBe false
            val absent = read(document())
            absent.data().obj("configurations").str("status") shouldBe "none"
            absent.data().list("items").shouldBeEmpty()
        }

        "statedForProduct is true, false or null, and an unknown product is told apart" {
            val items = listOf(item(0, "P0"), item(1, "P1"))
            val json = document(items = items, productIds = listOf("P0", "P1", "Q"))
            val found = read(json, "productId" to "P0")
            found.data().str("productMatched") shouldBe "true"
            found.data().str("statedForProduct") shouldBe "true"
            found.data().list("items").size shouldBe 1
            found.data().section("items").str("total") shouldBe "1"

            val empty = read(json, "productId" to "Q")
            empty.data().str("statedForProduct") shouldBe "false"
            empty.text() shouldBe "The file states no configuration data for this product."

            val missing = read(json, "productId" to "NOPE")
            missing.data().str("productMatched") shouldBe "false"
            missing.data().getValue("statedForProduct") shouldBe JsonNull
            missing.text() shouldBe "No part or assembly of the file has this productId."

            for (unsure in listOf(
                document(items = items + item(2, null), productIds = listOf("Q")),
                document(usages = listOf(usage(0, child = null)), productIds = listOf("Q")),
                document(configurations = listOf(configuration(0)), productIds = listOf("Q")),
                document(requests = listOf(request(0)), productIds = listOf("Q")),
                document(orders = listOf(order(0, "CR-gone")), productIds = listOf("Q")),
                document(items = items, productIds = listOf("Q"), changesBlock = block("not_read")),
                document(items = items, productIds = listOf("Q"), revisions = block("read", mapOf("unassigned" to 1))),
            )) {
                val answer = read(unsure, "productId" to "Q")
                answer.data().getValue("statedForProduct") shouldBe JsonNull
                answer.text() shouldContain "part of the file's data was not read or could not be assigned"
            }
        }

        "productId filters every list; orders follow the filtered requests" {
            val json =
                document(
                    items = listOf(item(0, "P0"), item(1, "P1")),
                    usages = listOf(usage(0, "P1", "P0"), usage(1, "A", "P1")),
                    configurations = listOf(configuration(0, "P0"), configuration(1, "P1")),
                    requests = listOf(request(0, "P0"), request(1, "P1")),
                    orders = listOf(order(0, "CR-0"), order(1, "CR-1"), order(2, "CR-0", "CR-1")),
                )
            val data = read(json, "productId" to "P0").data()
            data.list("items").size shouldBe 1
            data.list("usages").size shouldBe 1
            data.obj("configurations").list("items").size shouldBe 1
            data.obj("changes").list("requests").size shouldBe 1
            data.obj("changes").list("orders").map { it.jsonObject.str("id") } shouldBe listOf("CO-0", "CO-2")
        }

        "every section pages to its end by following nextOffset only" {
            val json = full(1000)
            reader.json = json
            for (section in SECTIONS) {
                val collected = ArrayList<JsonElement>()
                var offset = 0
                var calls = 0
                while (true) {
                    val answer = call("section" to section, "offset" to offset)
                    calls++
                    val data = answer.data()
                    bytes(data) shouldBeLessThanOrEqual 64 * 1024
                    data.str("stated") shouldBe "true"
                    for (other in SECTIONS - section) {
                        data.section(other).str("requested") shouldBe "false"
                        data.section(other).str("total") shouldBe "1000"
                        data.section(other).containsKey("nextOffset") shouldBe false
                        data.listOfSection(other) shouldBe null
                    }
                    collected.addAll(data.listOfSection(section)!!)
                    val next = data.section(section).getValue("nextOffset")
                    if (next is JsonNull) {
                        data.str("truncated") shouldBe "false"
                        answer.text() shouldNotContain "read on"
                        break
                    }
                    data.str("truncated") shouldBe "true"
                    answer.text() shouldContain
                        "read on with section \"$section\" and offset ${next.jsonPrimitive.content}."
                    offset = next.jsonPrimitive.content.toInt()
                    calls shouldBeLessThanOrEqual 100
                }
                withClue(section) { collected.size shouldBe 1000 }
                val expected =
                    when (section) {
                        "items", "usages" -> json.list(section)
                        "configurations" -> json.obj("configurations").list("items")
                        else -> json.obj("changes").list(section)
                    }
                withClue(section) { collected shouldBe expected.toList() }
            }
        }

        "without a section all lists get one common limit and the sentence says how to go on" {
            val answer = read(full(1000))
            bytes(answer.data()) shouldBeLessThanOrEqual 64 * 1024
            val returned =
                SECTIONS.map {
                    answer
                        .data()
                        .section(it)
                        .str("returned")
                        .toInt()
                }
            returned.distinct().size shouldBe 1
            answer.data().str("truncated") shouldBe "true"
            answer.text() shouldContain "Not all entries fit; read on with section and offset (see nextOffset)."
        }

        "an offset at or behind the end gives an empty last page, not an error" {
            val json = document(items = listOf(item(0, "P0")))
            for (offset in listOf(1, 50)) {
                val answer = read(json, "section" to "items", "offset" to offset)
                answer.isError shouldBe null
                answer.data().section("items").str("returned") shouldBe "0"
                answer.data().section("items").getValue("nextOffset") shouldBe JsonNull
                answer.data().str("truncated") shouldBe "false"
            }
        }

        "a single entry that is too large is shortened inside and paging still moves on" {
            val earlier = (0 until 900).map { revision("R$it", approverName = "x".repeat(100)) }
            val json = document(items = listOf(item(0, "P0"), item(1, "P1", revision("B", earlier))))
            val first = read(json, "section" to "items", "offset" to 1)
            bytes(first.data()) shouldBeLessThanOrEqual 64 * 1024
            first.data().section("items").str("returned") shouldBe "1"
            first.data().section("items").getValue("nextOffset") shouldBe JsonNull
            first.data().str("truncated") shouldBe "true"
            val cut =
                first
                    .data()
                    .list("cut")
                    .single()
                    .jsonObject
            cut.str("path") shouldBe "items.revision.sequence.earlier"
            cut.str("index") shouldBe "1"
            cut.str("total") shouldBe "900"
            first.text() shouldContain "Some entries were shortened; see cut."
            first.text() shouldNotContain "read on"
        }

        "long texts are shortened once in cut, large characters count as bytes" {
            val long = "\u20AC".repeat(2000)
            val quotes = "\"\\".repeat(500)
            val items = (0 until 300).map { item(it, "P$it", name = if (it % 2 == 0) long else quotes) }
            val answer = read(document(items = items), "section" to "items")
            bytes(answer.data()) shouldBeLessThanOrEqual 64 * 1024
            answer.data().list("cut").map { it.jsonObject.str("path") } shouldBe listOf("text")
            answer
                .data()
                .list("items")
                .first()
                .jsonObject
                .str("name")
                .length shouldBe 512
        }

        "control, bidi, format, private use and unpaired surrogate characters become U+FFFD" {
            val name = "a\u0007b\u202Ec\u200Bd\uE000e\uD800f\u2028g\u2029h\uD83D\uDE00i"
            val data = read(document(items = listOf(item(0, "P\u00010", name = name)))).data()
            val shown = data.list("items").single().jsonObject
            shown.str("name") shouldBe "a\uFFFDb\uFFFDc\uFFFDd\uFFFDe\uFFFDf\uFFFDg\uFFFDh\uD83D\uDE00i"
            shown.str("productId") shouldBe "P\uFFFD0"
            val byId = read(document(items = listOf(item(0, "P\u00010"))), "productId" to "P\u00010")
            byId.data().str("productMatched") shouldBe "true"
        }

        "a worker result with a wrong shape is invalid_result and names no value" {
            val deep =
                revision("A", listOf(revision("B", listOf(revision("C", listOf(revision(SECRET)))))))
            val ok = document(items = listOf(item(0, "P0", approverName(SECRET))))

            fun broken(change: (MutableMap<String, JsonElement>) -> Unit) =
                JsonObject(LinkedHashMap<String, JsonElement>(ok).also(change))
            val wrong =
                listOf(
                    document(items = listOf(item(0, "P0", deep))),
                    broken { it["extra"] = JsonPrimitive(SECRET) },
                    broken { it.remove("usages") },
                    broken { it["itemsWithoutRevision"] = JsonPrimitive(-1) },
                    broken { it["revisions"] = block("maybe") },
                    broken { it["productIds"] = JsonPrimitive(SECRET) },
                    broken {
                        it["items"] =
                            JsonArray(listOf(JsonObject(item(0, "P0") + ("unknown" to JsonPrimitive(SECRET)))))
                    },
                )
            for (json in wrong) {
                val answer = read(json)
                answer.isError shouldBe true
                answer.kind() shouldBe "invalid_result"
                (answer.text() + answer.structuredContent) shouldNotContain SECRET
            }
            read(document(items = listOf(item(0, "P0", revision("A", listOf(revision("B"))))))).isError shouldBe null
        }

        "a lot size up to the maximum is read, a number behind the Int range is invalid_result" {
            fun withSize(size: Long): JsonObject {
                val range =
                    buildJsonObject {
                        put("id", "L")
                        put("kind", "lot")
                        put("lot", "L-7")
                        put("size", size)
                    }
                val effectivity =
                    buildJsonObject {
                        put("state", "read")
                        putJsonArray("ids") { add("E-0") }
                        put("ranges", JsonArray(listOf(range)))
                    }
                return document(usages = listOf(JsonObject(usage(0) + ("effectivity" to effectivity))))
            }
            for (size in listOf(999_999_999L, 1_000_000_000L, Int.MAX_VALUE.toLong())) {
                val answer = read(withSize(size))
                withClue(size) {
                    answer.isError shouldBe null
                    answer
                        .data()
                        .list("usages")
                        .single()
                        .jsonObject
                        .obj("effectivity")
                        .list("ranges")
                        .single()
                        .jsonObject
                        .str("size") shouldBe size.toString()
                }
            }
            for (size in listOf(2_147_483_648L, 9_999_999_999L, 10_000_000_000L)) {
                val answer = read(withSize(size))
                withClue(size) {
                    answer.isError shouldBe true
                    answer.kind() shouldBe "invalid_result"
                }
            }
        }

        "personal data is only in structuredContent" {
            val answer = read(document(items = listOf(item(0, "P0", approverName(SECRET)))))
            answer.data().toString() shouldContain SECRET
            answer.text() shouldNotContain SECRET
            answer.data().containsKey("productIds") shouldBe false
            ConfigurationReadResponse(answer.data()).toString() shouldNotContain SECRET
        }

        "worker errors are mapped like the ones of measure" {
            fun error(kind: String) =
                buildJsonObject {
                    put("status", "error")
                    put("errorKind", kind)
                    put("message", "boom")
                }
            read(error("geometry_unavailable")).kind() shouldBe "geometry_unavailable"
            read(error("limit_exceeded")).kind() shouldBe "limit_exceeded"
            read(error("not_step")).kind() shouldBe "not_step"
            read(error("strange")).kind() shouldBe "invalid_result"
            read(buildJsonObject { put("status", "other") }).kind() shouldBe "invalid_result"
            reader.json = null
            val none = call()
            none.kind() shouldBe "invalid_result"
            none.text() shouldContain "read_configuration failed (invalid_result)"
        }

        "bad arguments and paths are refused before the worker runs" {
            reader.json = document()
            val before = reader.calls
            val bad =
                listOf<Map<String, Any?>>(
                    mapOf("path" to "a.step", "offset" to 0),
                    mapOf("path" to "a.step", "section" to "nothing"),
                    mapOf("path" to "a.step", "section" to "items", "offset" to -1),
                    mapOf("path" to "a.step", "section" to "items", "offset" to "1"),
                    mapOf("path" to "a.step", "productId" to ""),
                    mapOf("path" to "a.step", "productId" to "p".repeat(257)),
                    mapOf("path" to "a.step", "limit" to 1),
                    mapOf("path" to "plain.txt"),
                    mapOf("path" to "../a.step"),
                    mapOf("path" to outsideStep.toString()),
                    emptyMap(),
                ) + if (symlinks) listOf(mapOf("path" to "link.step")) else emptyList()
            for (args in bad) {
                val answer = client.callTool("read_configuration", args)!!
                withClue(args) { answer.isError shouldBe true }
            }
            reader.calls shouldBe before
        }
    })

private fun approverName(name: String) = revision("B", approverName = name)
