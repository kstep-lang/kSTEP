package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.DUPLICATE
import dev.kstep.rules.report.requireLine
import java.io.InputStream

/**
 * Hand-written reader of `rule-package/0` (ADR-0201). Unknown fields are refused. There is no writer. [read] throws
 * [RulePackageException] for a bad document; I/O errors of the stream pass through.
 */
object RulePackageFormat {
    /** Class path resource of the JSON Schema. The schema is looser than this reader (see ADR-0201). */
    const val SCHEMA_RESOURCE: String = "/dev/kstep/rules/rule-package-0.schema.json"

    private val DOCUMENT_FIELDS =
        setOf(
            "schema",
            "id",
            "edition",
            "title",
            "coverage",
            "validFrom",
            "validUntil",
            "jurisdictions",
            "sectors",
            "tables",
        )
    private val TABLE_FIELDS = setOf("id", "title", "keys", "columns", "rows")

    /** Reads at most one byte more than the size limit. Does not close [input]. */
    fun read(input: InputStream): RulePackage = decode(input.readNBytes(RulePackageLimits.MAX_DOCUMENT_BYTES + 1))

    internal fun decode(bytes: ByteArray): RulePackage = document(openDocument(bytes, PackageDocument.PACKAGE))

    private fun document(r: PackageValueReader): RulePackage {
        requireSchema(r, RulePackage.SCHEMA_ID)
        r.only(DOCUMENT_FIELDS)
        val header = readHeader(r)
        val tableIds = HashSet<String>()
        val tables =
            r.objects("tables", RulePackageLimits.MAX_TABLES) { t ->
                val table = table(t)
                if (!tableIds.add(table.id)) t.fail(DUPLICATE, "the table id is used twice", "id")
                table
            }
        return RulePackage(
            header.id,
            header.edition,
            header.title,
            header.coverage,
            header.validFrom,
            header.validUntil,
            header.jurisdictions,
            header.sectors,
            tables,
        )
    }

    private fun table(r: PackageValueReader): RuleTable {
        r.only(TABLE_FIELDS)
        val id = r.string("id")
        r.guard { requireId("id", id) }
        val title = r.optionalString("title")
        title?.let { r.guard { requireLine("title", it, RulePackageLimits.MAX_TITLE_CHARS) } }
        val keys = readKeys(r)
        // Keys and columns share one name space: both are members of a row object.
        val names = keys.toHashSet()
        val columns = readColumns(r, names)
        val cells = HashSet<String>()
        val rows =
            r.objects("rows", RulePackageLimits.MAX_ROWS) { line ->
                val row = row(line, keys, columns, names)
                if (!cells.add(rowKey(row.keys))) line.fail(DUPLICATE, "the key combination occurs twice")
                row
            }
        return RuleTable(id, title, keys, columns, rows)
    }

    private fun row(
        r: PackageValueReader,
        keys: List<String>,
        columns: List<RuleColumn>,
        names: Set<String>,
    ): RuleRow {
        r.only(names)
        val cells =
            keys.map { key ->
                val cell = r.string(key)
                r.guard { requireKeyCell(key, cell) }
                cell
            }
        val values = columns.associate { it.id to RuleValue(r.number(it.id), it.unit) }
        return RuleRow(cells, values)
    }
}
