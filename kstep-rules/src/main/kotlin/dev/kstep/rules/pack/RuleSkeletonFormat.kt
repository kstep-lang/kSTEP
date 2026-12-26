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
    private val TABLE_FIELDS = setOf("id", "title", "clause", "keys", "columns", "rows", "checks")
    private val CHECK_FIELDS =
        mapOf(
            CheckKind.ROW_ORDER to setOf("kind", "columns", "key", "order"),
            CheckKind.COLUMN_ORDER to setOf("kind", "columns", "order"),
            CheckKind.GRID to setOf("kind", "columns", "grid"),
            CheckKind.NEIGHBOUR_MAGNITUDE to setOf("kind", "columns", "key"),
            CheckKind.SUM to setOf("kind", "total", "parts"),
        )
    private val CHECK_KINDS = CheckKind.entries.associateBy { it.id }
    private val CELL_ORDERS = CellOrder.entries.associateBy { it.id }
    private val VALUE_GRIDS = ValueGrid.entries.associateBy { it.id }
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
        return SkeletonTable(id, title, clause, keys, columns, rows, checks(r, keys, columns))
    }

    private fun checks(
        r: PackageValueReader,
        keys: List<String>,
        columns: List<RuleColumn>,
    ): List<SkeletonCheck> {
        if (!r.has("checks")) return emptyList()
        val units = columns.associate { it.id to it.unit }
        return r.objects("checks", RulePackageLimits.MAX_CHECKS) { check(it, keys, units) }
    }

    private fun check(
        r: PackageValueReader,
        keys: List<String>,
        units: Map<String, RuleUnit>,
    ): SkeletonCheck {
        val kind = r.choice("kind", CHECK_KINDS)
        r.only(CHECK_FIELDS.getValue(kind))

        fun columnList(field: String): List<String> {
            val ids = r.strings(field, RulePackageLimits.MAX_COLUMNS)
            ids.forEachIndexed { i, id ->
                if (id !in units) r.fail(INVALID_VALUE, "names no column of this table", "$field/$i")
            }
            return ids
        }

        fun atLeastTwoOfOneUnit(
            field: String,
            ids: List<String>,
        ) {
            if (ids.size < 2) r.fail(INVALID_VALUE, "must name at least 2 columns", field)
            if (ids.mapTo(HashSet()) { units.getValue(it) }.size > 1) {
                r.fail(INVALID_VALUE, "the columns have different units", field)
            }
        }

        fun key(): String {
            val key = r.string("key")
            if (key !in keys) r.fail(INVALID_VALUE, "names no key of this table", "key")
            return key
        }

        return when (kind) {
            CheckKind.ROW_ORDER -> RowOrderCheck(columnList("columns"), key(), r.choice("order", CELL_ORDERS))
            CheckKind.COLUMN_ORDER -> {
                val ids = columnList("columns")
                atLeastTwoOfOneUnit("columns", ids)
                ColumnOrderCheck(ids, r.choice("order", CELL_ORDERS))
            }
            CheckKind.GRID -> GridCheck(columnList("columns"), r.choice("grid", VALUE_GRIDS))
            CheckKind.NEIGHBOUR_MAGNITUDE -> NeighbourMagnitudeCheck(columnList("columns"), key())
            CheckKind.SUM -> {
                val total = r.string("total")
                if (total !in units) r.fail(INVALID_VALUE, "names no column of this table", "total")
                val parts = columnList("parts")
                if (total in parts) r.fail(INVALID_VALUE, "the total must not be one of the parts", "total")
                atLeastTwoOfOneUnit("parts", parts)
                if (units.getValue(total) != units.getValue(parts.first())) {
                    r.fail(INVALID_VALUE, "the columns have different units", "total")
                }
                SumCheck(total, parts)
            }
        }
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
