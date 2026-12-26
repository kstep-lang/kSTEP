package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.DUPLICATE
import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.report.requireLine
import java.io.InputStream

/**
 * Hand-written reader of `rule-values/0` (ADR-0204). Unknown fields are refused. There is no writer. [read] throws
 * [RulePackageException] for a bad document; its message quotes nothing from the input, neither values nor names. I/O
 * errors of the stream pass through.
 */
object RuleValuesFormat {
    /** Class path resource of the JSON Schema. The schema is looser than this reader (see ADR-0204). */
    const val SCHEMA_RESOURCE: String = "/dev/kstep/rules/rule-values-0.schema.json"

    private val DOCUMENT_FIELDS = setOf("schema", "skeleton", "source", "tables")
    private val SKELETON_FIELDS = setOf("id", "edition")
    private val SOURCE_FIELDS = setOf("document", "licensee", "acquired")
    private val TABLE_FIELDS = setOf("id", "keys", "columns", "cells")
    private val CELL_FIELDS = setOf("row", "column", "status", "value", "origin", "verification")
    private val ORIGIN_FIELDS = setOf("place", "by", "on", "method")
    private val VERIFICATION_FIELDS = setOf("by", "on", "method")

    private val STATUSES = CellStatus.entries.associateBy { it.id }
    private val ENTRY_METHODS = EntryMethod.entries.associateBy { it.id }
    private val VERIFICATION_METHODS = VerificationMethod.entries.associateBy { it.id }

    /** Reads at most one byte more than the size limit. Does not close [input]. */
    fun read(input: InputStream): RuleValues = decode(input.readNBytes(RulePackageLimits.MAX_DOCUMENT_BYTES + 1))

    internal fun decode(bytes: ByteArray): RuleValues = document(openDocument(bytes, PackageDocument.VALUES))

    private fun document(r: PackageValueReader): RuleValues {
        requireSchema(r, RuleValues.SCHEMA_ID)
        r.only(DOCUMENT_FIELDS)
        val skeleton = r.child("skeleton")
        skeleton.only(SKELETON_FIELDS)
        val skeletonId = skeleton.string("id")
        skeleton.guard { requireId("id", skeletonId) }
        val edition = skeleton.string("edition")
        skeleton.guard { requireEdition("edition", edition) }
        val source = source(r.child("source"))
        val tableIds = HashSet<String>()
        val tables =
            r.objects("tables", RulePackageLimits.MAX_TABLES) { t ->
                val table = table(t)
                if (!tableIds.add(table.id)) t.fail(DUPLICATE, "the table id is used twice", "id")
                table
            }
        return RuleValues(skeletonId, edition, source, tables)
    }

    private fun source(r: PackageValueReader): ValueSource {
        r.only(SOURCE_FIELDS)
        val document = r.string("document")
        r.guard { requireLine("document", document, RulePackageLimits.MAX_TITLE_CHARS) }
        val licensee = r.optionalString("licensee")
        licensee?.let { r.guard { requireLine("licensee", it, RulePackageLimits.MAX_TITLE_CHARS) } }
        return ValueSource(document, licensee, r.optionalDate("acquired"))
    }

    private fun table(r: PackageValueReader): ValueTable {
        r.only(TABLE_FIELDS)
        val id = r.string("id")
        r.guard { requireId("id", id) }
        val keys = readKeys(r)
        val columns = readColumns(r, keys.toHashSet())
        val units = columns.associate { it.id to it.unit }
        val seen = HashSet<String>()
        val cells =
            r.objects("cells", RulePackageLimits.MAX_CELLS) { c ->
                val cell = cell(c, keys.size, units)
                if (!seen.add(rowKey(cell.row + cell.column))) c.fail(DUPLICATE, "the cell occurs twice")
                cell
            }
        return ValueTable(id, keys, columns, cells)
    }

    private fun cell(
        r: PackageValueReader,
        keyCount: Int,
        units: Map<String, RuleUnit>,
    ): ValueCell {
        r.only(CELL_FIELDS)
        val row = r.keyCells("row", keyCount)
        row.forEachIndexed { i, key -> r.guard { requireKeyCell("row/$i", key) } }
        val column = r.string("column")
        val unit = units[column] ?: r.fail(INVALID_VALUE, "not a column of this table", "column")
        // The status decides first which fields may be there; a forbidden field is never decoded.
        val status = r.choice("status", STATUSES)
        forbiddenWith(status).firstOrNull(r::has)?.let {
            r.fail(INVALID_VALUE, "not allowed with status '${status.id}'", it)
        }
        if (status == CellStatus.EMPTY) return ValueCell(row, column, status, null, null, null)
        val value = RuleValue(r.number("value"), unit)
        val origin = origin(r.child("origin"))
        val verification =
            if (status == CellStatus.VERIFIED) verification(r.child("verification"), origin) else null
        return ValueCell(row, column, status, value, origin, verification)
    }

    private fun forbiddenWith(status: CellStatus): List<String> =
        when (status) {
            CellStatus.EMPTY -> listOf("value", "origin", "verification")
            CellStatus.DRAFT, CellStatus.ENTERED -> listOf("verification")
            CellStatus.VERIFIED -> emptyList()
        }

    private fun origin(r: PackageValueReader): CellOrigin {
        r.only(ORIGIN_FIELDS)
        val place = r.string("place")
        r.guard { requireLine("place", place, RulePackageLimits.MAX_TITLE_CHARS) }
        val by = r.string("by")
        r.guard { requireLine("by", by, RulePackageLimits.MAX_ID_CHARS) }
        val on = r.date("on")
        return CellOrigin(place, by, on, r.choice("method", ENTRY_METHODS))
    }

    private fun verification(
        r: PackageValueReader,
        origin: CellOrigin,
    ): CellVerification {
        r.only(VERIFICATION_FIELDS)
        val by = r.string("by")
        r.guard { requireLine("by", by, RulePackageLimits.MAX_ID_CHARS) }
        val on = r.date("on")
        if (on.isBefore(origin.on)) r.fail(INVALID_VALUE, "must not be before the day of the origin", "on")
        val method = r.choice("method", VERIFICATION_METHODS)
        if (method == VerificationMethod.DOUBLE_ENTRY && by == origin.by) {
            r.fail(INVALID_VALUE, "'double-entry' needs another person than the origin", "by")
        }
        return CellVerification(by, on, method)
    }
}
