package dev.kstep.script

import dev.kstep.rules.pack.CellStatus
import dev.kstep.rules.pack.FilledSkeleton
import dev.kstep.rules.pack.LoadedRuleFile
import dev.kstep.rules.pack.LoadedRulePackage
import dev.kstep.rules.pack.LoadedRuleSkeleton
import dev.kstep.rules.pack.RevealsWithheldValue
import dev.kstep.rules.pack.RuleColumn
import dev.kstep.rules.pack.RulePackage
import dev.kstep.rules.pack.RulePackageException
import dev.kstep.rules.pack.RulePackageHeader
import dev.kstep.rules.pack.RulePackageLoader
import dev.kstep.rules.pack.RulePackageScope
import dev.kstep.rules.pack.RulePackageValidity
import dev.kstep.rules.pack.RuleSkeleton
import dev.kstep.rules.pack.VerificationMethod
import dev.kstep.rules.pack.WithheldValue
import dev.kstep.rules.pack.fill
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

    /** `standard(...)` on a skeleton: no verified value for the cell (ADR-0205). */
    const val NOT_VERIFIED = "KSTEP-N-015"

    /** Two values files for the same skeleton and edition, or more than 16 (ADR-0205). */
    const val VALUE_FILES = "KSTEP-N-016"

    /** A warning, never an error: a values file lies in the project of the script (ADR-0205). */
    const val VALUES_IN_PROJECT = "KSTEP-N-017"
}

/** A structured failure of `standards(...)`, `use(...)` or `standard(...)`; [code] is a `KSTEP-N-...` code. */
class StandardsException internal constructor(
    val code: String,
    message: String,
    /** Set only for a cell that gave no value (ADR-0206); a script cannot set it. */
    internal val missing: MissingStandardValue?,
) : RuntimeException(message) {
    constructor(code: String, message: String) : this(code, message, null)
}

/** A cell that gave no value. Holds no number and no origin of a values file. */
internal class MissingStandardValue(
    val packageId: String,
    val edition: String,
    val table: String,
    val row: Map<String, String>,
    val column: String,
    val reason: String,
) {
    /** The reason comes first, so that a cut off text still says why. */
    fun text(): String = "$reason; cell: ${cellText(packageId, edition, table, row, column)}"
}

/** Marker on a [StandardsException] that ended a judging run: the results collected until then (ADR-0206). */
internal class PartialRuleResults(
    val results: List<RuleResult>,
) : RuntimeException(null, null, false, false)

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
     * Loads the rule package or skeleton [file] (relative to the script, rules of [inputFile]), which must have this
     * [id] and [edition]. Nothing is searched or chosen automatically. No rule of the file is checked. The values of a
     * skeleton only come from the values files the user gave to the run (ADR-0205).
     */
    fun use(
        id: String,
        edition: String,
        file: String,
    ) = registry.use(id, edition, file)
}

/** What one cell of a loaded package or skeleton gives (ADR-0205). */
internal sealed interface CellRead {
    /** A cell of a `rule-package/0`: the number is open. */
    class Open(
        val number: Double,
    ) : CellRead

    /** A verified cell of a values file: the number is withheld from every output. */
    class Verified(
        val value: WithheldValue,
        val method: VerificationMethod,
    ) : CellRead

    class Unusable(
        val reason: String,
    ) : CellRead
}

/** The shape of one table of a package or a skeleton. */
internal interface SourceTable {
    val id: String
    val keys: List<String>
    val columns: List<RuleColumn>

    fun hasRow(cells: List<String>): Boolean

    /** The cell of an existing row and column. */
    fun cell(
        row: List<String>,
        column: String,
    ): CellRead
}

/** What `use(...)` loaded. */
internal sealed interface StandardsSource {
    val header: RulePackageHeader
    val sha256: String
    val tableIds: List<String>

    fun table(id: String): SourceTable?
}

internal class PackageSource(
    val rulePackage: RulePackage,
    override val sha256: String,
) : StandardsSource {
    override val header: RulePackageHeader get() = rulePackage
    override val tableIds: List<String> get() = rulePackage.tables.map { it.id }

    override fun table(id: String): SourceTable? {
        val table = rulePackage.table(id) ?: return null
        return object : SourceTable {
            override val id = table.id
            override val keys = table.keys
            override val columns = table.columns

            override fun hasRow(cells: List<String>): Boolean = table.find(cells) != null

            override fun cell(
                row: List<String>,
                column: String,
            ): CellRead = CellRead.Open(checkNotNull(table.find(row)?.value(column)).number)
        }
    }
}

/** A skeleton, with the values of the run if the user gave a file for it. */
internal class SkeletonSource(
    val skeleton: RuleSkeleton,
    val filled: FilledSkeleton?,
    override val sha256: String,
) : StandardsSource {
    override val header: RulePackageHeader get() = skeleton
    override val tableIds: List<String> get() = skeleton.tables.map { it.id }

    /** All cells of the skeleton. */
    val cellCount: Long get() = skeleton.tables.sumOf { it.rows.size.toLong() * it.columns.size }

    val verifiedCount: Long get() = filled?.count(CellStatus.VERIFIED) ?: 0L

    override fun table(id: String): SourceTable? {
        val table = skeleton.table(id) ?: return null
        return object : SourceTable {
            override val id = table.id
            override val keys = table.keys
            override val columns = table.columns

            override fun hasRow(cells: List<String>): Boolean = table.hasRow(cells)

            override fun cell(
                row: List<String>,
                column: String,
            ): CellRead = read(table.id, row, column)
        }
    }

    // `fill` only checks that the files belong together; the status is refused here.
    private fun read(
        table: String,
        row: List<String>,
        column: String,
    ): CellRead {
        val values =
            filled?.values ?: return CellRead.Unusable(
                "no values file was given for this skeleton and edition; kstep verify, export and render take " +
                    "--standard-values, MCP and the desktop load none",
            )
        val cell = values.table(table)?.cell(row, column)
        val status = cell?.status ?: CellStatus.EMPTY
        if (!status.isVerified) {
            return CellRead.Unusable("the cell is '${status.id}'; only verified values are used")
        }
        return CellRead.Verified(
            checkNotNull(cell?.value),
            checkNotNull(cell?.verification).method,
        )
    }
}

/** The `standards` declaration of one script. */
internal class StandardsRegistry(
    private val onRejected: () -> Unit,
) {
    private class Entry(
        val source: StandardsSource,
        val asOf: LocalDate?,
        val recorder: InputRecorder,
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

    // Cells that gave no value, in the order of the first read (ADR-0206).
    private val missing = LinkedHashMap<LookupKey, MissingStandardValue>()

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
        val loaded: LoadedRuleFile =
            try {
                RulePackageLoader.loadForScript(recorder.baseReal, resolved.relative)
            } catch (e: RulePackageException) {
                // No cause: the loader message holds no path and no content, and nothing else is added.
                throw StandardsException(e.code, "$shown: ${e.message}")
            }
        val header = loaded.header
        if (header.id != id || header.edition != edition) {
            val what = if (header.id != id) "id" else "edition"
            throw StandardsException(
                KStepStandardsCodes.IDENTITY,
                "$shown: the file holds another $what than the one named",
            )
        }
        val asOf = recorder.asOf
        if (asOf != null) requireValid(header, asOf)
        val source = sourceOf(loaded, recorder, shown)
        val project = checkNotNull(scope)
        ids += id
        entries += Entry(source, asOf, recorder)
        // A skeleton without values was not used.
        val usable = source !is SkeletonSource || source.filled != null
        recorder.recordPackage(
            UsedRulePackage(
                resolved.relative,
                loaded.ref(),
                usable && asOf != null && project.coversJurisdiction(header) && project.coversSector(header),
            ),
        )
    }

    private fun sourceOf(
        loaded: LoadedRuleFile,
        recorder: InputRecorder,
        shown: String,
    ): StandardsSource =
        when (loaded) {
            is LoadedRulePackage -> PackageSource(loaded.rulePackage, loaded.sha256)
            is LoadedRuleSkeleton -> {
                val skeleton = loaded.skeleton
                val filled =
                    try {
                        recorder.standardValues.find(skeleton.id, skeleton.edition)?.let { skeleton.fill(it) }
                    } catch (e: RulePackageException) {
                        throw StandardsException(e.code, "$shown: ${e.message}")
                    }
                SkeletonSource(skeleton, filled, loaded.sha256)
            }
        }

    // Only validated fields of the package are quoted.
    private fun requireValid(
        rulePackage: RulePackageHeader,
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
            entries.firstOrNull { it.source.header.id == packageId }
                ?: throw lookupError(
                    "$shown: the package is not loaded; name it with standards { use(...) } before this call",
                )
        val source = entry.source
        val header = source.header
        val ruleTable =
            source.table(table)
                ?: throw lookupError("$shown: no such table; tables: ${listed(source.tableIds)}")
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
        if (!ruleTable.hasRow(cells)) throw lookupError("$shown: no row with these key values")
        val read = ruleTable.cell(cells, column)
        val key = LookupKey(packageId, table, cells, column)
        if (read is CellRead.Unusable) {
            val cell =
                MissingStandardValue(
                    packageId = header.id,
                    edition = header.edition,
                    table = ruleTable.id,
                    row = LinkedHashMap(ruleTable.keys.zip(cells).toMap()),
                    column = ruleColumn.id,
                    reason = read.reason,
                )
            remember(key, cell)
            throw StandardsException(KStepStandardsCodes.NOT_VERIFIED, "$shown: ${cell.text()}", cell)
        }
        lookups[key]?.let { return it }
        if (lookups.size >= StandardLimits.MAX_LOOKUPS) {
            throw StandardsException(
                KStepStandardsCodes.LIMIT,
                "$shown: at most ${StandardLimits.MAX_LOOKUPS} different lookups per script",
            )
        }
        val project = checkNotNull(scope)
        val open = openPoints(header, project, entry.asOf).toMutableList()
        val number: Double
        var method: VerificationMethod? = null
        when (read) {
            is CellRead.Open -> number = read.number
            is CellRead.Verified -> {
                // ADR-0210: the only place where a number of a values file leaves its wrapper.
                @OptIn(RevealsWithheldValue::class)
                val revealed = read.value.reveal()
                number = revealed
                method = read.method
                entry.recorder.recordWithheld(number)
                if (method == VerificationMethod.DOUBLE_ENTRY_SAME_PERSON) {
                    open += "the value was entered twice by the same person"
                }
            }
            is CellRead.Unusable -> error("refused above")
        }
        val value =
            StandardValue(
                value = number,
                unit = ruleColumn.unit.id,
                packageId = header.id,
                edition = header.edition,
                packageSha256 = source.sha256,
                table = ruleTable.id,
                row = Collections.unmodifiableMap(LinkedHashMap(ruleTable.keys.zip(cells).toMap())),
                column = ruleColumn.id,
                openPoints = java.util.List.copyOf(open),
                withheld = method != null,
                verification = method?.id,
            )
        lookups[key] = value
        return value
    }

    // Bounded like the lookups; beyond the limit the run is still marked as incomplete.
    private fun remember(
        key: LookupKey,
        cell: MissingStandardValue,
    ) {
        if (key in missing) return
        if (missing.size >= StandardLimits.MAX_LOOKUPS) onRejected() else missing[key] = cell
    }

    /** The different values read, in the order of the first read. */
    fun values(): List<StandardValue> = lookups.values.toList()

    /** The different cells that gave no value, in the order of the first read. */
    fun missingValues(): List<MissingStandardValue> = missing.values.toList()

    // The key cells in the order of the table; every key exactly once and no other name.
    private fun keyCells(
        shown: String,
        table: SourceTable,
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
        return entries.mapIndexed { index, entry ->
            when (val source = entry.source) {
                is PackageSource -> packageResult(index + 1, source.header, project, entry.asOf)
                is SkeletonSource -> skeletonResult(index + 1, source, project, entry.asOf)
            }
        }
    }
}

/**
 * The result of one loaded package; pure and testable without files. It is never `satisfied`: the package is only
 * loaded. [asOf] is the day of the run, `null` if there is none (export, preview, library).
 */
internal fun packageResult(
    number: Int,
    rulePackage: RulePackageHeader,
    scope: RulePackageScope,
    asOf: LocalDate?,
): RuleResult {
    val deviations = openPoints(rulePackage, scope, asOf)
    return loadedResult(
        number,
        rulePackage,
        notChecked = deviations.isNotEmpty(),
        reason =
            if (deviations.isEmpty()) {
                "the rule package was only loaded; it holds tables only, no rule from it was checked"
            } else {
                deviations.joinToString("; ")
            },
    )
}

/**
 * The result of one loaded skeleton (ADR-0205): `not_checked` without a values file, with rules named (none is
 * checked) or with an open point; else `not_applicable`. No hash and no origin of a values file.
 */
internal fun skeletonResult(
    number: Int,
    source: SkeletonSource,
    scope: RulePackageScope,
    asOf: LocalDate?,
): RuleResult {
    val points =
        buildList {
            addAll(openPoints(source.header, scope, asOf))
            if (source.filled == null) add("no values file was given")
            val rules = source.skeleton.rules.size
            if (rules == 1) add("1 rule named, it was not checked")
            if (rules > 1) add("$rules rules named, none was checked")
        }
    val always =
        listOf(
            "${source.verifiedCount} of ${source.cellCount} cells verified",
            "no hash of the values file is reported",
        )
    val lead =
        if (points.isEmpty()) listOf("the skeleton was only loaded, no rule was checked") else points
    return loadedResult(
        number,
        source.header,
        notChecked = points.isNotEmpty(),
        reason = (lead + always).joinToString("; "),
    )
}

private fun loadedResult(
    number: Int,
    header: RulePackageHeader,
    notChecked: Boolean,
    reason: String,
): RuleResult =
    RuleResult(
        rule = "kstep#rulePackage/$number",
        domain = "model",
        subject = Subject("rulePackage", "${header.id}@${header.edition}"),
        status = if (notChecked) RuleStatus.NOT_CHECKED else RuleStatus.NOT_APPLICABLE,
        reason = ReportText.clean(reason),
    )

/** Why [rulePackage] does not fit the project or could not be judged; empty if it fits and the day was checked. */
internal fun openPoints(
    rulePackage: RulePackageHeader,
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
