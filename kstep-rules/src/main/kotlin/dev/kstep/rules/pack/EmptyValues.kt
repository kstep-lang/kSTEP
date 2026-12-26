package dev.kstep.rules.pack

/** Up to this many cells of a skeleton, a new values file lists every cell (ADR-0207). */
const val MAX_LISTED_EMPTY_CELLS: Int = 10_000

/** A values file without any number. [allCellsListed] is false if only the first cell of each table is listed. */
class EmptyValues internal constructor(
    val values: RuleValues,
    val allCellsListed: Boolean,
)

/**
 * The empty values file for this skeleton: every cell as [CellStatus.EMPTY] in the order of the skeleton. Above
 * [MAX_LISTED_EMPTY_CELLS] cells only the first cell of each table is listed, because a table of a values file must not
 * be empty; a missing cell counts as empty.
 */
fun RuleSkeleton.emptyValues(source: ValueSource): EmptyValues {
    // By multiplication: the cells of a large skeleton are never built.
    val all = tables.sumOf { it.rows.size.toLong() * it.columns.size } <= MAX_LISTED_EMPTY_CELLS
    val listed =
        tables.map { table ->
            val cells =
                if (all) {
                    table.rows.flatMap { row -> table.columns.map { emptyCell(row, it) } }
                } else {
                    listOf(emptyCell(table.rows.first(), table.columns.first()))
                }
            ValueTable(table.id, table.keys, table.columns, cells)
        }
    return EmptyValues(RuleValues(id, edition, source, listed), all)
}

private fun emptyCell(
    row: List<String>,
    column: RuleColumn,
): ValueCell = ValueCell(row, column.id, CellStatus.EMPTY, null, null, null)
