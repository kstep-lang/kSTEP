package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.string.shouldNotContain

// All numbers, names and texts here are invented. Free texts and key cells carry SECRET.

internal const val SKELETON_ROWS = """[["SECRETCELL","loose"],["A2","loose"]]"""

internal fun skeletonTable(
    id: String = "demo-holes",
    keys: String = """["size","fit"]""",
    columns: String = "[$COLUMN]",
    rows: String = SKELETON_ROWS,
): String =
    """{"id":"$id","title":"SECRETCELL holes","clause":"SECRETCELL 2","keys":$keys,"columns":$columns,"rows":$rows}"""

internal fun skeletonRule(
    id: String = "hole-size",
    tables: String = """["demo-holes"]""",
): String = """{"id":"$id","clause":"SECRETCELL 3","title":"SECRETCELL rule","tables":$tables}"""

internal fun skeletonHeader(): LinkedHashMap<String, String> =
    linkedMapOf(
        "schema" to "\"rule-skeleton/0\"",
        "id" to "\"demo-works\"",
        "edition" to "\"2026-03\"",
        "title" to "\"SECRETCELL skeleton\"",
        "coverage" to "\"SECRETCELL coverage\"",
        "validFrom" to "\"2026-03-01\"",
        "validUntil" to "\"2027-02-28\"",
        "jurisdictions" to """["DE"]""",
        "sectors" to """["machinery"]""",
        "tables" to "[${skeletonTable()}]",
        "rules" to "[${skeletonRule()}]",
    )

internal fun jsonObject(fields: LinkedHashMap<String, String>): String =
    fields.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }

/** A skeleton with the given raw JSON values replaced or added; a null value removes the field. */
internal fun skeletonDocument(vararg changes: Pair<String, String?>): String {
    val fields = skeletonHeader()
    for ((key, value) in changes) if (value == null) fields.remove(key) else fields[key] = value
    return jsonObject(fields)
}

internal fun decodeSkeleton(text: String): RuleSkeleton = RuleSkeletonFormat.decode(text.toByteArray())

/** A rejection that quotes neither a text nor a number of the input. */
internal fun checkQuiet(
    error: RulePackageException,
    kind: RulePackageErrorKind,
    document: String,
): RulePackageException {
    checkRejection(error, kind, document)
    for (shown in listOf(error.message!!, error.path, error.toString(), error.stackTraceToString())) {
        shown shouldNotContain SECRET
        shown shouldNotContain SECRET_NUMBER
    }
    return error
}

internal fun skeletonRejected(
    kind: RulePackageErrorKind,
    text: () -> String,
): RulePackageException =
    checkQuiet(shouldThrow<RulePackageException> { decodeSkeleton(text()) }, kind, "rule skeleton")
