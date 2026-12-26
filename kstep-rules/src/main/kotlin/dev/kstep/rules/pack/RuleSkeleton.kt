package dev.kstep.rules.pack

import java.time.LocalDate

/**
 * A table of a skeleton: its shape, the key cells of its rows and the plausibility [checks] it declares (ADR-0208),
 * without any value or number.
 */
class SkeletonTable internal constructor(
    val id: String,
    val title: String?,
    val clause: String?,
    keys: List<String>,
    columns: List<RuleColumn>,
    rows: List<List<String>>,
    checks: List<SkeletonCheck> = emptyList(),
) {
    val checks: List<SkeletonCheck> = java.util.List.copyOf(checks)
    val keys: List<String> = java.util.List.copyOf(keys)
    val columns: List<RuleColumn> = java.util.List.copyOf(columns)
    val rows: List<List<String>> = java.util.List.copyOf(rows.map { java.util.List.copyOf(it) })
    private val index: Set<String> = this.rows.mapTo(HashSet()) { rowKey(it) }

    /** Whether a row has exactly these key cells (case matters). */
    fun hasRow(cells: List<String>): Boolean {
        if (cells.size != keys.size || cells.any { '\n' in it }) return false
        return rowKey(cells) in index
    }
}

/** A reference to a rule of the source. It has no expression and nothing is evaluated (ADR-0204). */
class SkeletonRule internal constructor(
    val id: String,
    val clause: String,
    val title: String,
    tables: List<String>,
) {
    val tables: List<String> = java.util.List.copyOf(tables)
}

/**
 * A skeleton of `rule-skeleton/0` (ADR-0204): the shape of tables and references to rules, without any number, so that
 * it can be shared while the values stay with the customer. Experimental. Read it with [RuleSkeletonFormat] or
 * [RulePackageLoader.loadSkeleton].
 */
class RuleSkeleton internal constructor(
    override val id: String,
    override val edition: String,
    override val title: String,
    /** Which parts of the source the skeleton covers. */
    override val coverage: String,
    override val validFrom: LocalDate,
    /** The last day of validity (inclusive), or null. */
    override val validUntil: LocalDate?,
    jurisdictions: List<String>,
    sectors: List<String>,
    tables: List<SkeletonTable>,
    rules: List<SkeletonRule>,
) : RulePackageHeader {
    override val jurisdictions: List<String> = java.util.List.copyOf(jurisdictions)
    override val sectors: List<String> = java.util.List.copyOf(sectors)
    val tables: List<SkeletonTable> = java.util.List.copyOf(tables)
    val rules: List<SkeletonRule> = java.util.List.copyOf(rules)
    private val index: Map<String, SkeletonTable> = this.tables.associateBy { it.id }

    fun table(id: String): SkeletonTable? = index[id]

    companion object {
        const val SCHEMA_ID: String = "rule-skeleton/0"
    }
}
