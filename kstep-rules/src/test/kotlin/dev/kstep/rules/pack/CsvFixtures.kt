package dev.kstep.rules.pack

// All numbers, names and texts here are invented.

private fun quote(text: String): String = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

private fun array(items: List<String>): String = items.joinToString(",", "[", "]")

/** A skeleton table; the units are given per column name. */
internal fun tableJson(
    id: String = "demo-holes",
    keys: List<String> = listOf("size", "fit"),
    columns: List<Pair<String, String>> = listOf("diameter" to "mm", "depth" to "mm"),
    rows: List<List<String>> = listOf(listOf("A1", "loose"), listOf("A2", "loose")),
): String {
    val cols = array(columns.map { """{"id":"${it.first}","unit":"${it.second}"}""" })
    val data = array(rows.map { row -> array(row.map(::quote)) })
    return """{"id":"$id","keys":${array(keys.map(::quote))},"columns":$cols,"rows":$data}"""
}

internal fun csvSkeleton(vararg tables: String = arrayOf(tableJson())): RuleSkeleton =
    decodeSkeleton(skeletonDocument("tables" to array(tables.toList()), "rules" to null))

/** `;` separated CSV lines with CRLF. */
internal fun csv(vararg lines: String): String = lines.joinToString("") { "$it\r\n" }

internal const val HEADER = "size;fit;diameter [mm];depth [mm]"
