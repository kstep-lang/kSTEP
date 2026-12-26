package dev.kstep.rules.pack

import java.math.BigDecimal

// Plausibility checks a skeleton can declare for one of its tables (ADR-0208). A closed set of kinds and enum names:
// no number and no expression, so that a skeleton stays shareable. None of these classes may be a data class.

/** The fixed kinds of checks. */
enum class CheckKind(
    val id: String,
) {
    ROW_ORDER("row-order"),
    COLUMN_ORDER("column-order"),
    GRID("grid"),
    NEIGHBOUR_MAGNITUDE("neighbour-magnitude"),
    SUM("sum"),
}

/** The order values must follow along a series of rows or across columns. */
enum class CellOrder(
    val id: String,
) {
    INCREASING("increasing"),
    NON_DECREASING("non-decreasing"),
    DECREASING("decreasing"),
    NON_INCREASING("non-increasing"),
    ;

    /** [comparison] is `previous.compareTo(current)`. */
    internal fun accepts(comparison: Int): Boolean =
        when (this) {
            INCREASING -> comparison < 0
            NON_DECREASING -> comparison <= 0
            DECREASING -> comparison > 0
            NON_INCREASING -> comparison >= 0
        }
}

/** A step every value must be a multiple of. */
enum class ValueGrid(
    val id: String,
    step: String,
) {
    WHOLE("whole", "1"),
    HALF("half", "0.5"),
    TENTH("tenth", "0.1"),
    TWENTIETH("twentieth", "0.05"),
    HUNDREDTH("hundredth", "0.01"),
    THOUSANDTH("thousandth", "0.001"),
    ;

    internal val step: BigDecimal = BigDecimal(step)
}

/** One declared check of a table. [columns] are the ids of the value columns it looks at. */
sealed interface SkeletonCheck {
    val kind: CheckKind
    val columns: List<String>
}

/** Each column, along the series of rows that differ only in [key], in the order of the skeleton. */
class RowOrderCheck internal constructor(
    columns: List<String>,
    val key: String,
    val order: CellOrder,
) : SkeletonCheck {
    override val kind: CheckKind get() = CheckKind.ROW_ORDER
    override val columns: List<String> = java.util.List.copyOf(columns)
}

/** Within one row, in the order [columns] are listed. */
class ColumnOrderCheck internal constructor(
    columns: List<String>,
    val order: CellOrder,
) : SkeletonCheck {
    override val kind: CheckKind get() = CheckKind.COLUMN_ORDER
    override val columns: List<String> = java.util.List.copyOf(columns)
}

/** Every value is a multiple of the step of [grid]. */
class GridCheck internal constructor(
    columns: List<String>,
    val grid: ValueGrid,
) : SkeletonCheck {
    override val kind: CheckKind get() = CheckKind.GRID
    override val columns: List<String> = java.util.List.copyOf(columns)
}

/** Direct neighbours of a series of rows that differ only in [key] differ by less than a factor of ten. */
class NeighbourMagnitudeCheck internal constructor(
    columns: List<String>,
    val key: String,
) : SkeletonCheck {
    override val kind: CheckKind get() = CheckKind.NEIGHBOUR_MAGNITUDE
    override val columns: List<String> = java.util.List.copyOf(columns)
}

/** [total] is exactly the sum of [parts] in the same row. */
class SumCheck internal constructor(
    val total: String,
    parts: List<String>,
) : SkeletonCheck {
    override val kind: CheckKind get() = CheckKind.SUM
    val parts: List<String> = java.util.List.copyOf(parts)

    /** [parts] followed by [total]. */
    override val columns: List<String> = java.util.List.copyOf(this.parts + total)
}
