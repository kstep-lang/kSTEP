package dev.kstep.script

import dev.kstep.rules.pack.LoadedRulePackage
import dev.kstep.rules.pack.RulePackage
import dev.kstep.rules.pack.RulePackageException
import dev.kstep.rules.pack.RulePackageLoader
import dev.kstep.rules.pack.RulePackageScope
import dev.kstep.rules.pack.RulePackageValidity
import dev.kstep.rules.pack.RuleTable
import dev.kstep.rules.pack.validityOn
import dev.kstep.rules.report.RulePackageRef
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject
import java.time.LocalDate
import java.util.Collections

// `standards { use(...) }` of a script (ADR-0202). Loading a package checks none of its rules: every result here is
// `not_applicable` or `not_checked`, never `satisfied`.

/** Error codes of `standards(...)` and `use(...)` (ADR-0202). The loader codes `KSTEP-N-001` to `006` also apply. */
object KStepStandardsCodes {
    /** The package is expired or not yet valid on the day of the run. */
    const val NOT_VALID = "KSTEP-N-007"

    /** A package id is used twice, or `standards` is declared twice. */
    const val DUPLICATE = "KSTEP-N-008"

    /** The file holds another id or edition than `use` names. */
    const val IDENTITY = "KSTEP-N-009"

    /** An unacceptable jurisdiction or sector, an empty block, or `use` after the block. */
    const val INVALID = "KSTEP-N-010"

    /** `standard(...)`: package not loaded, table, column or row missing, or wrong key names (ADR-0203). */
    const val LOOKUP = "KSTEP-N-011"

    /** `standard(...)`: the unit is unknown or not the unit of the column (ADR-0203). */
    const val UNIT = "KSTEP-N-012"

    /** `standard(...)`: more than 256 different lookups in one script (ADR-0203). */
    const val LIMIT = "KSTEP-N-013"
}

/** A structured failure of `standards(...)` or `use(...)`; [code] is a `KSTEP-N-...` code. */
class StandardsException(
    val code: String,
    message: String,
) : RuntimeException(message)

/** One loaded package of a run; [file] is the normalised path as in the dependencies. */
data class UsedRulePackage(
    val file: String,
    val ref: RulePackageRef,
    /** Only `true` if jurisdiction and sector match and the day of the run was known (and lies in the validity). */
    val applies: Boolean,
)

/** Receiver of a `standards(...)` block: names the rule packages of the project. Experimental until 1.0. */
@KStepDsl
class StandardsScope internal constructor(
    private val registry: StandardsRegistry,
) {
    /**
     * Loads the rule package [file] (relative to the script, rules of [inputFile]), which must have this [id] and
     * [edition]. Nothing is searched or chosen automatically. No rule of the package is checked.
     */
    fun use(
        id: String,
        edition: String,
        file: String,
    ) = registry.use(id, edition, file)
}

/** The `standards` declaration of one script. */
internal class StandardsRegistry(
    private val onRejected: () -> Unit,
) {
    private class Entry(
        val rulePackage: RulePackage,
        val asOf: LocalDate?,
        val sha256: String,
    )

    private data class LookupKey(
        val packageId: String,
        val table: String,
        val row: List<String>,
        val column: String,
    )

    private var declared = false
    private var open = false
    private var scope: RulePackageScope? = null
    private var calls = 0
    private val ids = HashSet<String>()
    private val entries = mutableListOf<Entry>()

    // In the order of the first read (ADR-0203).
    private val lookups = LinkedHashMap<LookupKey, StandardValue>()

    fun declare(
        jurisdiction: String,
        sector: String,
        block: StandardsScope.() -> Unit,
    ) {
        if (declared) {
            throw StandardsException(KStepStandardsCodes.DUPLICATE, "standards(...) can be declared only once")
        }
        // Set on entry: a failed first block must not be replaced by a second one.
        declared = true
        scope =
            try {
                RulePackageScope(jurisdiction, sector)
            } catch (_: IllegalArgumentException) {
                throw StandardsException(
                    KStepStandardsCodes.INVALID,
                    "standards(...): jurisdiction must be two upper-case letters such as 'DE', " +
                        "sector a lower-case name such as 'machinery'",
                )
            }
        open = true
        try {
            StandardsScope(this).block()
        } finally {
            open = false
        }
        if (calls == 0) {
            throw StandardsException(KStepStandardsCodes.INVALID, "standards(...): the block names no rule package")
        }
    }

    fun use(
        id: String,
        edition: String,
        file: String,
    ) {
        try {
            load(id, edition, file)
        } catch (e: Throwable) {
            // Also when the script catches the error: the package is missing from the results.
            onRejected()
            throw e
        }
    }

    private fun load(
        id: String,
        edition: String,
        file: String,
    ) {
        val shown = "use '${PartRules.shown(id)}'"
        if (!open) {
            throw StandardsException(KStepStandardsCodes.INVALID, "$shown: only allowed inside its standards block")
        }
        calls++
        if (id in ids) {
            throw StandardsException(KStepStandardsCodes.DUPLICATE, "$shown: this package id is used twice")
        }
        val resolved = resolveAndRecordInput(file)
        // The same thread and run as in resolveAndRecordInput, which failed without a recorder.
        val recorder = checkNotNull(KStepScriptHost.currentRecorder())
        val loaded: LoadedRulePackage =
            try {
                RulePackageLoader.loadHashed(recorder.baseReal, resolved.relative)
            } catch (e: RulePackageException) {
                // No cause: the loader message holds no path and no content, and nothing else is added.
                throw StandardsException(e.code, "$shown: ${e.message}")
            }
        val rulePackage = loaded.rulePackage
        if (rulePackage.id != id || rulePackage.edition != edition) {
            val what = if (rulePackage.id != id) "id" else "edition"
            throw StandardsException(
                KStepStandardsCodes.IDENTITY,
                "$shown: the file holds another $what than the one named",
            )
        }
        val asOf = recorder.asOf
        if (asOf != null) requireValid(rulePackage, asOf)
        val project = checkNotNull(scope)
        ids += id
        entries += Entry(rulePackage, asOf, loaded.ref().sha256)
        recorder.recordPackage(
            UsedRulePackage(
                resolved.relative,
                loaded.ref(),
                asOf != null && project.coversJurisdiction(rulePackage) && project.coversSector(rulePackage),
            ),
        )
    }

    // Only validated fields of the package are quoted.
    private fun requireValid(
        rulePackage: RulePackage,
        asOf: LocalDate,
    ) {
        val problem =
            when (rulePackage.validityOn(asOf)) {
                RulePackageValidity.VALID -> return
                RulePackageValidity.NOT_YET_VALID -> "is not yet valid on $asOf (valid from ${rulePackage.validFrom})"
                RulePackageValidity.EXPIRED -> "is expired on $asOf (valid until ${rulePackage.validUntil})"
            }
        throw StandardsException(
            KStepStandardsCodes.NOT_VALID,
            "use '${rulePackage.id}': edition '${rulePackage.edition}' $problem",
        )
    }

    /**
     * The value of one cell of a loaded package (ADR-0203). The checks run in this order: package, table, column, unit,
     * key names, row, limit. The same lookup returns the same instance. Messages name only what was asked for and ids of
     * the package, never titles, coverage, paths or cell contents.
     */
    fun lookup(
        packageId: String,
        table: String,
        row: List<Pair<String, String>>,
        column: String,
        unit: String,
    ): StandardValue {
        val shown = "standard '${PartRules.shown(packageId)}' table '${PartRules.shown(table)}'"
        val entry =
            entries.firstOrNull { it.rulePackage.id == packageId }
                ?: throw lookupError(
                    "$shown: the package is not loaded; name it with standards { use(...) } before this call",
                )
        val rulePackage = entry.rulePackage
        val ruleTable =
            rulePackage.table(table)
                ?: throw lookupError("$shown: no such table; tables: ${listed(rulePackage.tables.map { it.id })}")
        val ruleColumn =
            ruleTable.columns.firstOrNull { it.id == column }
                ?: throw lookupError(
                    "$shown: no column '${PartRules.shown(column)}'; columns: " +
                        listed(ruleTable.columns.map { it.id }),
                )
        if (ruleColumn.unit.id != unit) {
            throw StandardsException(
                KStepStandardsCodes.UNIT,
                "$shown: the unit '${PartRules.shown(unit)}' is not the unit of column '${ruleColumn.id}', " +
                    "which is '${ruleColumn.unit.id}'; nothing is converted",
            )
        }
        val cells = keyCells(shown, ruleTable, row)
        val found = ruleTable.find(cells) ?: throw lookupError("$shown: no row with these key values")
        val key = LookupKey(packageId, table, cells, column)
        lookups[key]?.let { return it }
        if (lookups.size >= StandardLimits.MAX_LOOKUPS) {
            throw StandardsException(
                KStepStandardsCodes.LIMIT,
                "$shown: at most ${StandardLimits.MAX_LOOKUPS} different lookups per script",
            )
        }
        val project = checkNotNull(scope)
        val value =
            StandardValue(
                value = checkNotNull(found.value(column)).number,
                unit = ruleColumn.unit.id,
                packageId = rulePackage.id,
                edition = rulePackage.edition,
                packageSha256 = entry.sha256,
                table = ruleTable.id,
                row = Collections.unmodifiableMap(LinkedHashMap(ruleTable.keys.zip(cells).toMap())),
                column = ruleColumn.id,
                openPoints = java.util.List.copyOf(openPoints(rulePackage, project, entry.asOf)),
            )
        lookups[key] = value
        return value
    }

    /** The different values read, in the order of the first read. */
    fun values(): List<StandardValue> = lookups.values.toList()

    // The key cells in the order of the table; every key exactly once and no other name.
    private fun keyCells(
        shown: String,
        table: RuleTable,
        row: List<Pair<String, String>>,
    ): List<String> {
        val names = row.map { it.first }
        val complete = names.size == table.keys.size && names.toSet() == table.keys.toSet()
        if (row.isEmpty() || !complete) {
            throw lookupError("$shown: give every key of the table exactly once; keys: ${listed(table.keys)}")
        }
        val byName = row.toMap()
        return table.keys.map { byName.getValue(it) }
    }

    private fun listed(ids: List<String>): String =
        ids.take(StandardLimits.MAX_LISTED).joinToString(", ") { PartRules.shown(it) } +
            if (ids.size > StandardLimits.MAX_LISTED) ", ..." else ""

    private fun lookupError(message: String) = StandardsException(KStepStandardsCodes.LOOKUP, message)

    /** One result per loaded package, in declaration order. */
    fun results(): List<RuleResult> {
        val project = scope ?: return emptyList()
        return entries.mapIndexed { index, entry -> packageResult(index + 1, entry.rulePackage, project, entry.asOf) }
    }
}

/**
 * The result of one loaded package; pure and testable without files. It is never `satisfied`: the package is only
 * loaded. [asOf] is the day of the run, `null` if there is none (export, preview, library).
 */
internal fun packageResult(
    number: Int,
    rulePackage: RulePackage,
    scope: RulePackageScope,
    asOf: LocalDate?,
): RuleResult {
    val deviations = openPoints(rulePackage, scope, asOf)
    return RuleResult(
        rule = "kstep#rulePackage/$number",
        domain = "model",
        subject = Subject("rulePackage", "${rulePackage.id}@${rulePackage.edition}"),
        status = if (deviations.isEmpty()) RuleStatus.NOT_APPLICABLE else RuleStatus.NOT_CHECKED,
        reason =
            ReportText.clean(
                if (deviations.isEmpty()) {
                    "the rule package was only loaded; it holds tables only, no rule from it was checked"
                } else {
                    deviations.joinToString("; ")
                },
            ),
    )
}

/** Why [rulePackage] does not fit the project or could not be judged; empty if it fits and the day was checked. */
internal fun openPoints(
    rulePackage: RulePackage,
    scope: RulePackageScope,
    asOf: LocalDate?,
): List<String> =
    buildList {
        if (!scope.coversJurisdiction(rulePackage)) {
            add("the package does not cover the jurisdiction ${scope.jurisdiction}")
        }
        if (!scope.coversSector(rulePackage)) add("the package does not cover the sector ${scope.sector}")
        if (asOf == null) add("there is no day to judge on, so its validity was not checked")
    }
