package dev.kstep.rules.pack

import java.math.BigDecimal
import java.util.BitSet

// The checks of ADR-0208 on the captured values of a filled skeleton. They only read: no status changes. Findings name
// a table, a row number of the skeleton, a column and a fixed reason, never a value or a key cell. None of these classes
// may be a data class. Values are compared as BigDecimal, exactly and with compareTo only.

/** The code of a finding. */
const val IMPLAUSIBLE_CODE: String = "KSTEP-N-021"

/** At most this many findings are listed; the rest is counted. */
const val MAX_LISTED_FINDINGS: Int = 50

/**
 * A value that does not fit a declared check. [check] and [row] count from 1; [row] is the number of the row in the
 * skeleton, the CSV template has it in line [row] + 1. For a comparison [row] and [column] are the later cell and
 * [otherRow] or [otherColumn] the one it was compared with.
 */
class PlausibilityFinding internal constructor(
    val table: String,
    val check: Int,
    val kind: CheckKind,
    val row: Int,
    val column: String,
    val otherRow: Int?,
    val otherColumn: String?,
) {
    /** One line with fixed wording, without any value. */
    fun text(): String {
        val compared =
            when {
                otherRow != null -> " compared with row $otherRow"
                otherColumn != null -> " compared with column $otherColumn"
                else -> ""
            }
        val reason =
            when (kind) {
                CheckKind.ROW_ORDER, CheckKind.COLUMN_ORDER -> "not in the declared order"
                CheckKind.GRID -> "not on the declared grid"
                CheckKind.NEIGHBOUR_MAGNITUDE -> "not of the same order of magnitude"
                CheckKind.SUM -> "not the sum of the declared parts"
            }
        return "$IMPLAUSIBLE_CODE table $table, row $row, column $column: $reason$compared"
    }

    override fun toString(): String = text()
}

/** What one check did: [done] of [possible] comparisons, and how many of them were findings. */
class CheckOutcome internal constructor(
    val table: String,
    val check: Int,
    val kind: CheckKind,
    val done: Long,
    val possible: Long,
    val findings: Long,
) {
    /** A check with nothing to compare is not complete. */
    val complete: Boolean get() = possible > 0 && done == possible
}

/** The cells of one table: all of the skeleton, those with a value and those a performed comparison looked at. */
class TableCoverage internal constructor(
    val table: String,
    val cells: Long,
    val filled: Long,
    val checked: Long,
    undeclared: List<CheckKind>,
) {
    /** The kinds of checks the table does not declare. */
    val undeclared: List<CheckKind> = java.util.List.copyOf(undeclared)
}

/** The result of [checkPlausibility]. It says nothing about whether a value is right. */
class PlausibilityReport internal constructor(
    tables: List<TableCoverage>,
    outcomes: List<CheckOutcome>,
    findings: List<PlausibilityFinding>,
    /** Findings beyond the listed ones. */
    val more: Long,
) {
    val tables: List<TableCoverage> = java.util.List.copyOf(tables)
    val outcomes: List<CheckOutcome> = java.util.List.copyOf(outcomes)
    val findings: List<PlausibilityFinding> = java.util.List.copyOf(findings)

    val findingCount: Long get() = findings.size + more

    /** Every declared check was done in full and every cell of the skeleton was looked at by one of them. */
    val complete: Boolean
        get() = outcomes.all { it.complete } && tables.all { it.checked == it.cells }
}

/**
 * Runs the checks the skeleton declares on the captured values, whatever their status (`draft`, `entered` and
 * `verified`). Nothing is changed. Deterministic: findings are ordered by table, check, column or row.
 */
fun FilledSkeleton.checkPlausibility(): PlausibilityReport {
    val findings = Findings()
    val coverage = ArrayList<TableCoverage>()
    val outcomes = ArrayList<CheckOutcome>()
    for (shape in skeleton.tables) {
        // One table at a time, so that the memory stays bounded.
        val grid = TableValues(shape, values.table(shape.id))
        shape.checks.forEachIndexed { i, check -> outcomes.add(grid.run(i + 1, check, findings)) }
        coverage.add(grid.coverage())
    }
    return PlausibilityReport(coverage, outcomes, findings.listed, findings.more)
}

private class Findings {
    val listed = ArrayList<PlausibilityFinding>()
    var more = 0L
    var count = 0L

    fun add(finding: () -> PlausibilityFinding) {
        count++
        if (listed.size < MAX_LISTED_FINDINGS) listed.add(finding()) else more++
    }
}

private class TableValues(
    private val shape: SkeletonTable,
    values: ValueTable?,
) {
    private val rows = shape.rows.size
    private val columns = shape.columns.size
    private val columnIndex: Map<String, Int> =
        HashMap<String, Int>().also { map -> shape.columns.forEachIndexed { i, c -> map[c.id] = i } }
    private val cells = arrayOfNulls<BigDecimal>(rows * columns)
    private val checked = BitSet(rows * columns)
    private val series = HashMap<String, List<IntArray>>()
    private var filled = 0L

    init {
        if (values != null) {
            val rowIndex = HashMap<String, Int>()
            shape.rows.forEachIndexed { i, row -> rowIndex[rowKey(row)] = i }
            for (cell in values.cells) {
                val number = cell.value?.number ?: continue
                val at = index(rowIndex.getValue(rowKey(cell.row)), columnIndex.getValue(cell.column))
                cells[at] = BigDecimal.valueOf(number)
                filled++
            }
        }
    }

    private fun index(
        row: Int,
        column: Int,
    ): Int = row * columns + column

    private fun look(vararg at: Int) {
        for (i in at) checked.set(i)
    }

    /** The rows that differ only in [key], in the order of the skeleton. */
    private fun seriesOf(key: String): List<IntArray> =
        series.getOrPut(key) {
            val skip = shape.keys.indexOf(key)
            val groups = LinkedHashMap<String, MutableList<Int>>()
            shape.rows.forEachIndexed { i, row ->
                val rest = row.filterIndexed { j, _ -> j != skip }
                groups.getOrPut(rowKey(rest)) { ArrayList() }.add(i)
            }
            groups.values.map { it.toIntArray() }
        }

    fun run(
        number: Int,
        check: SkeletonCheck,
        findings: Findings,
    ): CheckOutcome {
        val before = findings.count
        val result =
            when (check) {
                is RowOrderCheck -> rowOrder(number, check, findings)
                is ColumnOrderCheck -> columnOrder(number, check, findings)
                is GridCheck -> grid(number, check, findings)
                is NeighbourMagnitudeCheck -> magnitude(number, check, findings)
                is SumCheck -> sum(number, check, findings)
            }
        return CheckOutcome(shape.id, number, check.kind, result.done, result.possible, findings.count - before)
    }

    fun coverage(): TableCoverage {
        val declared = shape.checks.mapTo(HashSet()) { it.kind }
        return TableCoverage(
            shape.id,
            rows.toLong() * columns,
            filled,
            checked.cardinality().toLong(),
            CheckKind.entries.filter { it !in declared },
        )
    }

    private class Done(
        val done: Long,
        val possible: Long,
    )

    private fun rowOrder(
        number: Int,
        check: RowOrderCheck,
        findings: Findings,
    ): Done {
        var done = 0L
        var possible = 0L
        val groups = seriesOf(check.key)
        for (id in check.columns) {
            val column = columnIndex.getValue(id)
            for (group in groups) {
                possible += group.size - 1
                // An empty cell is skipped: the comparison is with the last filled cell before.
                var previous = -1
                for (row in group) {
                    val value = cells[index(row, column)] ?: continue
                    if (previous >= 0) {
                        done++
                        look(index(previous, column), index(row, column))
                        if (!check.order.accepts(cells[index(previous, column)]!!.compareTo(value))) {
                            val other = previous
                            findings.add {
                                PlausibilityFinding(shape.id, number, check.kind, row + 1, id, other + 1, null)
                            }
                        }
                    }
                    previous = row
                }
            }
        }
        return Done(done, possible)
    }

    private fun columnOrder(
        number: Int,
        check: ColumnOrderCheck,
        findings: Findings,
    ): Done {
        var done = 0L
        val order = check.columns.map { columnIndex.getValue(it) }
        for (row in 0 until rows) {
            var previous = -1
            for ((position, column) in order.withIndex()) {
                val value = cells[index(row, column)] ?: continue
                if (previous >= 0) {
                    done++
                    val earlier = index(row, order[previous])
                    look(earlier, index(row, column))
                    if (!check.order.accepts(cells[earlier]!!.compareTo(value))) {
                        val id = check.columns[position]
                        val other = check.columns[previous]
                        findings.add { PlausibilityFinding(shape.id, number, check.kind, row + 1, id, null, other) }
                    }
                }
                previous = position
            }
        }
        return Done(done, rows.toLong() * (order.size - 1))
    }

    private fun grid(
        number: Int,
        check: GridCheck,
        findings: Findings,
    ): Done {
        var done = 0L
        for (id in check.columns) {
            val column = columnIndex.getValue(id)
            for (row in 0 until rows) {
                val value = cells[index(row, column)] ?: continue
                done++
                look(index(row, column))
                if (value.remainder(check.grid.step).signum() != 0) {
                    findings.add { PlausibilityFinding(shape.id, number, check.kind, row + 1, id, null, null) }
                }
            }
        }
        return Done(done, rows.toLong() * check.columns.size)
    }

    private fun magnitude(
        number: Int,
        check: NeighbourMagnitudeCheck,
        findings: Findings,
    ): Done {
        var done = 0L
        var possible = 0L
        val groups = seriesOf(check.key)
        for (id in check.columns) {
            val column = columnIndex.getValue(id)
            for (group in groups) {
                possible += group.size - 1
                for (i in 1 until group.size) {
                    val previous = group[i - 1]
                    val row = group[i]
                    val a = cells[index(previous, column)] ?: continue
                    val b = cells[index(row, column)] ?: continue
                    // A zero or a change of the sign has no order of magnitude.
                    if (a.signum() == 0 || a.signum() != b.signum()) continue
                    done++
                    look(index(previous, column), index(row, column))
                    val smaller = a.abs().min(b.abs())
                    val larger = a.abs().max(b.abs())
                    if (larger >= smaller.multiply(BigDecimal.TEN)) {
                        findings.add {
                            PlausibilityFinding(shape.id, number, check.kind, row + 1, id, previous + 1, null)
                        }
                    }
                }
            }
        }
        return Done(done, possible)
    }

    private fun sum(
        number: Int,
        check: SumCheck,
        findings: Findings,
    ): Done {
        var done = 0L
        val total = columnIndex.getValue(check.total)
        val parts = check.parts.map { columnIndex.getValue(it) }
        for (row in 0 until rows) {
            val expected = cells[index(row, total)] ?: continue
            if (parts.any { cells[index(row, it)] == null }) continue
            done++
            var actual = BigDecimal.ZERO
            for (part in parts) {
                actual = actual.add(cells[index(row, part)])
                look(index(row, part))
            }
            look(index(row, total))
            if (actual.compareTo(expected) != 0) {
                findings.add { PlausibilityFinding(shape.id, number, check.kind, row + 1, check.total, null, null) }
            }
        }
        return Done(done, rows.toLong())
    }
}
