package dev.kstep.rules.pack

import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale

// The second entry of the values of one table (ADR-0209). Only a cell that is already `entered` can become `verified`,
// and only when the second number is exactly the first one. Findings name a table, a row number of the skeleton, a
// column and a fixed reason, never a value, a key cell or a person. None of these classes may be a data class.

/** The code of a second entry that could not be taken. */
const val ENTRY_MISMATCH_CODE: String = "KSTEP-N-022"

/** Why the second entry of a cell was not taken. */
enum class SecondEntryProblemKind {
    /** The second number is not the captured one. */
    DIFFERS,

    /** The cell has no `entered` or `verified` value to compare with. */
    NO_FIRST_ENTRY,
}

/** One second entry that was not taken. [row] counts from 1 in the skeleton; the CSV template has it in line [row] + 1. */
class SecondEntryProblem internal constructor(
    val table: String,
    val row: Int,
    val column: String,
    /** The status of the cell, which stays as it is. */
    val status: CellStatus,
    val kind: SecondEntryProblemKind,
) {
    /** One line with fixed wording, without any value. */
    fun text(): String {
        val reason =
            when (kind) {
                SecondEntryProblemKind.DIFFERS -> "the two entries differ"
                SecondEntryProblemKind.NO_FIRST_ENTRY -> "no first entry to compare with"
            }
        return "$ENTRY_MISMATCH_CODE table $table, row $row, column $column: $reason; the cell stays '${status.id}'"
    }

    override fun toString(): String = text()
}

/** The values after a second entry and what happened to the cells of the table. */
class SecondEntryResult internal constructor(
    /** The same instance as before if no cell became `verified`. */
    val values: RuleValues,
    /** Cells that became `verified` with `double-entry`. */
    val verifiedByOther: Int,
    /** Cells that became `verified` with `double-entry-same-person`. */
    val verifiedBySamePerson: Int,
    /** `verified` cells whose second number is the captured one; they are not touched. */
    val alreadyVerified: Int,
    /** `entered` or `verified` cells whose second number is another one. */
    val differing: Int,
    /** Second numbers of cells without an `entered` or `verified` value. */
    val withoutFirstEntry: Int,
    /** `entered` or `draft` cells of the table without a second number. */
    val withoutSecondEntry: Int,
    problems: List<SecondEntryProblem>,
    /** Findings beyond [problems]. */
    val more: Int,
) {
    /** The first [MAX_LISTED_FINDINGS] findings, in the order of the skeleton. */
    val problems: List<SecondEntryProblem> = java.util.List.copyOf(problems)

    val verified: Int get() = verifiedByOther + verifiedBySamePerson

    /** At least one comparison, and nothing without a first or a second entry. It says nothing about differences. */
    val complete: Boolean
        get() = verified + alreadyVerified + differing > 0 && withoutFirstEntry == 0 && withoutSecondEntry == 0
}

/**
 * Compares the entries of [second] with the captured values of the same table. An `entered` cell with exactly the same
 * number becomes `verified` by [by] on [on]; its value and origin stay. The method is
 * `double-entry-same-person` if [by] and the person of the origin are the same name apart from case, spaces and
 * punctuation, else `double-entry`. A `verified` cell is never changed, and no other cell changes its status. Matching
 * cells are taken even when other cells differ.
 *
 * @throws RulePackageException (`KSTEP-N-006`) if [by] is not one accepted line, or [on] is before the day of the origin
 * of an `entered` cell with a second entry; nothing is taken then.
 */
fun FilledSkeleton.verifyEntry(
    second: CsvTable,
    by: String,
    on: LocalDate,
): SecondEntryResult {
    requireCellLine("verification", "by", by, RulePackageLimits.MAX_ID_CHARS)
    val shape = requireNotNull(skeleton.table(second.tableId)) { "the CSV table belongs to another skeleton" }
    val columnIndex = HashMap<String, Int>()
    shape.columns.forEachIndexed { i, column -> columnIndex[column.id] = i }
    val rowIndex = HashMap<String, Int>()
    shape.rows.forEachIndexed { i, row -> rowIndex[rowKey(row)] = i }

    val cells = LinkedHashMap<String, ValueCell>()
    values.table(shape.id)?.cells?.forEach { cells[rowKey(it.row + it.column)] = it }
    // Before any comparison: the refusal must not depend on whether a number matches.
    for (entry in second.entries) {
        val old = cells[rowKey(entry.row + entry.valueColumn)]
        if (old?.status == CellStatus.ENTERED && on.isBefore(old.origin!!.on)) {
            throw RulePackageException(
                RulePackageErrorKind.INVALID_VALUE,
                "/verification/on",
                "must not be before the day of the origin",
                PackageDocument.VALUES,
            )
        }
    }

    var byOther = 0
    var bySamePerson = 0
    var already = 0
    var differing = 0
    var withoutFirst = 0
    val found = ArrayList<Pair<Long, SecondEntryProblem>>()
    val entered = HashSet<String>()

    fun problem(
        entry: CsvEntry,
        status: CellStatus,
        kind: SecondEntryProblemKind,
    ) {
        val row = rowIndex.getValue(rowKey(entry.row))
        val position = row.toLong() * shape.columns.size + columnIndex.getValue(entry.valueColumn)
        found.add(position to SecondEntryProblem(shape.id, row + 1, entry.valueColumn, status, kind))
    }

    for (entry in second.entries) {
        val key = rowKey(entry.row + entry.valueColumn)
        entered.add(key)
        val old = cells[key]
        val status = old?.status ?: CellStatus.EMPTY
        if (old == null || (status != CellStatus.ENTERED && status != CellStatus.VERIFIED)) {
            withoutFirst++
            problem(entry, status, SecondEntryProblemKind.NO_FIRST_ENTRY)
        } else if (!old.value!!.sameNumber(entry.value)) {
            differing++
            problem(entry, status, SecondEntryProblemKind.DIFFERS)
        } else if (status == CellStatus.VERIFIED) {
            already++
        } else {
            val method =
                if (samePerson(by, old.origin!!.by)) {
                    bySamePerson++
                    VerificationMethod.DOUBLE_ENTRY_SAME_PERSON
                } else {
                    byOther++
                    VerificationMethod.DOUBLE_ENTRY
                }
            // The captured number stays; the second one is only compared.
            cells[key] =
                ValueCell(
                    old.row,
                    old.column,
                    CellStatus.VERIFIED,
                    old.value,
                    old.origin,
                    CellVerification(by, on, method),
                )
        }
    }
    val withoutSecond =
        cells.entries.count { (key, cell) ->
            key !in entered && (cell.status == CellStatus.ENTERED || cell.status == CellStatus.DRAFT)
        }

    val result =
        if (byOther + bySamePerson == 0) {
            values
        } else {
            val table = ValueTable(shape.id, shape.keys, shape.columns, cells.values.toList())
            val tables = values.tables.map { if (it.id == shape.id) table else it }
            RuleValues(values.skeletonId, values.skeletonEdition, values.source, tables)
        }
    val problems = found.sortedBy { it.first }.map { it.second }
    return SecondEntryResult(
        result,
        byOther,
        bySamePerson,
        already,
        differing,
        withoutFirst,
        withoutSecond,
        problems.take(MAX_LISTED_FINDINGS),
        (problems.size - MAX_LISTED_FINDINGS).coerceAtLeast(0),
    )
}

/**
 * Whether two names are the same person for the method of a verification: equal after NFKC, lower case and without
 * anything but letters and digits. In doubt they are the same, which gives the weaker method.
 */
internal fun samePerson(
    a: String,
    b: String,
): Boolean = nameKey(a) == nameKey(b)

private fun nameKey(name: String): String {
    val folded = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    val key = StringBuilder()
    folded.codePoints().filter { Character.isLetterOrDigit(it) }.forEach { key.appendCodePoint(it) }
    return key.toString()
}
