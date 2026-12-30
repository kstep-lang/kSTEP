package dev.kstep.mcp.tools

import dev.kstep.geometry.StepContainer
import dev.kstep.mcp.ConfigurationDataReader
import dev.kstep.mcp.ConfigurationReadRequest
import dev.kstep.mcp.ToolInputException
import dev.kstep.mcp.configurationReadFailedError
import dev.kstep.mcp.limitExceededError
import dev.kstep.mcp.mcpToolCall
import io.github.oshai.kotlinlogging.KotlinLogging
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

internal const val READ_CONFIGURATION_TOOL = "read_configuration"
internal const val MAX_CONFIGURATION_RESPONSE_BYTES = 64 * 1024
internal const val MAX_CONFIGURATION_TEXT_CHARS = 512

private const val MAX_PRODUCT_ID_CHARS = 256
private const val MAX_OFFSET = 999_999_999

// More entries of one list never fit into the response: the smallest entry is longer than 16 bytes.
private const val MAX_ENTRIES_PER_LIST = 4096

private val INPUT_SCHEMA =
    ToolSchema(
        properties =
            buildJsonObject {
                putJsonObject("path") {
                    put("type", "string")
                    put(
                        "description",
                        "STEP file (*.step, *.stp or compressed *.stpZ), relative to the server's working folder.",
                    )
                }
                putJsonObject("productId") {
                    put("type", "string")
                    put("description", "Read one product only (exact product id, 1 to 256 characters).")
                }
                putJsonObject("section") {
                    put("type", "string")
                    put("description", "Read one list only.")
                    putJsonArray("enum") { ConfigurationSection.entries.forEach { add(it.id) } }
                }
                putJsonObject("offset") {
                    put("type", "integer")
                    put("minimum", 0)
                    put("description", "First entry of the list; only together with section.")
                }
            },
        required = listOf("path"),
    )

private const val DESCRIPTION =
    "Reads what a STEP file in the working folder states about revisions, approval status, approver and date, " +
        "earlier revisions, effectivity of assembly usages, configuration items, change requests and change orders, " +
        "in a separate, time-limited process; it runs no code. The values are statements of the file, not a verified " +
        "approval. The answer can contain personal data (names, person ids, organizations and roles of approvers and " +
        "requesters); it goes to the MCP client and whatever model that client uses. At most 64 KiB per answer: " +
        "sections gives the total of each list. To read a long list, call again with section and offset set to its " +
        "nextOffset; the list is complete when nextOffset is null. Give productId to read one product only. Needs " +
        "the OCCT geometry bridge; without it the tool answers geometry_unavailable."

/**
 * Registers `read_configuration` (ADR-0240). Only called when the server was started with
 * `--allow-configuration-read`. The tool reads a STEP file in a separate, time-limited process and never runs a script.
 */
fun registerReadConfigurationTool(
    server: Server,
    reader: ConfigurationDataReader,
    workDir: Path = Path.of("").toRealPath(),
) {
    val root = workDir.toRealPath()
    server.addTool(
        name = READ_CONFIGURATION_TOOL,
        description = DESCRIPTION,
        inputSchema = INPUT_SCHEMA,
    ) { request ->
        mcpToolCall(READ_CONFIGURATION_TOOL) {
            val args = request.arguments ?: JsonObject(emptyMap())
            val unknown = args.keys - setOf("path", "productId", "section", "offset")
            if (unknown.isNotEmpty()) throw ToolInputException("unknown argument: ${unknown.first().take(40)}")
            val query = configurationQuery(args)
            val file =
                resolveExistingFile(
                    root,
                    strictString(args["path"], "path") ?: throw ToolInputException("path is required"),
                    "path",
                    StepContainer.STEP_SUFFIXES,
                    ignoreCase = true,
                )
            logger.info { "read_configuration started" }
            toResult(reader.read(ConfigurationReadRequest(file)).json, query)
        }
    }
}

/** The checked arguments. Not a `data class`: the product id is a value of the caller. */
internal class ConfigurationQuery(
    val productId: String?,
    val section: ConfigurationSection?,
    val offset: Int,
)

private fun configurationQuery(args: JsonObject): ConfigurationQuery {
    val productId = strictString(args["productId"], "productId")
    if (productId != null && productId.length !in 1..MAX_PRODUCT_ID_CHARS) {
        throw ToolInputException("productId must have 1 to $MAX_PRODUCT_ID_CHARS characters")
    }
    val sectionName = strictString(args["section"], "section")
    val section =
        sectionName?.let { name ->
            ConfigurationSection.entries.firstOrNull { it.id == name }
                ?: throw ToolInputException(
                    "section must be one of ${ConfigurationSection.entries.joinToString(", ") { it.id }}",
                )
        }
    val offset = strictInt(args["offset"], "offset", 0, MAX_OFFSET)
    if (offset != null && section == null) throw ToolInputException("offset needs section")
    // The same replacement as for the file: only the cleaned value can be seen by the client.
    return ConfigurationQuery(productId?.let { shownConfigurationText(it) }, section, offset ?: 0)
}

private fun toResult(
    json: JsonObject?,
    query: ConfigurationQuery,
): CallToolResult {
    if (json == null) return configurationReadFailedError("invalid_result", "the worker produced no readable result")
    return when ((json["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
        "success" ->
            try {
                val answer = configurationAnswer(configurationDocument(json), query)
                CallToolResult(
                    content = listOf(TextContent(text = configurationText(answer, query.section))),
                    structuredContent = answer,
                )
            } catch (e: ConfigurationDocumentException) {
                configurationReadFailedError("invalid_result", e.message.orEmpty())
            }
        "error" -> errorResult(json)
        else -> configurationReadFailedError("invalid_result", "the worker result has no status")
    }
}

private fun errorResult(json: JsonObject): CallToolResult {
    val kind = cleanText(json["errorKind"], 40).orEmpty()
    val message = cleanText(json["message"], 300) ?: kind.ifBlank { "the read failed" }
    return when {
        kind == "limit_exceeded" || kind == "file_too_large" -> limitExceededError(message)
        kind == "geometry_unavailable" ->
            configurationReadFailedError(
                "geometry_unavailable",
                "read_configuration needs the OCCT geometry bridge, which is not available: $message",
            )
        kind in STEP_READ_ERROR_KINDS -> configurationReadFailedError(kind, message)
        else -> configurationReadFailedError("invalid_result", "the worker reported an unknown error")
    }
}

private val COUNTERS =
    listOf(
        "notEvaluated",
        "unassigned",
        "unrecognised",
        "relationshipsNotEvaluated",
        "relationshipsUnrecognised",
    )

private val CUT_FLAGS = listOf("truncated", "detailsTruncated", "sequenceTruncated")

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.number(key: String): Int = (this[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0

private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.content == "true"

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.map { it as JsonObject } ?: emptyList()

private fun ConfigurationDocument.list(section: ConfigurationSection): List<JsonObject> = lists.getValue(section)

private fun ConfigurationDocument.hasEntries(): Boolean = lists.values.any { it.isNotEmpty() }

private fun ConfigurationDocument.hasCounters(): Boolean =
    blocks.values.any { block -> COUNTERS.any { block.number(it) > 0 } }

private fun ConfigurationDocument.hasNotReadOrCutBlock(): Boolean =
    blocks.values.any { block -> block.text("status") == "not_read" || CUT_FLAGS.any { block.flag(it) } }

/** The lists of one product. Blocks, counters and [ConfigurationDocument.itemsWithoutRevision] stay those of the file. */
internal fun filterByProduct(
    document: ConfigurationDocument,
    productId: String,
): ConfigurationDocument {
    val requests =
        document.list(ConfigurationSection.REQUESTS).filter { request ->
            request.objects("revisions").any { it.text("productId") == productId }
        }
    val requestIds = requests.mapTo(HashSet()) { it.text("id") }
    val lists =
        mapOf(
            ConfigurationSection.ITEMS to
                document.list(ConfigurationSection.ITEMS).filter { it.text("productId") == productId },
            ConfigurationSection.USAGES to
                document.list(ConfigurationSection.USAGES).filter { usage ->
                    usage.text("assemblyProductId") == productId ||
                        (usage["child"] as JsonObject).text("productId") == productId
                },
            ConfigurationSection.CONFIGURATIONS to
                document.list(ConfigurationSection.CONFIGURATIONS).filter { item ->
                    item.objects("designs").any { it.text("productId") == productId }
                },
            ConfigurationSection.REQUESTS to requests,
            ConfigurationSection.ORDERS to
                document.list(ConfigurationSection.ORDERS).filter { order ->
                    (order["requests"] as JsonArray).any { (it as JsonPrimitive).content in requestIds }
                },
        )
    return ConfigurationDocument(lists, document.blocks, document.itemsWithoutRevision, document.productIds)
}

/** Whether the file states configuration data: `null` when it cannot be said. */
internal fun statedOf(document: ConfigurationDocument): Boolean? =
    when {
        document.hasEntries() || document.hasCounters() -> true
        document.blocks.values.all { it.text("status") == "none" } -> false
        else -> null
    }

// an entry whose product cannot be told could belong to any product
private fun hasEntryWithoutProduct(document: ConfigurationDocument): Boolean {
    val requestIds = document.list(ConfigurationSection.REQUESTS).mapTo(HashSet()) { it.text("id") }
    return document.list(ConfigurationSection.ITEMS).any { it.text("productId") == null } ||
        document.list(ConfigurationSection.USAGES).any {
            it.text("assemblyProductId") == null || (it["child"] as JsonObject).text("productId") == null
        } ||
        document.list(ConfigurationSection.CONFIGURATIONS).any { it.objects("designs").isEmpty() } ||
        document.list(ConfigurationSection.REQUESTS).any { it.objects("revisions").isEmpty() } ||
        document.list(ConfigurationSection.ORDERS).any { order ->
            val named = order["requests"] as JsonArray
            named.isEmpty() || named.any { (it as JsonPrimitive).content !in requestIds }
        }
}

/** Whether the file states something about the product: `null` when it cannot be said. */
internal fun statedForProductOf(
    whole: ConfigurationDocument,
    filtered: ConfigurationDocument,
    matched: Boolean,
): Boolean? =
    when {
        !matched -> null
        filtered.hasEntries() -> true
        whole.hasNotReadOrCutBlock() || whole.hasCounters() || hasEntryWithoutProduct(whole) -> null
        else -> false
    }

// Builds one answer: cuts texts and inner lists and records what was cut.
private class Cutter(
    private val innerLimit: Int,
) {
    val cuts = ArrayList<JsonObject>()
    private var textCut = false

    fun copy(element: JsonElement): JsonElement =
        when (element) {
            is JsonObject -> JsonObject(element.mapValues { copy(it.value) })
            is JsonArray -> JsonArray(element.map { copy(it) })
            is JsonPrimitive -> if (element.isString) JsonPrimitive(shortened(element.content)) else element
        }

    private fun shortened(text: String): String {
        if (text.length <= MAX_CONFIGURATION_TEXT_CHARS) return text
        if (!textCut) {
            textCut = true
            cuts += buildJsonObject { put("path", "text") }
        }
        var end = MAX_CONFIGURATION_TEXT_CHARS
        if (text[end - 1].isHighSurrogate()) end--
        return text.substring(0, end)
    }

    fun entry(
        section: ConfigurationSection,
        index: Int,
        entry: JsonObject,
    ): JsonObject {
        var cut = entry
        for (path in INNER_LISTS.getValue(section)) cut = cutList(cut, path, section, index, path)
        return copy(cut) as JsonObject
    }

    private fun cutList(
        source: JsonObject,
        path: List<String>,
        section: ConfigurationSection,
        index: Int,
        full: List<String>,
    ): JsonObject {
        val key = path.first()
        val child = source[key] ?: return source
        if (path.size > 1) {
            return JsonObject(source + (key to cutList(child as JsonObject, path.drop(1), section, index, full)))
        }
        val list = child as JsonArray
        if (list.size <= innerLimit) return source
        cuts +=
            buildJsonObject {
                put("path", "${section.id}.${full.joinToString(".")}")
                put("index", index)
                put("total", list.size)
            }
        return JsonObject(source + (key to JsonArray(list.take(innerLimit))))
    }
}

private val INNER_LISTS: Map<ConfigurationSection, List<List<String>>> =
    mapOf(
        ConfigurationSection.ITEMS to listOf(listOf("revision", "sequence", "earlier")),
        ConfigurationSection.USAGES to listOf(listOf("effectivity", "ids"), listOf("effectivity", "ranges")),
        ConfigurationSection.CONFIGURATIONS to listOf(listOf("designs")),
        ConfigurationSection.REQUESTS to listOf(listOf("revisions")),
        ConfigurationSection.ORDERS to listOf(listOf("requests")),
    )

// What one attempt of the answer contains: of each requested list `counts` entries from `offset`.
private class Plan(
    val document: ConfigurationDocument,
    val head: Map<String, JsonElement>,
    val requested: ConfigurationSection?,
    val offset: Int,
) {
    fun available(section: ConfigurationSection): Int = maxOf(0, document.list(section).size - offset)

    private fun requested(section: ConfigurationSection) = requested == null || requested == section

    fun build(
        limit: Int,
        innerLimit: Int = Int.MAX_VALUE,
    ): JsonObject {
        val cutter = Cutter(innerLimit)
        val lists = HashMap<ConfigurationSection, JsonArray>()
        var more = false
        val sections =
            buildJsonObject {
                for (section in ConfigurationSection.entries) {
                    val total = document.list(section).size
                    putJsonObject(section.id) {
                        put("total", total)
                        put("requested", requested(section))
                        if (requested(section)) {
                            val from = minOf(offset, total)
                            val count = minOf(limit, available(section))
                            lists[section] =
                                JsonArray(
                                    (from until from + count).map {
                                        cutter.entry(section, it, document.list(section)[it])
                                    },
                                )
                            val next = if (from + count < total) from + count else null
                            if (next != null) more = true
                            put("offset", offset)
                            put("returned", count)
                            put("nextOffset", next?.let { JsonPrimitive(it) } ?: JsonNull)
                        }
                    }
                }
            }

        // a list of a block that was not read is left out: an empty one would look like "nothing there"
        fun block(
            name: String,
            vararg of: Pair<String, ConfigurationSection>,
        ): JsonObject {
            val source = cutter.copy(document.blocks.getValue(name)) as JsonObject
            val withLists =
                of.mapNotNull { (key, section) ->
                    lists[section]
                        ?.takeIf { it.isNotEmpty() || source.text("status") != "not_read" }
                        ?.let { key to it }
                }
            return JsonObject(source + withLists)
        }
        return buildJsonObject {
            head.forEach { (key, value) -> put(key, value) }
            put("sections", sections)
            lists[ConfigurationSection.ITEMS]?.let { put("items", it) }
            put("itemsWithoutRevision", document.itemsWithoutRevision)
            lists[ConfigurationSection.USAGES]?.let { put("usages", it) }
            put("revisions", block("revisions"))
            put("effectivities", block("effectivities"))
            put("configurations", block("configurations", "items" to ConfigurationSection.CONFIGURATIONS))
            put(
                "changes",
                block(
                    "changes",
                    "requests" to ConfigurationSection.REQUESTS,
                    "orders" to ConfigurationSection.ORDERS,
                ),
            )
            put("truncated", more || cutter.cuts.isNotEmpty())
            put("cut", JsonArray(cutter.cuts.toList()))
        }
    }
}

private fun JsonObject.fits(): Boolean = toString().toByteArray(Charsets.UTF_8).size <= MAX_CONFIGURATION_RESPONSE_BYTES

// The longest prefix from the offset that fits, at least one entry. Only logarithmically many serialisations.
private fun sectionAnswer(
    plan: Plan,
    section: ConfigurationSection,
): JsonObject {
    val available = minOf(plan.available(section), MAX_ENTRIES_PER_LIST)
    val all = plan.build(available)
    if (all.fits()) return all
    var low = 0
    var high = available - 1
    while (low < high) {
        val middle = (low + high + 1) / 2
        if (plan.build(middle).fits()) low = middle else high = middle - 1
    }
    if (low > 0) return plan.build(low)
    // Not even one entry fits: its inner lists are shortened.
    var innerLimit = MAX_ENTRIES_PER_LIST
    var answer = plan.build(1, innerLimit)
    while (!answer.fits() && innerLimit > 0) {
        innerLimit /= 2
        answer = plan.build(1, innerLimit)
    }
    return answer
}

// One common limit for all lists, halved until the answer fits.
private fun wholeAnswer(plan: Plan): JsonObject {
    var limit = MAX_ENTRIES_PER_LIST
    var answer = plan.build(limit)
    while (!answer.fits() && limit > 0) {
        limit /= 2
        answer = plan.build(limit)
    }
    return answer
}

/** The `structuredContent` of an answer: at most [MAX_CONFIGURATION_RESPONSE_BYTES] bytes of UTF-8. */
internal fun configurationAnswer(
    document: ConfigurationDocument,
    query: ConfigurationQuery,
): JsonObject {
    val head = LinkedHashMap<String, JsonElement>()

    fun flag(value: Boolean?): JsonElement = value?.let { JsonPrimitive(it) } ?: JsonNull
    head["status"] = JsonPrimitive("ok")
    head["source"] = JsonPrimitive("step_file")
    head["stated"] = flag(statedOf(document))
    var shown = document
    val productId = query.productId
    if (productId != null) {
        shown = filterByProduct(document, productId)
        val matched = productId in document.productIds
        head["productMatched"] = JsonPrimitive(matched)
        head["statedForProduct"] = flag(statedForProductOf(document, shown, matched))
    }
    val plan = Plan(shown, head, query.section, query.offset)
    return if (query.section == null) wholeAnswer(plan) else sectionAnswer(plan, query.section)
}

private fun countsSentence(answer: JsonObject): String {
    val sections = answer["sections"] as JsonObject

    fun total(section: ConfigurationSection) = (sections[section.id] as JsonObject).number("total")

    fun notRead(block: String) = (answer[block] as JsonObject).text("status") == "not_read"
    val parts =
        listOf(
            if (notRead("revisions")) {
                "revisions not read"
            } else {
                "${total(ConfigurationSection.ITEMS)} item(s) with a revision"
            },
            if (notRead("effectivities")) {
                "effectivity not read"
            } else {
                "${total(ConfigurationSection.USAGES)} usage(s) with effectivity"
            },
            if (notRead("configurations")) {
                "configuration items not read"
            } else {
                "${total(ConfigurationSection.CONFIGURATIONS)} configuration item(s)"
            },
            if (notRead("changes")) {
                "change requests and orders not read"
            } else {
                "${total(ConfigurationSection.REQUESTS)} change request(s), " +
                    "${total(ConfigurationSection.ORDERS)} change order(s)"
            },
        )
    return "Read configuration data: ${parts.joinToString(", ")}."
}

/** The answer text: fixed sentences and numbers only, never a value of the file. */
internal fun configurationText(
    answer: JsonObject,
    section: ConfigurationSection?,
): String {
    val sections = answer["sections"] as JsonObject
    val anyTotal = sections.values.any { (it as JsonObject).number("total") > 0 }
    val stated = (answer["stated"] as JsonPrimitive).content
    val main =
        when {
            answer["productMatched"]?.let { !answer.flag("productMatched") } == true ->
                "No part or assembly of the file has this productId."
            answer["statedForProduct"] != null -> {
                when ((answer["statedForProduct"] as JsonPrimitive).content) {
                    "true" -> countsSentence(answer)
                    "false" -> "The file states no configuration data for this product."
                    else ->
                        "No configuration data was found for this product, but part of the file's data was not " +
                            "read or could not be assigned."
                }
            }
            stated == "false" -> "The file states no configuration data."
            stated == "null" -> "No configuration data was found, but not all of it was read."
            anyTotal -> countsSentence(answer)
            else ->
                "The file states configuration data that could not be read or assigned; see the counters of each " +
                    "block."
        }
    val sentences = mutableListOf(main)
    val notRead =
        listOf("revisions", "effectivities", "configurations", "changes").any { name ->
            val block = answer[name] as JsonObject
            block.text("status") == "not_read" || CUT_FLAGS.any { block.flag(it) }
        }
    if (notRead && stated != "null") {
        sentences += "Some configuration data was not read; see the status of each block."
    }
    val next =
        sections.entries.firstNotNullOfOrNull { (name, value) ->
            (value as JsonObject)["nextOffset"]?.takeIf { it !is JsonNull }?.let { name to it }
        }
    if (next != null) {
        sentences +=
            if (section != null) {
                "More entries follow; read on with section \"${section.id}\" and offset ${next.second}."
            } else {
                "Not all entries fit; read on with section and offset (see nextOffset)."
            }
    }
    if ((answer["cut"] as JsonArray).isNotEmpty()) sentences += "Some entries were shortened; see cut."
    if (sections.values.any { (it as JsonObject).number("returned") > 0 }) {
        sentences += "Statements of the file, not verified."
    }
    return sentences.joinToString(" ")
}
