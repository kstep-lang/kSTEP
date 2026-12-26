package dev.kstep.rules.pack

import java.time.LocalDate

/** The closed list of units. There is one unit per quantity and no conversion. */
enum class RuleUnit(
    val id: String,
) {
    MM("mm"),
    MM2("mm2"),
    MM3("mm3"),
    DEG("deg"),
    KG("kg"),
    KG_PER_M3("kg/m3"),

    /** Dimensionless. */
    ONE("1"),
}

/** A number of a table cell together with the unit of its column. */
class RuleValue internal constructor(
    val number: Double,
    val unit: RuleUnit,
)

class RuleColumn internal constructor(
    val id: String,
    val unit: RuleUnit,
)

/**
 * The key cells of a row as one string. A `List` key is not `Comparable`, so a hash map bucket full of colliding
 * cells would be searched linearly. Unambiguous for cells without '\n', which the reader guarantees.
 */
internal fun rowKey(cells: List<String>): String = cells.joinToString("\n")

/** One line of a table: the key cells in the order of [RuleTable.keys] and one value per column. */
class RuleRow internal constructor(
    keys: List<String>,
    private val values: Map<String, RuleValue>,
) {
    val keys: List<String> = java.util.List.copyOf(keys)

    fun value(column: String): RuleValue? = values[column]
}

class RuleTable internal constructor(
    val id: String,
    val title: String?,
    keys: List<String>,
    columns: List<RuleColumn>,
    rows: List<RuleRow>,
) {
    val keys: List<String> = java.util.List.copyOf(keys)
    val columns: List<RuleColumn> = java.util.List.copyOf(columns)
    val rows: List<RuleRow> = java.util.List.copyOf(rows)
    private val index: Map<String, RuleRow> = this.rows.associateBy { rowKey(it.keys) }

    /** The row whose key cells equal [keys] exactly (case matters), or null. */
    fun find(keys: List<String>): RuleRow? {
        if (keys.size != this.keys.size || keys.any { '\n' in it }) return null
        return index[rowKey(keys)]
    }
}

/**
 * A rule package of `rule-package/0` (ADR-0201): data only, nothing in it is executed. It is experimental. No package
 * is ever chosen automatically; [validityOn] and [RulePackageScope] only say whether a named package fits a day, a
 * jurisdiction and a sector (ADR-0202). Read it with [RulePackageFormat] or [RulePackageLoader].
 */
class RulePackage internal constructor(
    override val id: String,
    override val edition: String,
    override val title: String,
    /** Which parts of the source the package covers. */
    override val coverage: String,
    override val validFrom: LocalDate,
    /** The last day of validity (inclusive), or null. */
    override val validUntil: LocalDate?,
    jurisdictions: List<String>,
    sectors: List<String>,
    tables: List<RuleTable>,
) : RulePackageHeader {
    override val jurisdictions: List<String> = java.util.List.copyOf(jurisdictions)
    override val sectors: List<String> = java.util.List.copyOf(sectors)
    val tables: List<RuleTable> = java.util.List.copyOf(tables)

    fun table(id: String): RuleTable? = tables.firstOrNull { it.id == id }

    companion object {
        const val SCHEMA_ID: String = "rule-package/0"

        /** As the only element of [jurisdictions] or [sectors]: every one. */
        const val ANY: String = "*"
    }
}
