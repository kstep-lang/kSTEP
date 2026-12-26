package dev.kstep.tests

import java.io.File
import java.nio.file.Files

// Everything here is invented (ADR-0205). The numbers are unusual on purpose, so that a leak is found by text search.

internal const val SKELETON_FILE = "demo.kstep-skeleton.json"

internal const val SKELETON_USE = """use("demo-skel", "2026-03", "$SKELETON_FILE")"""

internal const val SECRET_DIAMETER = "73.125"
internal const val SECRET_SAME_PERSON = "61.375"
internal const val SECRET_ENTERED = "55.5625"
internal const val SECRET_DRAFT = "33.8125"

/** Texts of the values file that no output may show. */
internal val VALUE_FILE_TEXTS = listOf("SECRETBY", "SECRETPLACE", "SECRETDOC", "SECRETLICENSEE", "secret-values")

internal val SECRET_NUMBERS = listOf(SECRET_DIAMETER, SECRET_SAME_PERSON, SECRET_ENTERED, SECRET_DRAFT)

private const val SKELETON_ROWS = """[["A1","loose"],["A1","tight"],["B2","loose"]]"""
private const val SKELETON_COLUMNS = """[{"id":"diameter","unit":"mm"},{"id":"angle","unit":"deg"}]"""

internal fun skeletonJson(
    withRules: Boolean = false,
    edition: String = "2026-03",
): String {
    val rules =
        if (withRules) {
            ""","rules":[{"id":"hole-size","clause":"2","title":"invented rule","tables":["demo-holes"]}]"""
        } else {
            ""
        }
    return """{"schema":"rule-skeleton/0","id":"demo-skel","edition":"$edition","title":"invented skeleton",""" +
        """"coverage":"invented hole tables","validFrom":"2026-03-01","validUntil":"2027-02-28",""" +
        """"jurisdictions":["DE"],"sectors":["machinery"],"tables":[""" +
        """{"id":"demo-holes","keys":["size","fit"],"columns":$SKELETON_COLUMNS,"rows":$SKELETON_ROWS},""" +
        """{"id":"demo-absent","keys":["size","fit"],"columns":$SKELETON_COLUMNS,"rows":$SKELETON_ROWS}""" +
        "]$rules}\n"
}

private fun origin() = """{"place":"SECRETPLACE","by":"SECRETBY one","on":"2026-03-02","method":"typed"}"""

private fun cell(
    fit: String,
    size: String,
    column: String,
    status: String,
    value: String?,
    method: String = "double-entry",
): String {
    val data = value?.let { ""","value":$it,"origin":${origin()}""" }.orEmpty()
    val check =
        if (status == "verified") {
            ""","verification":{"by":"SECRETBY two","on":"2026-03-03","method":"$method"}"""
        } else {
            ""
        }
    return """{"row":["$size","$fit"],"column":"$column","status":"$status"$data$check}"""
}

/** A1/loose verified, A1/tight verified by the same person, B2/loose entered; angle A1/loose draft, else empty. */
internal fun valuesJson(edition: String = "2026-03"): String {
    val cells =
        listOf(
            cell("loose", "A1", "diameter", "verified", SECRET_DIAMETER),
            cell("tight", "A1", "diameter", "verified", SECRET_SAME_PERSON, "double-entry-same-person"),
            cell("loose", "B2", "diameter", "entered", SECRET_ENTERED),
            cell("loose", "A1", "angle", "draft", SECRET_DRAFT),
            cell("tight", "A1", "angle", "empty", null),
        ).joinToString(",")
    return """{"schema":"rule-values/0","skeleton":{"id":"demo-skel","edition":"$edition"},""" +
        """"source":{"document":"SECRETDOC","licensee":"SECRETLICENSEE"},"tables":[""" +
        """{"id":"demo-holes","keys":["size","fit"],"columns":$SKELETON_COLUMNS,"cells":[$cells]}]}""" + "\n"
}

/** The same invented numbers as CSV of the table `demo-holes`; the separator follows the decimal sign. */
internal fun valuesCsv(decimal: Char): String {
    val separator = if (decimal == ',') ';' else ','

    fun number(text: String) = text.replace('.', decimal)
    return listOf(
        listOf("size", "fit", "diameter", "angle"),
        listOf("A1", "loose", number(SECRET_DIAMETER), number(SECRET_DRAFT)),
        listOf("A1", "tight", number(SECRET_SAME_PERSON), ""),
        listOf("B2", "loose", number(SECRET_ENTERED), ""),
    ).joinToString("") { it.joinToString(separator.toString()) + "\r\n" }
}

/** A values file in its own temp folder, outside every project. */
internal fun tempValuesFile(content: String = valuesJson()): File =
    File(Files.createTempDirectory("kstep-secret-values").toFile(), "secret-values.kstep-values.json")
        .apply { writeText(content) }

/** `standard(...)` for one cell of the skeleton, as script source. */
internal fun skeletonCall(
    size: String = "A1",
    fit: String = "loose",
    column: String = "diameter",
    unit: String = "mm",
    table: String = "demo-holes",
): String =
    """standard("demo-skel", "$table", "size" to "$size", "fit" to "$fit", """ +
        """column = "$column", unit = "$unit")"""

/** Fails if [text] shows a number or a text of the values file. */
internal fun requireNoValueLeak(text: String) {
    val commaNumbers = SECRET_NUMBERS.map { it.replace('.', ',') }
    for (secret in SECRET_NUMBERS + commaNumbers + VALUE_FILE_TEXTS) {
        check(secret !in text) { "leaked '$secret'" }
    }
}
