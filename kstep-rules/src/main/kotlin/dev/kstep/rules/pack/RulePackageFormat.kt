package dev.kstep.rules.pack

import dev.kstep.rules.json.JsonGuard
import dev.kstep.rules.json.JsonGuardLimits
import dev.kstep.rules.json.JsonProblem
import dev.kstep.rules.json.decodeStrictUtf8
import dev.kstep.rules.pack.RulePackageErrorKind.DUPLICATE
import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.pack.RulePackageErrorKind.LIMIT_EXCEEDED
import dev.kstep.rules.pack.RulePackageErrorKind.MALFORMED_JSON
import dev.kstep.rules.pack.RulePackageErrorKind.TOO_LARGE
import dev.kstep.rules.pack.RulePackageErrorKind.UNSUPPORTED_SCHEMA
import dev.kstep.rules.pack.RulePackageErrorKind.WRONG_TYPE
import dev.kstep.rules.report.requireLine
import dev.kstep.rules.report.requireText
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.InputStream

/**
 * Hand-written reader of `rule-package/0` (ADR-0201). Unknown fields are refused. There is no writer. [read] throws
 * [RulePackageException] for a bad document; I/O errors of the stream pass through.
 */
object RulePackageFormat {
    /** Class path resource of the JSON Schema. The schema is looser than this reader (see ADR-0201). */
    const val SCHEMA_RESOURCE: String = "/dev/kstep/rules/rule-package-0.schema.json"

    private val GUARD_LIMITS =
        JsonGuardLimits(
            depth = RulePackageLimits.MAX_JSON_DEPTH,
            totalValues = RulePackageLimits.MAX_TOTAL_VALUES,
            rawStringChars = RulePackageLimits.MAX_RAW_STRING_CHARS,
            numberChars = RulePackageLimits.MAX_NUMBER_CHARS,
        )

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
    private val COLUMN_FIELDS = setOf("id", "unit")

    /** Reads at most one byte more than the size limit. Does not close [input]. */
    fun read(input: InputStream): RulePackage = decode(input.readNBytes(RulePackageLimits.MAX_DOCUMENT_BYTES + 1))

    internal fun decode(bytes: ByteArray): RulePackage {
        if (bytes.size > RulePackageLimits.MAX_DOCUMENT_BYTES) {
            refuse(TOO_LARGE, "document has more than ${RulePackageLimits.MAX_DOCUMENT_BYTES} bytes")
        }
        val text = decodeStrictUtf8(bytes) ?: refuse(MALFORMED_JSON, "not valid UTF-8")
        JsonGuard.check(text, GUARD_LIMITS) { problem, message ->
            val kind =
                when (problem) {
                    JsonProblem.TOO_DEEP -> RulePackageErrorKind.TOO_DEEP
                    JsonProblem.LIMIT_EXCEEDED -> LIMIT_EXCEEDED
                    JsonProblem.MALFORMED -> MALFORMED_JSON
                    JsonProblem.NON_FINITE -> RulePackageErrorKind.NON_FINITE_NUMBER
                }
            refuse(kind, message)
        }
        val root =
            try {
                Json.parseToJsonElement(text)
            } catch (_: SerializationException) {
                // No cause and no parser message: both quote the input.
                refuse(MALFORMED_JSON, "not a JSON document")
            }
        val o = root as? JsonObject ?: refuse(WRONG_TYPE, "the document must be an object")
        return document(PackageValueReader(o, ""))
    }

    private fun refuse(
        kind: RulePackageErrorKind,
        message: String,
    ): Nothing = throw RulePackageException(kind, "", message)

    private fun document(r: PackageValueReader): RulePackage {
        // Before everything else: a later format is reported as such, not as a list of unknown fields.
        if (r.string("schema") != RulePackage.SCHEMA_ID) {
            r.fail(UNSUPPORTED_SCHEMA, "only '${RulePackage.SCHEMA_ID}' is supported", "schema")
        }
        r.only(DOCUMENT_FIELDS)
        val id = r.string("id")
        r.guard { requireId("id", id) }
        val edition = r.string("edition")
        r.guard { requireEdition("edition", edition) }
        val title = r.string("title")
        r.guard { requireLine("title", title, RulePackageLimits.MAX_TITLE_CHARS) }
        val coverage = r.string("coverage")
        r.guard { requireText("coverage", coverage) }
        val validFrom = r.date("validFrom")
        val validUntil = r.optionalDate("validUntil")
        if (validUntil?.isBefore(validFrom) == true) {
            r.fail(INVALID_VALUE, "must not be before 'validFrom'", "validUntil")
        }
        val jurisdictions = scope(r, "jurisdictions", RulePackageLimits.MAX_JURISDICTIONS, ::requireJurisdiction)
        val sectors = scope(r, "sectors", RulePackageLimits.MAX_SECTORS, ::requireId)
        val tableIds = HashSet<String>()
        val tables =
            r.objects("tables", RulePackageLimits.MAX_TABLES) { t ->
                val table = table(t)
                if (!tableIds.add(table.id)) t.fail(DUPLICATE, "the table id is used twice", "id")
                table
            }
        return RulePackage(id, edition, title, coverage, validFrom, validUntil, jurisdictions, sectors, tables)
    }

    /** `jurisdictions` or `sectors`: names, or `*` alone. */
    private fun scope(
        r: PackageValueReader,
        key: String,
        max: Int,
        check: (String, String) -> Unit,
    ): List<String> {
        val entries = r.strings(key, max)
        if (entries != listOf(RulePackage.ANY)) {
            entries.forEachIndexed { i, entry -> r.guard { check("$key/$i", entry) } }
        }
        return entries
    }

    private fun table(r: PackageValueReader): RuleTable {
        r.only(TABLE_FIELDS)
        val id = r.string("id")
        r.guard { requireId("id", id) }
        val title = r.optionalString("title")
        title?.let { r.guard { requireLine("title", it, RulePackageLimits.MAX_TITLE_CHARS) } }
        val keys = r.strings("keys", RulePackageLimits.MAX_KEYS)
        keys.forEachIndexed { i, key -> r.guard { requireId("keys/$i", key) } }
        // Keys and columns share one name space: both are members of a row object.
        val names = keys.toHashSet()
        val columns =
            r.objects("columns", RulePackageLimits.MAX_COLUMNS) { c ->
                val column = column(c)
                if (!names.add(column.id)) c.fail(DUPLICATE, "the name is used twice in this table", "id")
                column
            }
        val cells = HashSet<String>()
        val rows =
            r.objects("rows", RulePackageLimits.MAX_ROWS) { line ->
                val row = row(line, keys, columns, names)
                if (!cells.add(rowKey(row.keys))) line.fail(DUPLICATE, "the key combination occurs twice")
                row
            }
        return RuleTable(id, title, keys, columns, rows)
    }

    private fun column(r: PackageValueReader): RuleColumn {
        r.only(COLUMN_FIELDS)
        val id = r.string("id")
        r.guard { requireId("id", id) }
        val name = r.string("unit")
        val unit =
            RuleUnit.entries.firstOrNull { it.id == name }
                ?: r.fail(INVALID_VALUE, "unknown unit '${quoted(name)}'", "unit")
        return RuleColumn(id, unit)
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
