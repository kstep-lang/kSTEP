package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow

// All numbers, names and texts here are invented.

/** Marks a number that must never show up in a message. */
internal const val SECRET_NUMBER = "73125"
internal const val VALUE = "73125.5"

internal const val ORIGIN = """{"place":"SECRETCELL row 1","by":"SECRETCELL A","on":"2026-03-02","method":"typed"}"""
internal const val VERIFICATION = """{"by":"SECRETCELL B","on":"2026-03-03","method":"double-entry"}"""

/** A cell; a null part is left out. */
internal fun cell(
    status: String = "verified",
    row: String = """["SECRETCELL","loose"]""",
    column: String = "diameter",
    value: String? = VALUE,
    origin: String? = ORIGIN,
    verification: String? = VERIFICATION,
): String =
    buildString {
        append("""{"row":$row,"column":"$column","status":"$status"""")
        if (value != null) append(""","value":$value""")
        if (origin != null) append(""","origin":$origin""")
        if (verification != null) append(""","verification":$verification""")
        append("}")
    }

internal fun emptyCell(
    row: String = """["A2","loose"]""",
    column: String = "diameter",
): String = cell("empty", row, column, null, null, null)

internal fun valuesTable(
    id: String = "demo-holes",
    keys: String = """["size","fit"]""",
    columns: String = "[$COLUMN]",
    cells: String = "[${cell()},${emptyCell()}]",
): String = """{"id":"$id","keys":$keys,"columns":$columns,"cells":$cells}"""

internal const val SKELETON_REF = """{"id":"demo-works","edition":"2026-03"}"""
internal const val SOURCE = """{"document":"SECRETCELL sheet","licensee":"SECRETCELL Ltd","acquired":"2026-01-05"}"""

internal fun valuesHeader(): LinkedHashMap<String, String> =
    linkedMapOf(
        "schema" to "\"rule-values/0\"",
        "skeleton" to SKELETON_REF,
        "source" to SOURCE,
        "tables" to "[${valuesTable()}]",
    )

internal fun valuesDocument(vararg changes: Pair<String, String?>): String {
    val fields = valuesHeader()
    for ((key, value) in changes) if (value == null) fields.remove(key) else fields[key] = value
    return jsonObject(fields)
}

/** A values document with one table of the given cells. */
internal fun valuesWith(vararg cells: String): String =
    valuesDocument("tables" to "[${valuesTable(cells = cells.joinToString(",", "[", "]"))}]")

internal fun decodeValues(text: String): RuleValues = RuleValuesFormat.decode(text.toByteArray())

internal fun valuesRejected(
    kind: RulePackageErrorKind,
    text: () -> String,
): RulePackageException = checkQuiet(shouldThrow<RulePackageException> { decodeValues(text()) }, kind, "rule values")
