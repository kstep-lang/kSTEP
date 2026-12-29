package dev.kstep.cli

import dev.kstep.script.BillOfMaterials
import dev.kstep.script.BomAssembly
import dev.kstep.script.BomKind
import dev.kstep.script.BomLine
import dev.kstep.script.BomMass
import dev.kstep.script.BomTotal
import dev.kstep.script.PurchaseInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.math.BigDecimal

// The two forms of a bill of materials (ADR-0212): bill-of-materials/0 JSON with the texts as written, and CSV for
// spreadsheets, where every text that could be read as a formula is neutralised. No time stamp and no path.

private const val SCHEMA = "bill-of-materials/0"
private const val CRLF = "\r\n"

private class MassFields(
    val eachKg: Double? = null,
    val totalKg: Double? = null,
    val status: String,
    val reason: String? = null,
    val knownTotalKg: Double? = null,
)

private fun fields(mass: BomMass): MassFields =
    when (mass) {
        is BomMass.Known -> MassFields(mass.eachKg, mass.totalKg, "complete")
        is BomMass.Incomplete -> MassFields(status = "incomplete", knownTotalKg = mass.knownTotalKg)
        is BomMass.Missing -> MassFields(status = "missing", reason = mass.reason)
        BomMass.Withheld -> MassFields(status = "withheld")
    }

/**
 * ADR-0234: the revision is shown (a key in JSON, a column in CSV) only when some line or total has one, so a script
 * without revisions gives the same bytes as before.
 */
private fun showsRevision(bom: BillOfMaterials): Boolean =
    bom.assemblies.any { assembly ->
        assembly.root.revision != null ||
            assembly.items.any { it.revision != null } ||
            assembly.totals.any { it.revision != null }
    }

internal fun bomJson(bom: BillOfMaterials): JsonObject =
    buildJsonObject {
        val show = showsRevision(bom)
        put("schema", SCHEMA)
        putJsonArray("assemblies") { bom.assemblies.forEach { add(assemblyJson(it, show)) } }
        putJsonArray("unusedParts") {
            bom.unusedParts.forEach { part ->
                addJsonObject {
                    put("partNumber", part.partNumber)
                    put("name", part.name)
                }
            }
        }
    }

private fun assemblyJson(
    assembly: BomAssembly,
    showRevision: Boolean,
): JsonObject =
    buildJsonObject {
        put("root", lineJson(assembly.root, showRevision))
        put("massComplete", assembly.root.mass is BomMass.Known)
        put("partsWithoutMass", assembly.partsWithoutMass)
        put("items", JsonArray(assembly.items.map { lineJson(it, showRevision) }))
        put("totals", JsonArray(assembly.totals.map { totalJson(it, showRevision) }))
    }

private fun lineJson(
    line: BomLine,
    showRevision: Boolean,
): JsonObject =
    buildJsonObject {
        put("position", line.position)
        put("level", line.level)
        put("kind", line.kind.id)
        put("partNumber", line.partNumber)
        if (showRevision) put("revision", line.revision)
        put("name", line.name)
        put("quantity", line.quantity)
        put("totalQuantity", line.totalQuantity)
        put("material", line.material)
        putPurchased(line.purchased)
        val mass = fields(line.mass)
        putMass(mass)
        put("knownMassTotalKg", number(mass.knownTotalKg))
        put("includesOwnBody", line.includesOwnBody)
        putMissing(line.partNumber, line.name, line.material, line.kind == BomKind.PART, mass)
    }

private fun totalJson(
    total: BomTotal,
    showRevision: Boolean,
): JsonObject =
    buildJsonObject {
        put("partNumber", total.partNumber)
        if (showRevision) put("revision", total.revision)
        put("name", total.name)
        put("totalQuantity", total.totalQuantity)
        put("material", total.material)
        putPurchased(total.purchased)
        val mass = fields(total.mass)
        putMass(mass)
        putMissing(total.partNumber, total.name, total.material, true, mass)
    }

// The key is always present, `null` for a part that is not marked as bought (ADR-0213).
private fun JsonObjectBuilder.putPurchased(purchased: PurchaseInfo?) {
    if (purchased == null) {
        put("purchased", JsonNull)
        return
    }
    putJsonObject("purchased") {
        put("designation", purchased.designation)
        put("supplier", purchased.supplier)
        put("orderNumber", purchased.orderNumber)
    }
}

private fun JsonObjectBuilder.putMass(mass: MassFields) {
    put("massEachKg", number(mass.eachKg))
    put("massTotalKg", number(mass.totalKg))
    put("massStatus", mass.status)
    put("massReason", mass.reason)
}

// An assembly has no material of its own to miss.
private fun JsonObjectBuilder.putMissing(
    partNumber: String?,
    name: String?,
    material: String?,
    isPart: Boolean,
    mass: MassFields,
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

/** UTF-8 text without byte order mark, comma separated, CRLF line ends, decimal point, never an exponent. */
internal fun bomCsv(
    bom: BillOfMaterials,
    totals: Boolean,
): String = if (totals) totalsCsv(bom) else structureCsv(bom)

private fun structureCsv(bom: BillOfMaterials): String =
    buildString {
        val show = showsRevision(bom)
        append(
            "assembly,position,level,kind,part_number,name,quantity,quantity_total,material,mass_each_kg," +
                "mass_total_kg,mass_status,mass_reason,mass_known_total_kg,purchased_designation,supplier," +
                "order_number${if (show) ",revision" else ""}$CRLF",
        )
        for (assembly in bom.assemblies) {
            val label = csvText(assembly.label())
            for (line in listOf(assembly.root) + assembly.items) {
                val mass = fields(line.mass)
                row(
                    label,
                    csvText(line.position),
                    line.level.toString(),
                    csvText(line.kind.id),
                    csvText(line.partNumber),
                    csvText(line.name),
                    line.quantity.toString(),
                    line.totalQuantity.toString(),
                    csvText(line.material),
                    plain(mass.eachKg),
                    plain(mass.totalKg),
                    csvText(mass.status),
                    csvText(mass.reason),
                    plain(mass.knownTotalKg),
                    csvText(line.purchased?.designation),
                    csvText(line.purchased?.supplier),
                    csvText(line.purchased?.orderNumber),
                    *revisionCell(show, line.revision),
                )
            }
        }
    }

private fun totalsCsv(bom: BillOfMaterials): String =
    buildString {
        val show = showsRevision(bom)
        append(
            "assembly,part_number,name,quantity_total,material,mass_each_kg,mass_total_kg,mass_status," +
                "mass_reason,purchased_designation,supplier,order_number${if (show) ",revision" else ""}$CRLF",
        )
        for (assembly in bom.assemblies) {
            val label = csvText(assembly.label())
            for (total in assembly.totals) {
                val mass = fields(total.mass)
                row(
                    label,
                    csvText(total.partNumber),
                    csvText(total.name),
                    total.totalQuantity.toString(),
                    csvText(total.material),
                    plain(mass.eachKg),
                    plain(mass.totalKg),
                    csvText(mass.status),
                    csvText(mass.reason),
                    csvText(total.purchased?.designation),
                    csvText(total.purchased?.supplier),
                    csvText(total.purchased?.orderNumber),
                    *revisionCell(show, total.revision),
                )
            }
        }
    }

private fun revisionCell(
    show: Boolean,
    revision: String?,
): Array<String> = if (show) arrayOf(csvText(revision)) else emptyArray()

internal fun BomAssembly.label(): String? = root.partNumber ?: root.name

private fun StringBuilder.row(vararg cells: String) {
    cells.joinTo(this, ",")
    append(CRLF)
}

private fun plain(value: Double?): String =
    value
        ?.let {
            BigDecimal
                .valueOf(it)
                .stripTrailingZeros()
                .toPlainString()
        }.orEmpty()

private const val FORMULA_STARTS = "=+-@\uFF1D\uFF0B\uFF0D\uFF20"
private const val SEPARATORS = ";,\""
private const val REPLACEMENT_CHAR = '\uFFFD'

/**
 * One quoted text field, empty for `null`. Invisible characters become U+FFFD (leaving them out would make two
 * different numbers look alike). A text a spreadsheet could take as a formula gets a `'`: at its start, and, for a
 * file opened with another separator, after every `;`, `,` or `"`.
 */
internal fun csvText(value: String?): String {
    if (value == null) return ""
    val visible = visible(value)
    val start = visible.indexOfFirst { !isBlankChar(it) }
    val guard = start >= 0 && (visible[start] in FORMULA_STARTS || visible[start] == '\'')
    val out = StringBuilder(visible.length + 2)
    out.append('"')
    if (guard) out.append('\'')
    // One pass: armed after a separator, stays armed over blanks and quotes.
    var armed = false
    for (c in visible) {
        if (armed && c in FORMULA_STARTS) out.append('\'')
        if (c == '"') out.append('"')
        out.append(c)
        armed = c in SEPARATORS || (armed && isBlankChar(c))
    }
    return out.append('"').toString()
}

private fun isBlankChar(c: Char): Boolean = Character.isWhitespace(c) || Character.isSpaceChar(c)

// By code point, so that a pair of surrogates stays one visible character and a lone one does not.
private fun visible(value: String): String {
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
