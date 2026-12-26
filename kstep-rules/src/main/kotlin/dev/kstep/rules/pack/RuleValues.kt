package dev.kstep.rules.pack

import dev.kstep.rules.report.InvalidFieldException
import dev.kstep.rules.report.requireLine
import java.time.LocalDate

// No class here may be a data class: a generated toString() would print values and their origin (ADR-0204).

/** How far a cell has been captured. A statement of the file, not a signature. */
enum class CellStatus(
    val id: String,
) {
    EMPTY("empty"),
    DRAFT("draft"),
    ENTERED("entered"),
    VERIFIED("verified"),
    ;

    /** Only [VERIFIED]: a value entered once is not verified (ADR-0204). */
    val isVerified: Boolean get() = this == VERIFIED
}

/** How a value got into the file. There is deliberately no method for extraction from a PDF or by a model. */
enum class EntryMethod(
    val id: String,
) {
    TYPED("typed"),
    IMPORTED("imported"),
}

enum class VerificationMethod(
    val id: String,
) {
    DOUBLE_ENTRY("double-entry"),
    DOUBLE_ENTRY_SAME_PERSON("double-entry-same-person"),
}

/** Where a value comes from, who captured it and when. */
class CellOrigin internal constructor(
    val place: String,
    val by: String,
    val on: LocalDate,
    val method: EntryMethod,
)

/** Who checked a value and how. */
class CellVerification internal constructor(
    val by: String,
    val on: LocalDate,
    val method: VerificationMethod,
)

/**
 * One cell: the key cells of its row, the column and the status. [value] and [origin] are null exactly for
 * [CellStatus.EMPTY]; [verification] is set exactly for [CellStatus.VERIFIED].
 */
class ValueCell internal constructor(
    row: List<String>,
    val column: String,
    val status: CellStatus,
    val value: WithheldValue?,
    val origin: CellOrigin?,
    val verification: CellVerification?,
) {
    val row: List<String> = java.util.List.copyOf(row)
}

/** The captured cells of one table. [keys] and [columns] repeat those of the skeleton, with the units. */
class ValueTable internal constructor(
    val id: String,
    keys: List<String>,
    columns: List<RuleColumn>,
    cells: List<ValueCell>,
) {
    val keys: List<String> = java.util.List.copyOf(keys)
    val columns: List<RuleColumn> = java.util.List.copyOf(columns)
    val cells: List<ValueCell> = java.util.List.copyOf(cells)
    private val index: Map<String, ValueCell> = this.cells.associateBy { rowKey(it.row + it.column) }

    /** The entry for the row with exactly these key cells and this column, or null. */
    fun cell(
        row: List<String>,
        column: String,
    ): ValueCell? {
        if (row.size != keys.size || '\n' in column || row.any { '\n' in it }) return null
        return index[rowKey(row + column)]
    }
}

/** The document the values were taken from. */
class ValueSource internal constructor(
    val document: String,
    val licensee: String?,
    val acquired: LocalDate?,
) {
    companion object {
        /**
         * The source of a new values file (ADR-0207). The texts follow the rules of the reader.
         *
         * @throws RulePackageException (`KSTEP-N-006`) if a text is not one accepted line; the message quotes nothing.
         */
        fun of(
            document: String,
            licensee: String? = null,
            acquired: LocalDate? = null,
        ): ValueSource {
            requireSourceLine("document", document)
            licensee?.let { requireSourceLine("licensee", it) }
            return ValueSource(document, licensee, acquired)
        }

        private fun requireSourceLine(
            field: String,
            value: String,
        ) {
            try {
                requireLine(field, value, RulePackageLimits.MAX_TITLE_CHARS)
            } catch (e: InvalidFieldException) {
                throw RulePackageException(
                    RulePackageErrorKind.INVALID_VALUE,
                    "/source/$field",
                    e.message.orEmpty(),
                    PackageDocument.VALUES,
                )
            }
        }
    }
}

/**
 * A values file of `rule-values/0` (ADR-0204): the numbers for one skeleton, with status and origin per cell. It stays
 * with the customer. Experimental. Read it with [RuleValuesFormat] or [RulePackageLoader.loadValues], then combine it
 * with [fill].
 */
class RuleValues internal constructor(
    val skeletonId: String,
    val skeletonEdition: String,
    val source: ValueSource,
    tables: List<ValueTable>,
) {
    val tables: List<ValueTable> = java.util.List.copyOf(tables)
    private val index: Map<String, ValueTable> = this.tables.associateBy { it.id }

    fun table(id: String): ValueTable? = index[id]

    companion object {
        const val SCHEMA_ID: String = "rule-values/0"
    }
}
