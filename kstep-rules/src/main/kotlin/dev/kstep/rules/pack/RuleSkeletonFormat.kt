package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.DUPLICATE
import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.report.requireLine
import java.io.InputStream

/**
 * Hand-written reader of `rule-skeleton/0` (ADR-0204). Unknown fields are refused and no field takes a number. There is
 * no writer. [read] throws [RulePackageException] for a bad document; its message quotes nothing from the input. I/O
 * errors of the stream pass through.
 */
object RuleSkeletonFormat {
    /** Class path resource of the JSON Schema. The schema is looser than this reader (see ADR-0204). */
    const val SCHEMA_RESOURCE: String = "/dev/kstep/rules/rule-skeleton-0.schema.json"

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
            "rules",
        )
    private val TABLE_FIELDS = setOf("id", "title", "clause", "keys", "columns", "rows")
    private val RULE_FIELDS = setOf("id", "clause", "title", "tables")

    /** Reads at most one byte more than the size limit. Does not close [input]. */
    fun read(input: InputStream): RuleSkeleton = decode(input.readNBytes(RulePackageLimits.MAX_DOCUMENT_BYTES + 1))

    internal fun decode(bytes: ByteArray): RuleSkeleton = document(openDocument(bytes, PackageDocument.SKELETON))

    private fun document(r: PackageValueReader): RuleSkeleton {
        requireSchema(r, RuleSkeleton.SCHEMA_ID)
        r.only(DOCUMENT_FIELDS)
        val header = readHeader(r)
        val tableIds = HashSet<String>()
        val tables =
            r.objects("tables", RulePackageLimits.MAX_TABLES) { t ->
                val table = table(t)
                if (!tableIds.add(table.id)) t.fail(DUPLICATE, "the table id is used twice", "id")
                table
            }
        val ruleIds = HashSet<String>()
        val rules =
            if (r.has("rules")) {
                r.objects("rules", RulePackageLimits.MAX_RULES) { x ->
                    val rule = rule(x, tableIds)
                    if (!ruleIds.add(rule.id)) x.fail(DUPLICATE, "the rule id is used twice", "id")
                    rule
                }
            } else {
                emptyList()
            }
        return RuleSkeleton(
            header.id,
            header.edition,
            header.title,
            header.coverage,
            header.validFrom,
            header.validUntil,
            header.jurisdictions,
            header.sectors,
            tables,
            rules,
        )
    }

    private fun table(r: PackageValueReader): SkeletonTable {
        r.only(TABLE_FIELDS)
        val id = r.string("id")
        r.guard { requireId("id", id) }
        val title = r.optionalString("title")
        title?.let { r.guard { requireLine("title", it, RulePackageLimits.MAX_TITLE_CHARS) } }
        val clause = r.optionalString("clause")
        clause?.let { r.guard { requireLine("clause", it, RulePackageLimits.MAX_TITLE_CHARS) } }
        val keys = readKeys(r)
        val columns = readColumns(r, keys.toHashSet())
        val rows = r.keyRows("rows", RulePackageLimits.MAX_ROWS, keys.size)
        val seen = HashSet<String>()
        rows.forEachIndexed { i, row ->
            row.forEachIndexed { j, cell -> r.guard { requireKeyCell("rows/$i/$j", cell) } }
            if (!seen.add(rowKey(row))) r.fail(DUPLICATE, "the key combination occurs twice", "rows/$i")
        }
        return SkeletonTable(id, title, clause, keys, columns, rows)
    }

    private fun rule(
        r: PackageValueReader,
        tableIds: Set<String>,
    ): SkeletonRule {
        r.only(RULE_FIELDS)
        val id = r.string("id")
        r.guard { requireId("id", id) }
        val clause = r.string("clause")
        r.guard { requireLine("clause", clause, RulePackageLimits.MAX_TITLE_CHARS) }
        val title = r.string("title")
        r.guard { requireLine("title", title, RulePackageLimits.MAX_TITLE_CHARS) }
        val tables = r.strings("tables", RulePackageLimits.MAX_TABLES)
        tables.forEachIndexed { i, table ->
            if (table !in tableIds) r.fail(INVALID_VALUE, "names no table of this skeleton", "tables/$i")
        }
        return SkeletonRule(id, clause, title, tables)
    }
}
