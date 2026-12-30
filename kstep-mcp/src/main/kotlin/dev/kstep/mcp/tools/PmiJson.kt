package dev.kstep.mcp.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/*
 * The PMI worker's JSON is hostile input (ADR-0164 wave 6h): a file can steer what the worker prints. Nothing of it is
 * passed on as it is. The tools rebuild the `pmi` object from known keys with bounded, cleaned values; its form is
 * exactly the `pmi` object of `kstep import --output json`.
 */

internal const val MAX_PMI_ITEMS = 500
internal const val MAX_PMI_LABEL_CHARS = 256
private const val MAX_PMI_DATUMS = 3
private const val MAX_PMI_FACES = 2
private const val MAX_PMI_REASON_CHARS = 200
private const val MAX_ERROR_MESSAGE_CHARS = 300

private val ITEM_KINDS =
    setOf(
        "datum",
        "linearDistance",
        "diameter",
        "radius",
        "width",
        "flatness",
        "cylindricity",
        "straightness",
        "parallelism",
        "perpendicularity",
        "position",
    )
private val SIZE_KINDS = setOf("diameter", "radius", "width")
private val FORM_KINDS = setOf("flatness", "cylindricity", "straightness")
private val DATUM_TOLERANCE_KINDS = setOf("parallelism", "perpendicularity", "position")

private val ERROR_KINDS =
    setOf(
        "invalid_path",
        "file_not_found",
        "symlink_rejected",
        "not_a_regular_file",
        "empty_file",
        "file_too_large",
        "not_step",
        "external_reference",
        "read_failed",
        "limit_exceeded",
        "io_error",
        "archive_rejected",
    )

/** What the tools make of one worker document. */
internal sealed interface PmiOutcome {
    /** [pmi] is the cleaned `pmi` object. */
    class Ok(
        val pmi: JsonObject,
    ) : PmiOutcome

    /** [errorKind] is one of [ERROR_KINDS]; [message] is cleaned and short. */
    class Failed(
        val errorKind: String,
        val message: String,
    ) : PmiOutcome
}

/** The block `run_script` reports when the PMI of its output could not be read; the run itself still counts as done. */
internal fun pmiNotReadBlock(reason: String): JsonObject =
    buildJsonObject {
        put("status", "not_read")
        put("items", JsonArray(emptyList()))
        put("unrecognised", 0)
        put("truncated", false)
        put("reason", reason)
    }

internal fun interpretPmi(json: JsonObject?): PmiOutcome {
    val noResult = PmiOutcome.Failed("read_failed", "the worker produced no readable result")
    if (json == null) return noResult
    return when (json.str("status")) {
        "success" -> cleanPmi(json["pmi"] as? JsonObject)?.let { PmiOutcome.Ok(it) } ?: noResult
        "error" -> {
            val kind = json.str("errorKind")?.takeIf { it in ERROR_KINDS } ?: "read_failed"
            val message = cleanText(json.str("message") ?: "the file could not be read", MAX_ERROR_MESSAGE_CHARS)
            PmiOutcome.Failed(kind, message)
        }
        else -> noResult
    }
}

/** Rebuilds [raw] from known keys only, or `null` when it is not a PMI object at all. */
internal fun cleanPmi(raw: JsonObject?): JsonObject? {
    if (raw == null) return null
    val status = raw.str("status")?.takeIf { it == "read" || it == "not_read" } ?: return null
    val rawItems = (raw["items"] as? JsonArray) ?: JsonArray(emptyList())
    val kept = rawItems.take(MAX_PMI_ITEMS).mapNotNull { cleanItem(it) }
    val unrecognised = raw.int("unrecognised")?.coerceAtLeast(0) ?: 0
    val truncated = raw.bool("truncated") == true || rawItems.size > MAX_PMI_ITEMS
    val reason = if (status == "not_read") cleanText(raw.str("reason") ?: "", MAX_PMI_REASON_CHARS) else null
    return buildJsonObject {
        put("status", status)
        put("items", JsonArray(kept))
        put("unrecognised", unrecognised)
        put("truncated", truncated)
        if (reason != null) put("reason", reason)
    }
}

private fun cleanItem(element: JsonElement): JsonObject? {
    val o = element as? JsonObject ?: return null
    val kind = o.str("kind")?.takeIf { it in ITEM_KINDS } ?: return null
    val faces =
        (o["stepFaces"] as? JsonArray)
            ?.take(MAX_PMI_FACES)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.intOrNull }
            .orEmpty()
    if (faces.isEmpty()) return null
    return buildJsonObject {
        put("kind", kind)
        if (kind == "datum") put("label", cleanText(o.str("label") ?: "", MAX_PMI_LABEL_CHARS))
        put("stepFaces", JsonArray(faces.map { JsonPrimitive(it) }))
        if (kind == "linearDistance" || kind in SIZE_KINDS) {
            put("nominal", num(o["nominal"]))
            put("lower", num(o["lower"]))
            put("upper", num(o["upper"]))
        }
        if (kind in FORM_KINDS || kind in DATUM_TOLERANCE_KINDS) put("zone", num(o["zone"]))
        if (kind in DATUM_TOLERANCE_KINDS) {
            val datums =
                (o["datums"] as? JsonArray)
                    ?.take(MAX_PMI_DATUMS)
                    ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                    .orEmpty()
            put("datums", JsonArray(datums.map { JsonPrimitive(cleanText(it, MAX_PMI_LABEL_CHARS)) }))
        }
        val partIndex = (o["partIndex"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        if (partIndex != null) put("partIndex", partIndex) else put("partIndex", JsonNull)
    }
}

private fun num(value: JsonElement?): JsonElement {
    val d = (value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return JsonNull
    return if (d.isFinite()) JsonPrimitive(d) else JsonNull
}

/** Control characters become spaces, and the text is cut to [max] characters. */
private fun cleanText(
    text: String,
    max: Int,
): String = text.map { if (it.isISOControl()) ' ' else it }.joinToString("").take(max)

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

private fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)
        ?.takeIf {
            !it.isString
        }?.booleanOrNull

private fun byteSize(o: JsonObject): Int = o.toString().toByteArray(Charsets.UTF_8).size

/**
 * Shortens the items of [pmi] until the whole object is at most [budgetBytes] when serialised, and then sets
 * `truncated`. Returns [pmi] itself when it fits. With a budget too small even for no items, the object without items.
 */
internal fun boundedPmi(
    pmi: JsonObject,
    budgetBytes: Int,
): JsonObject {
    if (byteSize(pmi) <= budgetBytes) return pmi
    val items = (pmi["items"] as? JsonArray) ?: JsonArray(emptyList())

    fun withItems(count: Int): JsonObject =
        buildJsonObject {
            put("status", pmi["status"] ?: JsonPrimitive("read"))
            put("items", JsonArray(items.take(count)))
            put("unrecognised", pmi["unrecognised"] ?: JsonPrimitive(0))
            put("truncated", true)
            pmi["reason"]?.let { put("reason", it) }
        }
    var low = 0
    var high = items.size
    while (low < high) {
        val mid = (low + high + 1) / 2
        if (byteSize(withItems(mid)) <= budgetBytes) low = mid else high = mid - 1
    }
    return withItems(low)
}

/** One line for the text part of a result. */
internal fun pmiSummary(pmi: JsonObject): String {
    val items = (pmi["items"] as? JsonArray)?.size ?: 0
    if (pmi.str("status") != "read") return "PMI: not read (${pmi.str("reason").orEmpty()})"
    val unrecognised = pmi.int("unrecognised") ?: 0
    val notes =
        listOfNotNull(
            if (unrecognised > 0) "$unrecognised not recognised" else null,
            if (pmi.bool("truncated") == true) "truncated" else null,
        )
    return "PMI: $items item(s)" + if (notes.isEmpty()) "" else " (${notes.joinToString(", ")})"
}
