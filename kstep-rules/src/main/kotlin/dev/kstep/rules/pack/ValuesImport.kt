package dev.kstep.rules.pack

import dev.kstep.rules.report.InvalidFieldException
import dev.kstep.rules.report.requireLine
import java.time.LocalDate

/** The values after an import (ADR-0207) and what happened to the cells of the CSV file. */
class ValuesImport internal constructor(
    val values: RuleValues,
    /** Cells that had no value before. */
    val captured: Int,
    /** Cells whose draft or entered value was replaced on request. */
    val replaced: Int,
    /** Cells that already held this value. */
    val unchanged: Int,
)

private const val ALREADY_CAPTURED = "KSTEP-N-019"
private const val MAX_CONFLICTS = 20

/**
 * Takes the entries of [csv] over into the values: all or nothing. A taken cell is [CellStatus.ENTERED] with
 * [EntryMethod.IMPORTED]; no verification is ever set. A cell with another value is a conflict, a `draft` cell always;
 * [replace] overwrites `draft` and `entered` cells, never a `verified` one. Other tables stay as they are.
 *
 * @throws RuleValuesCsvException (`KSTEP-N-019`) for a conflict; the message names lines and columns, no value.
 * @throws RulePackageException (`KSTEP-N-006`) if [place] or [by] is not one accepted line.
 */
fun FilledSkeleton.importCsv(
    csv: CsvTable,
    place: String,
    by: String,
    on: LocalDate,
    replace: Boolean,
): ValuesImport {
    requireCellLine("origin", "place", place, RulePackageLimits.MAX_TITLE_CHARS)
    requireCellLine("origin", "by", by, RulePackageLimits.MAX_ID_CHARS)
    val shape = requireNotNull(skeleton.table(csv.tableId)) { "the CSV table belongs to another skeleton" }
    val units = shape.columns.associate { it.id to it.unit }
    val columnIndex = HashMap<String, Int>()
    shape.columns.forEachIndexed { i, column -> columnIndex[column.id] = i }
    val rowIndex = HashMap<String, Int>()
    shape.rows.forEachIndexed { i, row -> rowIndex[rowKey(row)] = i }

    fun position(cell: ValueCell): Long =
        rowIndex.getValue(rowKey(cell.row)).toLong() * shape.columns.size + columnIndex.getValue(cell.column)

    val existing = values.table(shape.id)
    val cells = LinkedHashMap<String, ValueCell>()
    existing?.cells?.forEach { cells[rowKey(it.row + it.column)] = it }
    var captured = 0
    var replaced = 0
    var unchanged = 0
    val conflicts = ArrayList<CsvProblem>()
    var more = 0
    val origin = CellOrigin(place, by, on, EntryMethod.IMPORTED)
    for (entry in csv.entries) {
        val key = rowKey(entry.row + entry.valueColumn)
        val old = cells[key]
        val same = old?.value?.number == entry.number
        val conflict =
            when (old?.status) {
                null, CellStatus.EMPTY -> null
                CellStatus.DRAFT -> if (replace) null else "the cell is already 'draft'"
                CellStatus.ENTERED -> if (same || replace) null else "the cell is already 'entered' with another value"
                CellStatus.VERIFIED -> if (same) null else "the cell is already 'verified'"
            }
        if (conflict != null) {
            if (conflicts.size < MAX_CONFLICTS) {
                conflicts.add(CsvProblem(entry.line, entry.column, conflict))
            } else {
                more++
            }
            continue
        }
        val status = old?.status
        if (same && (status == CellStatus.ENTERED || status == CellStatus.VERIFIED)) {
            unchanged++
            continue
        }
        if (status == null || status == CellStatus.EMPTY) captured++ else replaced++
        val value = RuleValue(entry.number, units.getValue(entry.valueColumn))
        cells[key] = ValueCell(entry.row, entry.valueColumn, CellStatus.ENTERED, value, origin, null)
    }
    if (conflicts.isNotEmpty()) throw RuleValuesCsvException(ALREADY_CAPTURED, conflicts, more)
    if (captured == 0 && replaced == 0) return ValuesImport(values, 0, 0, unchanged)

    val table = ValueTable(shape.id, shape.keys, shape.columns, cells.values.sortedBy(::position))
    val tables = values.tables.toMutableList()
    val at = tables.indexOfFirst { it.id == shape.id }
    if (at >= 0) {
        tables[at] = table
    } else {
        // Before the first table that comes later in the skeleton.
        val order = HashMap<String, Int>()
        skeleton.tables.forEachIndexed { i, it -> order[it.id] = i }
        val later = tables.indexOfFirst { order.getValue(it.id) > order.getValue(shape.id) }
        tables.add(if (later < 0) tables.size else later, table)
    }
    val result = RuleValues(values.skeletonId, values.skeletonEdition, values.source, tables)
    return ValuesImport(result, captured, replaced, unchanged)
}

/** One accepted line for a field of a cell; [part] is `origin` or `verification`. */
internal fun requireCellLine(
    part: String,
    field: String,
    value: String,
    max: Int,
) {
    try {
        requireLine(field, value, max)
    } catch (e: InvalidFieldException) {
        throw RulePackageException(
            RulePackageErrorKind.INVALID_VALUE,
            "/$part/$field",
            e.message.orEmpty(),
            PackageDocument.VALUES,
        )
    }
}
