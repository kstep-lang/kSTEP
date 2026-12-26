package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageErrorKind.DUPLICATE
import dev.kstep.rules.pack.RulePackageErrorKind.INVALID_VALUE
import dev.kstep.rules.pack.RulePackageErrorKind.UNSUPPORTED_SCHEMA
import dev.kstep.rules.report.requireLine
import dev.kstep.rules.report.requireText
import java.time.LocalDate

// The parts that `rule-package/0`, `rule-skeleton/0` and `rule-values/0` read alike.

private val COLUMN_FIELDS = setOf("id", "unit")

/** Fields of the document head, without `schema`. */
internal class PackageHeader(
    val id: String,
    val edition: String,
    val title: String,
    val coverage: String,
    val validFrom: LocalDate,
    val validUntil: LocalDate?,
    val jurisdictions: List<String>,
    val sectors: List<String>,
)

/** To be called before everything else: a later format is reported as such, not as a list of unknown fields. */
internal fun requireSchema(
    r: PackageValueReader,
    schema: String,
) {
    if (r.string("schema") != schema) r.fail(UNSUPPORTED_SCHEMA, "only '$schema' is supported", "schema")
}

/** `id` to `sectors`, in the order in which they are checked. */
internal fun readHeader(r: PackageValueReader): PackageHeader {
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
    val jurisdictions = readScope(r, "jurisdictions", RulePackageLimits.MAX_JURISDICTIONS, ::requireJurisdiction)
    val sectors = readScope(r, "sectors", RulePackageLimits.MAX_SECTORS, ::requireId)
    return PackageHeader(id, edition, title, coverage, validFrom, validUntil, jurisdictions, sectors)
}

/** `jurisdictions` or `sectors`: names, or `*` alone. */
private fun readScope(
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

/** The names of the key columns of a table. */
internal fun readKeys(r: PackageValueReader): List<String> {
    val keys = r.strings("keys", RulePackageLimits.MAX_KEYS)
    keys.forEachIndexed { i, key -> r.guard { requireId("keys/$i", key) } }
    return keys
}

/** The value columns of a table. [names] holds the key names and receives the column names: one name space. */
internal fun readColumns(
    r: PackageValueReader,
    names: MutableSet<String>,
): List<RuleColumn> =
    r.objects("columns", RulePackageLimits.MAX_COLUMNS) { c ->
        val column = readColumn(c)
        if (!names.add(column.id)) c.fail(DUPLICATE, "the name is used twice in this table", "id")
        column
    }

private fun readColumn(r: PackageValueReader): RuleColumn {
    r.only(COLUMN_FIELDS)
    val id = r.string("id")
    r.guard { requireId("id", id) }
    val name = r.string("unit")
    val unit =
        RuleUnit.entries.firstOrNull { it.id == name }
            ?: r.fail(
                INVALID_VALUE,
                if (r.document.quotes) "unknown unit '${quoted(name)}'" else "unknown unit",
                "unit",
            )
    return RuleColumn(id, unit)
}
