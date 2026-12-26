package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.SKELETON_MISMATCH

/** A skeleton together with values that were checked to belong to it (ADR-0204). Created by [fill]. */
class FilledSkeleton internal constructor(
    val skeleton: RuleSkeleton,
    val values: RuleValues,
) {
    private val counts: Map<CellStatus, Long> = countCells()

    /** [CellStatus.EMPTY] for a cell without an entry; null if the skeleton has no such cell. */
    fun status(
        table: String,
        row: List<String>,
        column: String,
    ): CellStatus? {
        val shape = skeleton.table(table) ?: return null
        if (shape.columns.none { it.id == column } || !shape.hasRow(row)) return null
        return values.table(table)?.cell(row, column)?.status ?: CellStatus.EMPTY
    }

    /** The number of cells of the skeleton with this status. */
    fun count(status: CellStatus): Long = counts[status] ?: 0L

    private fun countCells(): Map<CellStatus, Long> {
        val result = java.util.EnumMap<CellStatus, Long>(CellStatus::class.java)
        for (table in values.tables) {
            for (cell in table.cells) result.merge(cell.status, 1L, Long::plus)
        }
        // By multiplication: the empty cells of a large skeleton are never listed.
        val total = skeleton.tables.sumOf { it.rows.size.toLong() * it.columns.size }
        val captured = result.entries.filter { it.key != CellStatus.EMPTY }.sumOf { it.value }
        result[CellStatus.EMPTY] = total - captured
        return result
    }
}

/**
 * Combines the skeleton with [values].
 *
 * @throws RulePackageException (`KSTEP-N-014`) if [values] do not belong to this skeleton: another id or edition, an
 * unknown table or row, or other keys, columns or units. The path points into the values file; the message names
 * nothing.
 */
fun RuleSkeleton.fill(values: RuleValues): FilledSkeleton {
    fun refuse(
        path: String,
        message: String,
    ): Nothing = throw RulePackageException(SKELETON_MISMATCH, path, message, PackageDocument.VALUES)

    if (values.skeletonId != id) refuse("/skeleton/id", "the values belong to another skeleton")
    if (values.skeletonEdition != edition) refuse("/skeleton/edition", "the values belong to another edition")
    values.tables.forEachIndexed { i, filled ->
        val shape = table(filled.id) ?: refuse("/tables/$i/id", "the skeleton has no such table")
        if (filled.keys != shape.keys) refuse("/tables/$i/keys", "the keys differ from the skeleton")
        if (filled.columns.map { it.id to it.unit } != shape.columns.map { it.id to it.unit }) {
            refuse("/tables/$i/columns", "the columns or units differ from the skeleton")
        }
        filled.cells.forEachIndexed { j, cell ->
            if (!shape.hasRow(cell.row)) refuse("/tables/$i/cells/$j/row", "the skeleton has no such row")
        }
    }
    return FilledSkeleton(this, values)
}
