package dev.kstep.rules.pack

// The CSV form of one table of a skeleton (ADR-0207). Text only: this file reads no file and writes none. No message
// or exception quotes a cell of the input.

/** The separator of the fields. There is no default: it is never guessed. */
enum class CsvSeparator(
    val id: String,
    val char: Char,
) {
    COMMA("comma", ','),
    SEMICOLON("semicolon", ';'),
}

/** The decimal sign of the numbers. There is no default: it is never guessed. */
enum class CsvDecimal(
    val id: String,
    val char: Char,
) {
    POINT("point", '.'),
    COMMA("comma", ','),
}

/** One finding: the line (from 1), the field (from 1) if one is concerned, and a fixed text. */
class CsvProblem internal constructor(
    val line: Int,
    val column: Int?,
    val message: String,
) {
    /** `line 4, column 3: <message>`. */
    fun text(): String = "line $line" + (column?.let { ", column $it" } ?: "") + ": $message"
}

/** A CSV file that cannot be taken over. Nothing of the input is part of it, and it has no cause. */
class RuleValuesCsvException internal constructor(
    val code: String,
    val problems: List<CsvProblem>,
    /** Findings beyond [problems]. */
    val more: Int,
) : RuntimeException(
        "$code: " + problems.joinToString("; ") { it.text() } + if (more > 0) "; and $more more" else "",
    )

/** One captured value of a CSV file. */
class CsvEntry internal constructor(
    val line: Int,
    val column: Int,
    val row: List<String>,
    val valueColumn: String,
    internal val value: WithheldValue,
)

/** The values of one table of a CSV file. [emptyFields] counts the value fields that were left empty. */
class CsvTable internal constructor(
    val tableId: String,
    entries: List<CsvEntry>,
    val emptyFields: Int,
) {
    val entries: List<CsvEntry> = java.util.List.copyOf(entries)
}

/** The template of a table and the reader of the filled template. */
object RuleValuesCsv {
    const val MAX_BYTES: Int = 4 * 1024 * 1024

    private const val MAX_LINES = RulePackageLimits.MAX_ROWS + 1
    private const val MAX_FIELD_CHARS = 80
    private const val MAX_PROBLEMS = 20
    private const val NOT_ACCEPTABLE = "KSTEP-N-018"
    private const val BOM = '\uFEFF'
    private const val FORMULA_STARTS = "=+-@"

    // A part of a key cell that a program would show as a formula if it used the other separator. The key cell is
    // bounded (64 characters) and no quantifier can match what the next one matches.
    private val HIDDEN_FORMULA = Regex("[;,\"]\\s*\"*[=+\\-@]")

    /**
     * The header and one line per row of [table] with empty value fields, ASCII, CRLF, without a byte order mark. A key
     * cell that starts with `=`, `+`, `-`, `@` or `'` gets one `'` in front; [read] removes exactly one.
     *
     * @throws RuleValuesCsvException (`KSTEP-N-018`) for a key cell that could become a formula when the file is
     * opened with the other separator, or for a template larger than [MAX_BYTES].
     */
    fun template(
        table: SkeletonTable,
        separator: CsvSeparator,
    ): String {
        val out = StringBuilder()
        appendLine(out, header(table), separator)
        val empty = List(table.columns.size) { "" }
        table.rows.forEachIndexed { index, row ->
            val keys =
                row.mapIndexed { i, cell ->
                    if (HIDDEN_FORMULA.containsMatchIn(cell)) {
                        refuse(index + 2, i + 1, "a key cell of the skeleton could be read as a formula")
                    }
                    if (cell.first() == '\'' || cell.first() in FORMULA_STARTS) "'$cell" else cell
                }
            appendLine(out, keys + empty, separator)
            if (out.length > MAX_BYTES) refuse(index + 2, null, "the template would have more than $MAX_BYTES bytes")
        }
        return out.toString()
    }

    /**
     * Reads a filled template of [table]. The header must be exactly that of [template]. An empty value field is no
     * entry. Rows may be missing; unknown and repeated rows are refused.
     *
     * @throws RuleValuesCsvException (`KSTEP-N-018`). A problem of the structure or of the header ends the reading at
     * once; problems of cells are collected, at most 20 of them are listed.
     */
    fun read(
        text: String,
        table: SkeletonTable,
        separator: CsvSeparator,
        decimal: CsvDecimal,
    ): CsvTable {
        if (text.length > MAX_BYTES || text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            refuse(1, null, "the file has more than $MAX_BYTES bytes")
        }
        val body = if (text.startsWith(BOM)) text.substring(1) else text
        if (body.isEmpty()) refuse(1, null, "the file is empty")
        if (body[0] == BOM) refuse(1, null, "more than one byte order mark")
        val header = header(table)
        val reading = Reading(table, decimal)
        var start = 0
        var line = 0
        while (start < body.length) {
            line++
            if (line > MAX_LINES) refuse(line, null, "more than $MAX_LINES lines")
            val newline = body.indexOf('\n', start)
            var end = if (newline < 0) body.length else newline
            if (newline >= 0 && end > start && body[end - 1] == '\r') end--
            if (end == start) refuse(line, null, "an empty line")
            val fields = fields(body, start, end, line, separator.char, header.size)
            if (line == 1) requireHeader(fields, header) else reading.row(line, fields)
            start = if (newline < 0) body.length else newline + 1
        }
        return reading.result()
    }

    private fun header(table: SkeletonTable): List<String> =
        table.keys + table.columns.map { "${it.id} [${it.unit.id}]" }

    private fun appendLine(
        out: StringBuilder,
        fields: List<String>,
        separator: CsvSeparator,
    ) {
        fields.forEachIndexed { i, field ->
            if (i > 0) out.append(separator.char)
            if (field.any { it == '"' || it == ',' || it == ';' }) {
                out.append('"').append(field.replace("\"", "\"\"")).append('"')
            } else {
                out.append(field)
            }
        }
        out.append("\r\n")
    }

    private fun refuse(
        line: Int,
        column: Int?,
        message: String,
    ): Nothing = throw RuleValuesCsvException(NOT_ACCEPTABLE, listOf(CsvProblem(line, column, message)), 0)

    /** The fields of `text[from, to)` (RFC 4180, no line break inside a field), at most [max] of them. */
    private fun fields(
        text: String,
        from: Int,
        to: Int,
        line: Int,
        separator: Char,
        max: Int,
    ): List<String> {
        val result = ArrayList<String>()
        var at = from
        val field = StringBuilder()
        while (true) {
            val number = result.size + 1
            if (number > max) refuse(line, null, "more fields than the header has (check --separator)")
            field.setLength(0)

            fun take(c: Char) {
                if (c == '\r') refuse(line, number, "a single carriage return")
                if (c.code < 0x20 || c.code == 0x7F) refuse(line, number, "a control character (save as CSV UTF-8)")
                field.append(c)
                if (field.length > MAX_FIELD_CHARS) {
                    refuse(line, number, "a field with more than $MAX_FIELD_CHARS characters")
                }
            }
            if (at < to && text[at] == '"') {
                at++
                while (true) {
                    if (at >= to) {
                        refuse(line, number, "a quoted field is not closed (no line breaks in fields)")
                    }
                    if (text[at] == '"') {
                        if (at + 1 < to && text[at + 1] == '"') {
                            take('"')
                            at += 2
                            continue
                        }
                        at++
                        break
                    }
                    take(text[at])
                    at++
                }
                if (at < to && text[at] != separator) refuse(line, number, "text after a closing quote")
            } else {
                while (at < to && text[at] != separator) {
                    if (text[at] == '"') refuse(line, number, "a quote in a field that is not quoted")
                    take(text[at])
                    at++
                }
            }
            result.add(field.toString())
            if (at >= to) return result
            // The separator; after the last one an empty field follows.
            at++
        }
    }

    private fun requireHeader(
        fields: List<String>,
        header: List<String>,
    ) {
        if (fields == header) return
        val differs = header.indices.firstOrNull { fields.getOrNull(it) != header[it] } ?: header.size
        refuse(1, differs + 1, "the header must be exactly that of the template (check --separator)")
    }

    /** The rows read so far and the findings in their cells. */
    private class Reading(
        private val table: SkeletonTable,
        private val decimal: CsvDecimal,
    ) {
        private val known: Set<String> = table.rows.mapTo(HashSet()) { rowKey(it) }
        private val seen = HashSet<String>()
        private val entries = ArrayList<CsvEntry>()
        private val problems = ArrayList<CsvProblem>()
        private var more = 0
        private var emptyFields = 0
        private val number =
            Regex("-?(0|[1-9][0-9]*)(" + Regex.escape(decimal.char.toString()) + "[0-9]+)?")

        fun row(
            line: Int,
            fields: List<String>,
        ) {
            val keyCount = table.keys.size
            if (fields.size != keyCount + table.columns.size) {
                refuse(line, null, "another number of fields than the header has")
            }
            var keysGood = true
            val row =
                (0 until keyCount).map { i ->
                    val field = fields[i]
                    when {
                        field.startsWith('\'') -> field.substring(1)
                        field.isNotEmpty() && field[0] in FORMULA_STARTS -> {
                            keysGood = false
                            problem(line, i + 1, "a key cell that starts like a formula must start with '")
                            field
                        }
                        else -> field
                    }
                }
            if (keysGood) {
                val key = rowKey(row)
                if (key !in known) {
                    problem(line, 1, "the table of the skeleton has no row with these keys")
                } else if (!seen.add(key)) {
                    problem(line, 1, "the row occurs twice")
                }
            }
            table.columns.forEachIndexed { i, column ->
                val at = keyCount + i
                val field = fields[at]
                if (field.isEmpty()) {
                    emptyFields++
                } else {
                    parse(line, at + 1, field)?.let {
                        entries.add(CsvEntry(line, at + 1, row, column.id, WithheldValue(it, column.unit)))
                    }
                }
            }
        }

        private fun parse(
            line: Int,
            column: Int,
            field: String,
        ): Double? {
            // The length first, then the pattern.
            if (field.length > RulePackageLimits.MAX_NUMBER_CHARS || !number.matches(field)) {
                problem(
                    line,
                    column,
                    "not a plain number (no exponent, thousands separator, plus sign, leading zero, space or unit; " +
                        "the decimal sign of --decimal)",
                )
                return null
            }
            val digits = field.filter { it in '0'..'9' }.trim('0')
            if (digits.length > RulePackageLimits.MAX_SIGNIFICANT_DIGITS) {
                problem(line, column, "more than ${RulePackageLimits.MAX_SIGNIFICANT_DIGITS} significant digits")
                return null
            }
            // Also -0 becomes 0.
            if (digits.isEmpty()) return 0.0
            return field.replace(decimal.char, '.').toDouble()
        }

        private fun problem(
            line: Int,
            column: Int,
            message: String,
        ) {
            if (problems.size < MAX_PROBLEMS) problems.add(CsvProblem(line, column, message)) else more++
        }

        fun result(): CsvTable {
            if (problems.isNotEmpty()) throw RuleValuesCsvException(NOT_ACCEPTABLE, problems, more)
            return CsvTable(table.id, entries, emptyFields)
        }
    }
}
