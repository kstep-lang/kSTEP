package dev.kstep.mcp.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The result document of the configuration worker is hostile input (ADR-0240): every object is rebuilt from known
// keys, with checked types and word lists. No message of this file contains a value of the document.

internal const val MAX_CONFIGURATION_DEPTH = 12

/** The document is not what the worker is expected to write. The message is fixed text. */
internal class ConfigurationDocumentException(
    message: String,
) : Exception(message)

/** The five lists of the answer, in the order of the answer. */
internal enum class ConfigurationSection(
    val id: String,
) {
    ITEMS("items"),
    USAGES("usages"),
    CONFIGURATIONS("configurations"),
    REQUESTS("requests"),
    ORDERS("orders"),
}

/** The checked document. Not a `data class`: the values can be personal data. */
internal class ConfigurationDocument(
    val lists: Map<ConfigurationSection, List<JsonObject>>,
    /** `revisions`, `effectivities`, `configurations` and `changes`, without their lists. */
    val blocks: Map<String, JsonObject>,
    val itemsWithoutRevision: Int,
    /** All product ids of parts and assemblies; never part of an answer. */
    val productIds: Set<String>,
)

/**
 * The text as it may be shown: control, format, private use, line and paragraph separator characters and unpaired
 * surrogates become U+FFFD, checked per code point.
 */
internal fun shownConfigurationText(raw: String): String {
    val out = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val codePoint = raw.codePointAt(i)
        i += Character.charCount(codePoint)
        when (Character.getType(codePoint).toByte()) {
            Character.CONTROL,
            Character.FORMAT,
            Character.PRIVATE_USE,
            Character.SURROGATE,
            Character.LINE_SEPARATOR,
            Character.PARAGRAPH_SEPARATOR,
            -> out.append('\uFFFD')
            else -> out.appendCodePoint(codePoint)
        }
    }
    return out.toString()
}

private sealed interface Rule

private data object Text : Rule

private data object NullableText : Rule

private data object Count : Rule

private data object Flag : Rule

private class Word(
    val words: Set<String>,
    val nullable: Boolean = false,
) : Rule

private class Obj(
    val required: Map<String, Rule>,
    val optional: Map<String, Rule> = emptyMap(),
) : Rule

private class Arr(
    val element: Rule,
) : Rule

/** A rule that refers to itself (an earlier revision is a revision). */
private class Ref(
    val rule: () -> Rule,
) : Rule

private fun words(vararg w: String) = Word(w.toSet())

private val BLOCK_STATUS = words("read", "none", "not_read")
private val DETAIL_STATE = words("none", "read", "ambiguous", "unreadable")
private val PART_KIND = words("part", "assembly")

private val APPROVER =
    Obj(
        mapOf("state" to DETAIL_STATE),
        listOf("personId", "lastName", "firstName", "organization", "role").associateWith { NullableText },
    )

private val APPROVAL =
    Obj(
        mapOf(
            "state" to words("none", "read", "unknown", "conflicting"),
            "status" to Word(setOf("approved", "not_yet_approved", "disapproved", "withdrawn"), nullable = true),
            "text" to NullableText,
            "count" to Count,
        ),
        mapOf("approver" to APPROVER, "date" to Obj(mapOf("state" to DETAIL_STATE, "value" to NullableText))),
    )

private val REVISION: Rule =
    Obj(
        mapOf("id" to NullableText, "description" to NullableText, "approval" to APPROVAL),
        mapOf(
            "sequence" to
                Obj(
                    mapOf(
                        "state" to words("none", "read", "ambiguous", "invalid", "unreadable"),
                        "earlier" to Arr(Ref { REVISION }),
                        "laterStated" to Flag,
                    ),
                ),
        ),
    )

private val EFFECTIVITY =
    Obj(
        mapOf("state" to words("read", "not_evaluated", "invalid", "unreadable"), "ids" to Arr(Text)),
        mapOf(
            "ranges" to
                Arr(
                    Obj(
                        mapOf("id" to Text, "kind" to words("dates", "serial", "lot")),
                        mapOf(
                            "from" to Text,
                            "until" to Text,
                            "to" to Text,
                            "lot" to Text,
                            "size" to Count,
                            "unit" to Text,
                        ),
                    ),
                ),
        ),
    )

private val ITEM =
    Obj(
        mapOf(
            "kind" to PART_KIND,
            "index" to Count,
            "productId" to NullableText,
            "name" to Text,
            "revision" to REVISION,
        ),
    )

private val USAGE =
    Obj(
        mapOf(
            "assemblyIndex" to Count,
            "assemblyProductId" to NullableText,
            "name" to Text,
            "usageId" to NullableText,
            "child" to Obj(mapOf("kind" to PART_KIND, "index" to Count, "productId" to NullableText)),
            "effectivity" to EFFECTIVITY,
        ),
    )

private val DESIGN = Obj(mapOf("productId" to Text), mapOf("revision" to Text))

private val CONFIGURATION =
    Obj(
        mapOf("id" to Text, "name" to Text, "designs" to Arr(DESIGN)),
        mapOf(
            "description" to Text,
            "purpose" to Text,
            "concept" to
                Obj(mapOf("id" to Text, "name" to Text), mapOf("description" to Text, "marketSegment" to Text)),
        ),
    )

private val REQUEST =
    Obj(
        mapOf("id" to Text, "revisions" to Arr(DESIGN)),
        mapOf(
            "version" to Text,
            "purpose" to Text,
            "description" to Text,
            "requester" to
                Obj(
                    mapOf("state" to DETAIL_STATE),
                    listOf("personId", "lastName", "firstName", "organization").associateWith { Text },
                ),
        ),
    )

private val ORDER = Obj(mapOf("id" to Text, "requests" to Arr(Text)), mapOf("description" to Text))

private fun block(
    counters: List<String>,
    flags: List<String> = listOf("truncated"),
    lists: Map<String, Rule> = emptyMap(),
): Obj =
    Obj(
        mapOf("status" to BLOCK_STATUS),
        buildMap {
            put("reason", Text)
            counters.forEach { put(it, Count) }
            flags.forEach { put(it, Flag) }
            putAll(lists)
        },
    )

private val DOCUMENT =
    Obj(
        mapOf(
            "status" to words("success"),
            "command" to words("configuration"),
            "items" to Arr(ITEM),
            "itemsWithoutRevision" to Count,
            "usages" to Arr(USAGE),
            "productIds" to Arr(Text),
            "revisions" to
                block(
                    listOf(
                        "notEvaluated",
                        "unassigned",
                        "unrecognised",
                        "relationshipsNotEvaluated",
                        "relationshipsUnrecognised",
                    ),
                    listOf("truncated", "detailsTruncated", "sequenceTruncated"),
                ),
            "effectivities" to block(listOf("notEvaluated", "unassigned", "unrecognised")),
            "configurations" to
                block(listOf("notEvaluated", "unrecognised"), lists = mapOf("items" to Arr(CONFIGURATION))),
            "changes" to
                block(
                    listOf("notEvaluated", "unrecognised"),
                    lists = mapOf("requests" to Arr(REQUEST), "orders" to Arr(ORDER)),
                ),
        ),
    )

private fun invalid(): Nothing = throw ConfigurationDocumentException("the worker result has an unexpected shape")

// Iterative, so that the depth of a hostile document never costs stack.
private fun requireDepth(root: JsonElement) {
    val pending = ArrayDeque<Pair<JsonElement, Int>>()
    pending.add(root to 1)
    while (pending.isNotEmpty()) {
        val (element, depth) = pending.removeLast()
        val children =
            when (element) {
                is JsonObject -> element.values
                is JsonArray -> element
                else -> continue
            }
        if (depth > MAX_CONFIGURATION_DEPTH) invalid()
        children.forEach { pending.add(it to depth + 1) }
    }
}

private fun rebuild(
    element: JsonElement,
    rule: Rule,
): JsonElement {
    fun text(e: JsonElement): JsonPrimitive {
        val primitive = e as? JsonPrimitive
        if (primitive == null || !primitive.isString) invalid()
        return JsonPrimitive(shownConfigurationText(primitive.content))
    }
    return when (rule) {
        Text -> text(element)
        NullableText -> if (element is JsonNull) JsonNull else text(element)
        Count -> {
            val primitive = element as? JsonPrimitive
            if (primitive == null || primitive.isString || !COUNT_TEXT.matches(primitive.content)) invalid()
            JsonPrimitive(primitive.content.toIntOrNull() ?: invalid())
        }
        Flag -> {
            val primitive = element as? JsonPrimitive
            if (primitive == null || primitive.isString) invalid()
            when (primitive.content) {
                "true" -> JsonPrimitive(true)
                "false" -> JsonPrimitive(false)
                else -> invalid()
            }
        }
        is Word -> {
            if (element is JsonNull) {
                if (!rule.nullable) invalid()
                return JsonNull
            }
            val primitive = element as? JsonPrimitive
            if (primitive == null || !primitive.isString || primitive.content !in rule.words) invalid()
            JsonPrimitive(primitive.content)
        }
        is Obj -> {
            val source = element as? JsonObject ?: invalid()
            if (source.keys.any { it !in rule.required && it !in rule.optional }) invalid()
            if (rule.required.keys.any { it !in source }) invalid()
            JsonObject(
                source.entries.associate { (key, value) ->
                    key to rebuild(value, rule.required[key] ?: rule.optional.getValue(key))
                },
            )
        }
        is Arr -> JsonArray((element as? JsonArray ?: invalid()).map { rebuild(it, rule.element) })
        is Ref -> rebuild(element, rule.rule())
    }
}

// Ten digits, because a lot size may be up to 1 000 000 000; toIntOrNull then enforces the Int range.
private val COUNT_TEXT = Regex("[0-9]{1,10}")

private fun JsonObject.array(key: String): List<JsonObject> =
    (this[key] as JsonArray?).orEmpty().map {
        it as JsonObject
    }

private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

/** The checked and cleaned document of a successful worker result. */
internal fun configurationDocument(json: JsonObject): ConfigurationDocument {
    requireDepth(json)
    val root = rebuild(json, DOCUMENT) as JsonObject
    val configurations = root.getValue("configurations") as JsonObject
    val changes = root.getValue("changes") as JsonObject
    return ConfigurationDocument(
        lists =
            mapOf(
                ConfigurationSection.ITEMS to root.array("items"),
                ConfigurationSection.USAGES to root.array("usages"),
                ConfigurationSection.CONFIGURATIONS to configurations.array("items"),
                ConfigurationSection.REQUESTS to changes.array("requests"),
                ConfigurationSection.ORDERS to changes.array("orders"),
            ),
        blocks =
            mapOf(
                "revisions" to root.getValue("revisions") as JsonObject,
                "effectivities" to root.getValue("effectivities") as JsonObject,
                "configurations" to JsonObject(configurations - "items"),
                "changes" to JsonObject(changes - "requests" - "orders"),
            ),
        itemsWithoutRevision = (root.getValue("itemsWithoutRevision") as JsonPrimitive).content.toInt(),
        productIds = (root.getValue("productIds") as JsonArray).mapTo(HashSet()) { (it as JsonPrimitive).content },
    )
}
