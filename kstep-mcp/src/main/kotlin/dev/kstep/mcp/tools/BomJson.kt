package dev.kstep.mcp.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.put
import java.nio.file.Path

/*
 * The `bill-of-materials/0` document of the worker is hostile input (ADR-0212): a script can steer what the worker
 * writes. Every object is rebuilt from known keys, in the order of the command line output, and one bad entry rejects the
 * whole document; nothing is ever dropped or cut silently. The walk is flat, never recursive.
 */

private const val SCHEMA = "bill-of-materials/0"
private const val MAX_LINES = 4096
private const val MAX_DEPTH = 64
private const val MAX_DESIGNATION_CHARS = 256
private const val MAX_SUPPLIER_CHARS = 128
private const val MAX_ORDER_NUMBER_CHARS = 128
private const val MAX_QUANTITY = 1_000_000_000L
private const val REPLACEMENT_CHAR = "\uFFFD"
private const val TOO_LONG_LABEL = "(name too long)"
private const val COMPLETE = "complete"
private const val INCOMPLETE = "incomplete"
private const val MISSING = "missing"
private const val ASSEMBLY = "assembly"
private const val PART = "part"

private val MASS_STATUSES = setOf(COMPLETE, INCOMPLETE, MISSING, "withheld")
private val QUANTITY = Regex("[0-9]{1,10}")

/** The top assembly of the rebuilt list, for the text of the answer. */
internal class CleanBomRoot(
    val label: String,
    val massStatus: String,
    val massTotalKg: Double?,
    val knownMassTotalKg: Double?,
)

internal class CleanBom(
    /** `null` when a text is too long: the list is then left out. */
    val json: JsonObject?,
    val roots: List<CleanBomRoot>,
    /** Lines including the top assemblies. */
    val lineCount: Int,
    val unusedPartCount: Int,
) {
    val massComplete: Boolean get() = roots.all { it.massStatus == COMPLETE }
}

/** Ends the walk: [cleanBom] then returns `null`. */
private class BadDocument : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

private fun bad(): Nothing = throw BadDocument()

/** The rebuilt list, or `null` when [document] is not the documented form. */
internal fun cleanBom(
    document: JsonObject,
    hostRoots: List<Path>,
): CleanBom? =
    try {
        BomRebuild(hostRoots).document(document)
    } catch (_: BadDocument) {
        null
    }

private class Mass(
    val eachKg: Double?,
    val totalKg: Double?,
    val status: String,
    val reason: String?,
)

private class Line(
    val json: JsonObject,
    val position: String,
    val level: Int,
    val kind: String,
    val quantity: Long,
    val totalQuantity: Long,
    val mass: Mass,
    val knownTotalKg: Double?,
    val label: String,
) {
    /** Components seen so far, for the position of the next one. */
    var components = 0
}

private class BomRebuild(
    private val hostRoots: List<Path>,
) {
    private var tooLong = false
    private var lineCount = 0

    fun document(o: JsonObject): CleanBom {
        if (string(o["schema"]) != SCHEMA) bad()
        val assemblies = array(o["assemblies"])
        if (assemblies.isEmpty() || assemblies.size > MAX_LINES) bad()
        val roots = ArrayList<CleanBomRoot>()
        val rebuilt = assemblies.map { assembly(obj(it), roots) }
        val unused =
            array(o["unusedParts"]).map {
                val part = obj(it)
                buildJsonObject {
                    put("partNumber", text(part, "partNumber", MAX_PART_ID_CHARS))
                    put("name", text(part, "name", MAX_PART_NAME_CHARS))
                }
            }
        val json =
            buildJsonObject {
                put("schema", SCHEMA)
                put("assemblies", JsonArray(rebuilt))
                put("unusedParts", JsonArray(unused))
            }
        return CleanBom(json.takeUnless { tooLong }, roots, lineCount, unused.size)
    }

    private fun assembly(
        o: JsonObject,
        roots: MutableList<CleanBomRoot>,
    ): JsonObject {
        val root = line(obj(o["root"]))
        if (root.position != "0" || root.level != 0 || root.kind != ASSEMBLY) bad()
        val items = array(o["items"])
        if (lineCount + items.size > MAX_LINES) bad()
        // The line of every level of the branch walked at the moment.
        val branch = arrayListOf(root)
        val lines = items.map { item(obj(it), branch) }
        val totals = array(o["totals"])
        if (totals.size > items.size + 1) bad()
        val rebuiltTotals = totals.map { total(obj(it)) }
        val massComplete = boolean(o["massComplete"])
        if (massComplete != (root.mass.status == COMPLETE)) bad()
        val partsWithoutMass = int(o["partsWithoutMass"], 0, MAX_LINES.toLong())
        if (massComplete) {
            if (partsWithoutMass != 0L) bad()
            if (lines.any { it.mass.status != COMPLETE }) bad()
            if (rebuiltTotals.any { it.second != COMPLETE }) bad()
        }
        roots += CleanBomRoot(root.label, root.mass.status, root.mass.totalKg, root.knownTotalKg)
        return buildJsonObject {
            put("root", root.json)
            put("massComplete", massComplete)
            put("partsWithoutMass", partsWithoutMass)
            put("items", JsonArray(lines.map { it.json }))
            put("totals", JsonArray(rebuiltTotals.map { it.first }))
        }
    }

    private fun item(
        o: JsonObject,
        branch: ArrayList<Line>,
    ): Line {
        val line = line(o)
        // At most one level below the line before; the level is at least 1.
        if (line.level !in 1..minOf(MAX_DEPTH, branch.size)) bad()
        val parent = branch[line.level - 1]
        if (parent.kind != ASSEMBLY) bad()
        val prefix = if (line.level == 1) "" else parent.position + "."
        // Components are numbered 1, 2, 3 without gaps, so a position names exactly one line.
        if (line.position != prefix + ++parent.components) bad()
        // A complete assembly has no component without a mass, on every level.
        if (parent.mass.status == COMPLETE && line.mass.status != COMPLETE) bad()
        // Both factors are at most MAX_QUANTITY, so the product cannot overflow.
        if (line.totalQuantity != parent.totalQuantity * line.quantity) bad()
        while (branch.size > line.level) branch.removeAt(branch.lastIndex)
        branch += line
        return line
    }

    private fun line(o: JsonObject): Line {
        lineCount++
        val position = string(o["position"])
        val level = int(o["level"], 0, MAX_DEPTH.toLong()).toInt()
        val kind = string(o["kind"])
        if (kind != ASSEMBLY && kind != PART) bad()
        val partNumber = text(o, "partNumber", MAX_PART_ID_CHARS)
        val name = text(o, "name", MAX_PART_NAME_CHARS)
        val quantity = int(o["quantity"], 1, MAX_QUANTITY)
        val totalQuantity = int(o["totalQuantity"], 1, MAX_QUANTITY)
        if (level == 0 && (quantity != 1L || totalQuantity != 1L)) bad()
        val material = text(o, "material", MAX_MATERIAL_NAME_CHARS)
        val purchased = purchased(o)
        if (purchased !is JsonNull && kind != PART) bad()
        val mass = mass(o)
        val knownTotalKg = massNumber(o, "knownMassTotalKg")
        if (knownTotalKg != null && mass.status != INCOMPLETE) bad()
        if (mass.status == INCOMPLETE && kind != ASSEMBLY) bad()
        val includesOwnBody = boolean(o["includesOwnBody"])
        if (includesOwnBody && kind != ASSEMBLY) bad()
        val json =
            buildJsonObject {
                put("position", position)
                put("level", level)
                put("kind", kind)
                put("partNumber", partNumber)
                put("name", name)
                put("quantity", quantity)
                put("totalQuantity", totalQuantity)
                put("material", material)
                put("purchased", purchased)
                putMass(mass)
                put("knownMassTotalKg", number(knownTotalKg))
                put("includesOwnBody", includesOwnBody)
                putMissing(partNumber, name, material, kind == PART, mass)
            }
        // A text that is too long reads "(name too long)" here, too.
        val label = partNumber ?: name ?: "(unnamed)"
        return Line(json, position, level, kind, quantity, totalQuantity, mass, knownTotalKg, label)
    }

    private fun total(o: JsonObject): Pair<JsonObject, String> {
        val partNumber = text(o, "partNumber", MAX_PART_ID_CHARS)
        val name = text(o, "name", MAX_PART_NAME_CHARS)
        val totalQuantity = int(o["totalQuantity"], 1, MAX_QUANTITY)
        val material = text(o, "material", MAX_MATERIAL_NAME_CHARS)
        val purchased = purchased(o)
        val mass = mass(o)
        if (mass.status == INCOMPLETE) bad()
        val json =
            buildJsonObject {
                put("partNumber", partNumber)
                put("name", name)
                put("totalQuantity", totalQuantity)
                put("material", material)
                put("purchased", purchased)
                putMass(mass)
                putMissing(partNumber, name, material, true, mass)
            }
        return json to mass.status
    }

    // A present key with null or an object; rebuilt from its three known keys, never passed through (ADR-0213).
    private fun purchased(o: JsonObject): JsonElement {
        val element = o["purchased"] ?: bad()
        if (element is JsonNull) return JsonNull
        val bought = obj(element)
        val designation = text(bought, "designation", MAX_DESIGNATION_CHARS)
        if (designation.isNullOrBlank()) bad()
        val supplier = text(bought, "supplier", MAX_SUPPLIER_CHARS)
        val orderNumber = text(bought, "orderNumber", MAX_ORDER_NUMBER_CHARS)
        return buildJsonObject {
            put("designation", designation)
            put("supplier", supplier)
            put("orderNumber", orderNumber)
        }
    }

    private fun mass(o: JsonObject): Mass {
        val status = string(o["massStatus"])
        if (status !in MASS_STATUSES) bad()
        val eachKg = massNumber(o, "massEachKg")
        val totalKg = massNumber(o, "massTotalKg")
        val complete = status == COMPLETE
        if ((eachKg != null) != complete || (totalKg != null) != complete) bad()
        val given = o["massReason"] ?: bad()
        val reason =
            if (status == MISSING) {
                val sent = if (given is JsonNull) null else string(given)
                if (sent != null && (sent in MASS_REASONS || sent == "no_part_block")) sent else "unknown"
            } else {
                if (given !is JsonNull) bad()
                null
            }
        return Mass(eachKg, totalKg, status, reason)
    }

    // A present key with null or a finite JSON number that is not negative.
    private fun massNumber(
        o: JsonObject,
        key: String,
    ): Double? {
        val element = o[key] ?: bad()
        if (element is JsonNull) return null
        val value = finiteNumber(element)?.double ?: bad()
        if (value < 0.0) bad()
        return value
    }

    /**
     * A text of the script. Its length is checked as written; a text that is too long is not cut (two numbers could look
     * alike) but marks the whole list as left out. Invisible characters are replaced first, paths after that, so that a
     * control character inside a path cannot hide it.
     */
    private fun text(
        o: JsonObject,
        key: String,
        max: Int,
    ): String? {
        val element = o[key] ?: bad()
        if (element is JsonNull) return null
        val raw = string(element)
        if (raw.isEmpty()) return null
        if (raw.length > max) {
            tooLong = true
            return TOO_LONG_LABEL
        }
        return HostPaths.redact(visibleText(raw), hostRoots)
    }

    private fun obj(element: JsonElement?): JsonObject = element as? JsonObject ?: bad()

    private fun array(element: JsonElement?): JsonArray = element as? JsonArray ?: bad()

    private fun string(element: JsonElement?): String =
        (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad()

    private fun boolean(element: JsonElement?): Boolean =
        (element as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: bad()

    // A genuine JSON integer: no string, no decimal point, no exponent.
    private fun int(
        element: JsonElement?,
        min: Long,
        max: Long,
    ): Long {
        val p = element as? JsonPrimitive ?: bad()
        if (p.isString || !QUANTITY.matches(p.content)) bad()
        val value = p.content.toLong()
        if (value < min || value > max) bad()
        return value
    }
}

private fun JsonObjectBuilder.putMass(mass: Mass) {
    put("massEachKg", number(mass.eachKg))
    put("massTotalKg", number(mass.totalKg))
    put("massStatus", mass.status)
    put("massReason", mass.reason)
}

// Derived here, not taken from the worker; an assembly has no material of its own to miss.
private fun JsonObjectBuilder.putMissing(
    partNumber: String?,
    name: String?,
    material: String?,
    isPart: Boolean,
    mass: Mass,
) {
    val missing =
        listOfNotNull(
            "partNumber".takeIf { partNumber == null },
            "name".takeIf { name == null },
            "material".takeIf { isPart && material == null },
            "mass".takeIf { mass.totalKg == null },
        )
    put("missing", JsonArray(missing.map { JsonPrimitive(it) }))
}

private fun number(value: Double?) = if (value == null) JsonNull else JsonPrimitive(value)

// By code point, so that a pair of surrogates stays one visible character and a lone one does not.
private fun visibleText(value: String): String {
    val out = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        val point = value.codePointAt(i)
        when (Character.getType(point).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR,
            Character.PARAGRAPH_SEPARATOR, Character.SURROGATE,
            -> out.append(REPLACEMENT_CHAR)
            else -> out.appendCodePoint(point)
        }
        i += Character.charCount(point)
    }
    return out.toString()
}
