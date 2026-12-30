package dev.kstep.script

import dev.kstep.generated.ap242v1.ProductContext
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionContext
import dev.kstep.geometry.OcctShape
import dev.kstep.shape.ChangeRequest
import dev.kstep.shape.ChangeRequester
import dev.kstep.shape.EarlierRevision
import dev.kstep.shape.EffectivityRange
import dev.kstep.shape.RevisionApprover
import dev.kstep.shape.RevisionStatus
import dev.kstep.shape.UsageEffectivity
import java.time.DateTimeException
import java.time.LocalDate

/**
 * Marks the part scopes of the script DSL. It does **not** block access to the outer `stepFile` builder, which carries
 * no marker: `root(...)`, `shape(...)` or `part(...)` stay reachable inside a `part` block. Experimental until 1.0.
 */
@DslMarker
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class KStepDsl

/**
 * Error codes of the `part { }` blocks (ADR-0191), their parameters (ADR-0192), their material (ADR-0194), their
 * purchase data (ADR-0213) and their revision (ADR-0232), of the revision of assemblies (ADR-0234) and of revision
 * sequences (ADR-0236).
 * `KSTEP-P-008` and `KSTEP-P-009` are reserved.
 */
object KStepPartCodes {
    /** An override was not used by the run: no parameter with that key took it. */
    const val UNKNOWN_PARAMETER = "KSTEP-P-001"

    /** An override value is NaN or infinite, or has a fraction or overflows for an `Int` parameter. */
    const val PARAMETER_TYPE = "KSTEP-P-002"

    /** An override is outside the range of the parameter. */
    const val PARAMETER_RANGE = "KSTEP-P-003"

    /** More than 64 parameters in one part, 8 parts with parameters, 512 overrides or a key longer than 265 characters. */
    const val PARAMETER_LIMIT = "KSTEP-P-004"

    /** A parameter name is declared twice in one part. */
    const val DUPLICATE_PARAMETER = "KSTEP-P-005"

    /** An override key does not have the form `<partId>.<name>`. */
    const val PARAMETER_KEY = "KSTEP-P-006"

    /** A bad declaration: name, non-finite default or bound, empty range, default outside it or an invalid unit. */
    const val PARAMETER_DECLARATION = "KSTEP-P-007"

    /** A part id, part name or feature name is blank, has control characters or is too long. */
    const val INVALID_TEXT = "KSTEP-P-010"

    /** The part number is already used by another part or by a raw product definition. */
    const val DUPLICATE_PART = "KSTEP-P-011"

    /** `part(...)` called inside a `part` block. */
    const val NESTED_PART = "KSTEP-P-012"

    /** The block ended without `result(...)`. */
    const val MISSING_RESULT = "KSTEP-P-013"

    /** `result(...)` called twice. */
    const val SECOND_RESULT = "KSTEP-P-014"

    /** A second, different shape for the product definition created by `part`. */
    const val SECOND_SHAPE = "KSTEP-P-015"

    /** A [PartScope] was used after its block had ended. */
    const val SCOPE_CLOSED = "KSTEP-P-016"

    /** A feature name is used twice in one part. */
    const val DUPLICATE_FEATURE = "KSTEP-P-017"

    /** More than 256 features in one part. */
    const val TOO_MANY_FEATURES = "KSTEP-P-018"

    /** A material name or density that is not acceptable (ADR-0194). */
    const val INVALID_MATERIAL = "KSTEP-P-019"

    /** `material(...)` called twice. */
    const val SECOND_MATERIAL = "KSTEP-P-020"

    /** A designation, supplier or order number of a bought part that is not acceptable (ADR-0213). */
    const val INVALID_PURCHASE = "KSTEP-P-021"

    /** `purchased(...)` called twice. */
    const val SECOND_PURCHASE = "KSTEP-P-022"

    /** A revision id or description that is not acceptable (ADR-0232). */
    const val INVALID_REVISION = "KSTEP-P-023"

    /** `revision(...)` called twice. */
    const val SECOND_REVISION = "KSTEP-P-024"

    /**
     * A product definition that [KStepModelBuilder.revision] cannot be declared for (ADR-0234): it belongs to a
     * `part(...)` block, it is not part of the registered product structure, or its formation is shared by two
     * definitions.
     */
    const val REVISION_TARGET = "KSTEP-P-025"

    /**
     * An approver or approval date that is not acceptable (ADR-0235): without a status, a bad text, neither last nor
     * first name, or no real `yyyy-MM-dd` date. The message never repeats a value.
     */
    const val INVALID_APPROVAL = "KSTEP-P-026"

    /**
     * A revision sequence that is not acceptable (ADR-0236): earlier revisions without `revision(...)`, a repeated or
     * unknown id, a cycle, a revision without a stated place in the sequence or more than 64 earlier revisions.
     */
    const val INVALID_SEQUENCE = "KSTEP-P-027"

    /**
     * An effectivity of an assembly usage that is not acceptable (ADR-0237): a blank, too long or unprintable id, serial
     * number or lot, a date range or lot size that is not valid, a repeated id, too many ids or a usage that is not
     * registered with `root(...)`.
     */
    const val INVALID_EFFECTIVITY = "KSTEP-P-028"

    /**
     * A product concept or configuration item that is not acceptable (ADR-0238): a blank, too long or unprintable text,
     * a repeated id, no or repeated designs, an exceeded limit, a concept of another `stepFile` or without an item, or a
     * design that is not part of the registered product structure.
     */
    const val INVALID_CONFIGURATION = "KSTEP-P-029"

    /**
     * A change request or change order that is not acceptable (ADR-0239): a blank, too long or unprintable text, a
     * requester without a last or first name, a repeated id, no or repeated revisions or requests, an exceeded limit, a
     * request of another `stepFile` or a revision that is not part of the registered product structure. A message never
     * repeats a value of the requester.
     */
    const val INVALID_CHANGE = "KSTEP-P-030"
}

/**
 * A structured failure of a `part` block; [code] is one of [KStepPartCodes]. [parameter] is the sanitised parameter key
 * for the parameter codes, otherwise `null`. Experimental until 1.0.
 */
class PartException(
    val code: String,
    message: String,
    val parameter: String? = null,
) : RuntimeException(message)

/**
 * One entry of the protocol of a part: a `feature(...)` call, its 1-based start [index], its duration and how it ended.
 * Experimental until 1.0.
 */
data class FeatureRecord(
    val name: String,
    val index: Int,
    val millis: Long,
    val outcome: FeatureOutcome,
)

/** One finished part of the run and its feature protocol (ADR-0193). Experimental until 1.0. */
data class PartSummary(
    val id: String,
    val name: String,
    val features: List<FeatureRecord>,
    val material: Material? = null,
    val mass: PartMass = PartMass.NotSpecified(MassReason.NO_MATERIAL),
    /** `null` when the part is not marked as bought (ADR-0213). */
    val purchased: PurchaseInfo? = null,
    /** `null` when the part declares no revision (ADR-0232). */
    val revision: RevisionInfo? = null,
)

/** How a `feature(...)` block ended. Experimental until 1.0. */
sealed interface FeatureOutcome {
    data object Ok : FeatureOutcome

    /** The block threw; [message] is shortened to 512 characters. */
    data class Failed(
        val message: String,
    ) : FeatureOutcome
}

/**
 * What `part(...)` returns: the generated [productDefinition], its [shape], the feature [history], the declared
 * [parameters], the [material] and the [mass] (ADR-0194). Deliberately not a `data class`, so fields can be added later. Experimental until 1.0.
 */
class PartHandle internal constructor(
    val productDefinition: ProductDefinition,
    val shape: OcctShape,
    val history: List<FeatureRecord>,
    val parameters: List<ParamInfo>,
    val material: Material?,
    val mass: PartMass,
) {
    /** The mass in kg, or `null` when it is not specified (see [mass]). */
    val massKg: Double? get() = (mass as? PartMass.Computed)?.kg
}

/**
 * Receiver of a `part(...)` block. [feature] only labels and records a step (it is neither a geometry `Feature` nor
 * cached); [result] names the one shape of the part; [param] declares a value the host may override; [material] sets
 * what the part is made of; [purchased] marks the part as bought; [revision] names its revision and [earlierRevision]
 * the ones before it. Experimental until 1.0.
 */
@KStepDsl
class PartScope internal constructor(
    private val partId: String,
    private val overrides: Map<String, Double>,
    private val parametersAllowed: Boolean,
    private val requirements: RequirementRegistry,
) {
    /** The requirements of this block; evaluated by the builder after the block, when result and material are known. */
    internal val pendingRequirements = mutableListOf<PendingRequirement>()
    private val parameterNames = HashSet<String>()
    private val declared = mutableListOf<ParamInfo>()
    private var closed = false
    private var startedFeatures = 0
    private val featureNames = HashSet<String>()
    private val records = mutableListOf<FeatureRecord>()
    internal var shape: OcctShape? = null
        private set
    internal var shapeName = ""
        private set
    internal var material: Material? = null
        private set
    internal var purchased: PurchaseInfo? = null
        private set
    internal var revision: RevisionInfo? = null
        private set
    private var replacedByRevision: String? = null
    private val earlierRevisions = LinkedHashMap<String, Pair<EarlierRevision, String?>>()

    /**
     * Runs [block] immediately and returns its result. An unnamed step is called `feature-<number>`. A failure is
     * recorded and rethrown unchanged; the script error then names the innermost feature.
     */
    fun <T> feature(
        name: String? = null,
        block: () -> T,
    ): T {
        requireOpen()
        if (name != null) PartRules.requireText("feature name", name, PartRules.MAX_FEATURE_NAME)
        if (startedFeatures >= PartRules.MAX_FEATURES) {
            throw PartException(
                KStepPartCodes.TOO_MANY_FEATURES,
                "part '${PartRules.shown(partId)}': at most ${PartRules.MAX_FEATURES} features per part",
            )
        }
        val index = startedFeatures + 1
        val effective = name ?: "feature-$index"
        if (!featureNames.add(effective)) {
            throw PartException(
                KStepPartCodes.DUPLICATE_FEATURE,
                "part '${PartRules.shown(partId)}': feature name '${PartRules.shown(effective)}' is already used",
            )
        }
        startedFeatures = index
        val start = System.nanoTime()
        try {
            val value = block()
            record(effective, index, start, FeatureOutcome.Ok)
            return value
        } catch (e: Exception) {
            val message = e.message ?: e::class.simpleName ?: "unknown error"
            record(effective, index, start, FeatureOutcome.Failed(message.take(PartRules.MAX_FAILURE_MESSAGE)))
            // The innermost feature attaches first and wins; the exception itself stays what it was.
            if (e.suppressed.none { it is FeatureContext }) e.addSuppressed(FeatureContext(effective))
            throw e
        }
    }

    /** Sets the one shape of the part; [name] becomes the shape name of the export. Must be called exactly once. */
    fun result(
        shape: OcctShape,
        name: String = "",
    ) {
        requireOpen()
        if (this.shape != null) {
            throw PartException(
                KStepPartCodes.SECOND_RESULT,
                "part '${PartRules.shown(partId)}': result(...) may be called only once",
            )
        }
        this.shape = shape
        shapeName = name
    }

    /**
     * Sets the material of the part, once. The density is in kg/m³ (steel is about 7850). Not written to STEP
     * (ADR-0194).
     */
    fun material(
        name: String,
        densityKgPerM3: Double,
    ) {
        requireOpen()
        if (material != null) {
            throw PartException(
                KStepPartCodes.SECOND_MATERIAL,
                "part '${PartRules.shown(partId)}': material(...) may be called only once",
            )
        }
        PartRules.requireMaterialName(name)
        PartRules.requireDensity(densityKgPerM3)
        material = Material(name, densityKgPerM3)
    }

    /**
     * Marks the part as bought, once (ADR-0213). The texts are what the script states; kSTEP neither completes nor
     * checks them and they are not written to STEP. They appear in the bill of materials. A bought part must not have
     * components of its own.
     */
    fun purchased(
        designation: String,
        supplier: String? = null,
        orderNumber: String? = null,
    ) {
        requireOpen()
        if (purchased != null) {
            throw PartException(
                KStepPartCodes.SECOND_PURCHASE,
                "part '${PartRules.shown(partId)}': purchased(...) may be called only once",
            )
        }
        PartRules.requirePurchaseText("designation", designation, PartRules.MAX_DESIGNATION)
        supplier?.let { PartRules.requirePurchaseText("supplier", it, PartRules.MAX_SUPPLIER) }
        orderNumber?.let { PartRules.requirePurchaseText("order number", it, PartRules.MAX_ORDER_NUMBER) }
        purchased = PurchaseInfo(designation, supplier, orderNumber)
    }

    /**
     * Names the revision of the part, once (ADR-0232): [id] becomes `product_definition_formation.id` instead of
     * `"<partId>-F"`, [description] its description. With [status] the STEP export also writes an approval of the
     * revision that states this status. [approver] and [approvalDate] (`yyyy-MM-dd`, ADR-0235) need a status and are
     * written with it. All of it is a statement of the script author, not a signature: kSTEP does not check who
     * approved or when, and takes neither the user name nor the system date. The texts are written to STEP unchanged
     * and are personal data. A function of your own named `revision` is hidden inside a `part` block.
     *
     * [replaces] names the earlier revision ([earlierRevision]) this one follows (ADR-0236).
     */
    fun revision(
        id: String,
        description: String? = null,
        status: RevisionStatus? = null,
        approver: RevisionApprover? = null,
        approvalDate: String? = null,
        replaces: String? = null,
    ) {
        requireOpen()
        if (revision != null) {
            throw PartException(
                KStepPartCodes.SECOND_REVISION,
                "part '${PartRules.shown(partId)}': revision(...) may be called only once",
            )
        }
        PartRules.requireRevisionText("id", id, PartRules.MAX_REVISION_ID)
        description?.let { PartRules.requireRevisionText("description", it, PartRules.MAX_REVISION_DESCRIPTION) }
        requireNoPlaceholder(id)
        val date = PartRules.requireApproval(status, approver, approvalDate)
        replaces?.let { PartRules.requireRevisionText("replaced id", it, PartRules.MAX_REVISION_ID) }
        revision = RevisionInfo(id, description, status, approver, date)
        replacedByRevision = replaces
    }

    /**
     * Names an earlier revision of the part (ADR-0236): [id] and [description] only, without definition or geometry.
     * [replaces] names the earlier revision it follows. Only [replaces] states the order; neither the ids nor the order
     * of the calls count. Every earlier revision needs a place in the one sequence that starts at `revision(...)`.
     * Experimental until 1.0.
     */
    fun earlierRevision(
        id: String,
        description: String? = null,
        replaces: String? = null,
    ) {
        requireOpen()
        PartRules.requireRevisionText("id", id, PartRules.MAX_REVISION_ID)
        description?.let { PartRules.requireRevisionText("description", it, PartRules.MAX_REVISION_DESCRIPTION) }
        replaces?.let { PartRules.requireRevisionText("replaced id", it, PartRules.MAX_REVISION_ID) }
        requireNoPlaceholder(id)
        if (id in earlierRevisions) throw sequenceError("revision '${PartRules.shown(id)}' is named twice")
        if (earlierRevisions.size >= PartRules.MAX_EARLIER_REVISIONS) {
            throw sequenceError("at most ${PartRules.MAX_EARLIER_REVISIONS} earlier revisions per part")
        }
        earlierRevisions[id] = EarlierRevision(id, description) to replaces
    }

    /**
     * The declared revision with its earlier revisions, newest first; called when the block has ended.
     *
     * @throws PartException `KSTEP-P-027`
     */
    internal fun resolveRevision(): RevisionInfo? {
        val current = revision
        if (current == null) {
            if (earlierRevisions.isEmpty()) return null
            throw sequenceError("earlierRevision(...) needs revision(...)")
        }
        if (current.id in earlierRevisions) {
            throw sequenceError("revision '${PartRules.shown(current.id)}' is named twice")
        }
        replacedByRevision?.let { requireKnownPredecessor(current.id, it, current.id) }
        for ((id, entry) in earlierRevisions) {
            val replaced = entry.second ?: continue
            requireKnownPredecessor(id, replaced, current.id)
            if (replaced == current.id) {
                throw sequenceError("the sequence has a cycle: nothing earlier can replace the current revision")
            }
        }
        val visited = hashSetOf(current.id)
        val ordered = ArrayList<EarlierRevision>(earlierRevisions.size)
        var next = replacedByRevision
        while (next != null) {
            if (!visited.add(next)) throw sequenceError("the sequence has a cycle at '${PartRules.shown(next)}'")
            val entry = earlierRevisions.getValue(next)
            ordered += entry.first
            next = entry.second
        }
        val unplaced = earlierRevisions.keys.firstOrNull { it !in visited }
        if (unplaced != null) {
            throw sequenceError("revision '${PartRules.shown(unplaced)}' has no stated place in the sequence")
        }
        return current.copy(earlier = ordered)
    }

    private fun requireKnownPredecessor(
        id: String,
        replaced: String,
        currentId: String,
    ) {
        if (replaced == id) throw sequenceError("revision '${PartRules.shown(id)}' cannot replace itself")
        if (replaced != currentId && replaced !in earlierRevisions) {
            throw sequenceError(
                "revision '${PartRules.shown(id)}' replaces the unknown revision '${PartRules.shown(replaced)}'",
            )
        }
    }

    // the importer reads "<partId>-F" as "no revision stated"
    private fun requireNoPlaceholder(id: String) {
        if (id == "$partId-F") {
            throw PartException(
                KStepPartCodes.INVALID_REVISION,
                "invalid revision id '${PartRules.shown(id)}': '<partId>-F' is reserved for a part without a revision",
            )
        }
    }

    private fun sequenceError(problem: String) =
        PartException(KStepPartCodes.INVALID_SEQUENCE, "part '${PartRules.shown(partId)}': $problem")

    /**
     * Declares a requirement on this part (ADR-0197). The block only declares conditions; they are evaluated after the
     * part block, so `result(...)` and `material(...)` may follow. A violated requirement does not end the script.
     * Experimental until 1.0.
     */
    fun requirement(
        id: String,
        text: String,
        source: String? = null,
        block: RequirementScope.() -> Unit,
    ) {
        try {
            requireOpen()
        } catch (e: PartException) {
            requirements.markRejected()
            throw e
        }
        pendingRequirements += requirements.declare(id, text, source, block)
    }

    /**
     * A `Double` parameter: `val width by param(80.0, range = 10.0..200.0)`. The property name is the parameter name.
     * A host override with the key `"<partId>.<name>"` replaces [default]. [unit] is a label only.
     */
    fun param(
        default: Double,
        range: ClosedFloatingPointRange<Double>? = null,
        unit: String = "mm",
    ): ParamProvider<Double> = ParamProvider { declareDouble(it, default, range, unit) }

    /**
     * A `Double` parameter whose default is a value of a rule package: `val d by param(standard(...))`. The unit is the
     * one of the value, and an override counts in the same unit. A run that uses another value is reported as a
     * deviation (ADR-0203). Experimental until 1.0.
     */
    fun param(
        default: StandardValue,
        range: ClosedFloatingPointRange<Double>? = null,
    ): ParamProvider<Double> =
        ParamProvider {
            try {
                declareDouble(it, default.value, range, default.unit, default)
            } catch (e: Throwable) {
                // Also when the script catches the error: a bound value is missing from the run (ADR-0203).
                requirements.markRejected()
                throw e
            }
        }

    /** An `Int` parameter: `val holes by param(8, range = 4..12)`. An override must be a whole number. */
    fun param(
        default: Int,
        range: IntRange? = null,
    ): ParamProvider<Int> = ParamProvider { declareInt(it, default, range) }

    /** The parameters of this block in declaration order. */
    internal fun parameters(): List<ParamInfo> = declared.toList()

    private fun declareDouble(
        name: String,
        default: Double,
        range: ClosedFloatingPointRange<Double>?,
        unit: String,
        standard: StandardValue? = null,
    ): Double {
        requireDeclarable(name)
        val min = range?.start
        val max = range?.endInclusive
        if (!default.isFinite()) throw declarationError(name, "the default must be a finite number")
        if (min != null && max != null) {
            if (!min.isFinite() || !max.isFinite()) throw declarationError(name, "the bounds must be finite numbers")
            if (min > max) throw declarationError(name, "the range $min..$max is empty")
            if (default < min || default > max) {
                val what = if (standard?.withheld == true) "the standard value" else "the default $default"
                throw declarationError(name, "$what is outside $min..$max")
            }
        }
        if (unit.length > ParamRules.MAX_UNIT || unit.any { it.isISOControl() }) {
            throw declarationError(
                name,
                "the unit must be at most ${ParamRules.MAX_UNIT} characters without control characters",
            )
        }
        val override = overrides[name]
        if (override != null) {
            if (!override.isFinite()) {
                throw parameterError(KStepPartCodes.PARAMETER_TYPE, name, "the value must be a finite number")
            }
            if (min != null && max != null && (override < min || override > max)) {
                throw parameterError(KStepPartCodes.PARAMETER_RANGE, name, "$override is outside $min..$max")
            }
        }
        val value = override ?: default
        register(name, ParamType.DOUBLE, value, default, min, max, unit, override != null, standard)
        return value
    }

    private fun declareInt(
        name: String,
        default: Int,
        range: IntRange?,
    ): Int {
        requireDeclarable(name)
        val min = range?.first
        val max = range?.last
        if (min != null && max != null) {
            if (min > max) throw declarationError(name, "the range $min..$max is empty")
            if (default < min || default > max) {
                throw declarationError(name, "the default $default is outside $min..$max")
            }
        }
        val override = overrides[name]?.let { wholeNumber(name, it) }
        if (override != null && min != null && max != null && (override < min || override > max)) {
            throw parameterError(KStepPartCodes.PARAMETER_RANGE, name, "$override is outside $min..$max")
        }
        val value = override ?: default
        register(name, ParamType.INT, value, default, min, max, "", override != null)
        return value
    }

    private fun wholeNumber(
        name: String,
        value: Double,
    ): Int {
        val fits = value >= Int.MIN_VALUE.toDouble() && value <= Int.MAX_VALUE.toDouble()
        if (!value.isFinite() || !fits || value != kotlin.math.floor(value)) {
            throw parameterError(KStepPartCodes.PARAMETER_TYPE, name, "$value is not an Int value")
        }
        return value.toInt()
    }

    private fun requireDeclarable(name: String) {
        requireOpen()
        if (!ParamRules.NAME.matches(name)) {
            throw declarationError(name, "a parameter name must match ${ParamRules.NAME.pattern}")
        }
        if (name in parameterNames) {
            throw parameterError(KStepPartCodes.DUPLICATE_PARAMETER, name, "the parameter is declared twice")
        }
        if (!parametersAllowed) {
            throw parameterError(
                KStepPartCodes.PARAMETER_LIMIT,
                name,
                "at most ${ParamRules.MAX_PARTS_WITH_PARAMS} parts may declare parameters",
            )
        }
        if (declared.size >= ParamRules.MAX_PARAMS_PER_PART) {
            throw parameterError(
                KStepPartCodes.PARAMETER_LIMIT,
                name,
                "at most ${ParamRules.MAX_PARAMS_PER_PART} parameters per part",
            )
        }
    }

    private fun register(
        name: String,
        type: ParamType,
        value: Number,
        default: Number,
        min: Number?,
        max: Number?,
        unit: String,
        overridden: Boolean,
        standard: StandardValue? = null,
    ) {
        parameterNames += name
        declared += ParamInfo(partId, name, type, value, default, min, max, unit, overridden, standard)
    }

    private fun declarationError(
        name: String,
        problem: String,
    ) = parameterError(KStepPartCodes.PARAMETER_DECLARATION, name, problem)

    private fun parameterError(
        code: String,
        name: String,
        problem: String,
    ): PartException {
        val key = "$partId.$name"
        return PartException(
            code,
            "parameter '${PartRules.shown(key)}': $problem",
            PartRules.shown(key, max = ParamRules.MAX_KEY),
        )
    }

    internal fun close() {
        closed = true
    }

    internal fun history(): List<FeatureRecord> = records.sortedBy { it.index }

    private fun record(
        name: String,
        index: Int,
        startNanos: Long,
        outcome: FeatureOutcome,
    ) {
        records += FeatureRecord(name, index, (System.nanoTime() - startNanos) / PartRules.NANOS_PER_MILLI, outcome)
    }

    private fun requireOpen() {
        if (closed) {
            throw PartException(
                KStepPartCodes.SCOPE_CLOSED,
                "part '${PartRules.shown(partId)}': the part scope was used after its block had ended",
            )
        }
    }
}

/** Suppressed marker: names the feature an exception came from without replacing the exception. */
internal class FeatureContext(
    val feature: String,
) : RuntimeException(null, null, false, false)

/** The two AP242 contexts all parts of one `stepFile` block share. */
internal class PartContexts(
    val product: ProductContext,
    val definition: ProductDefinitionContext,
)

internal object PartRules {
    const val MAX_PART_ID = 200
    const val MAX_PART_NAME = 256
    const val MAX_FEATURE_NAME = 128
    const val MAX_FEATURES = 256
    const val MAX_FAILURE_MESSAGE = 512
    const val NANOS_PER_MILLI = 1_000_000L
    const val MAX_MATERIAL_NAME = 128
    const val MIN_DENSITY = 1.0
    const val MAX_DENSITY = 25_000.0
    const val MAX_DESIGNATION = 256
    const val MAX_SUPPLIER = 128
    const val MAX_ORDER_NUMBER = 128
    const val MAX_REVISION_ID = 64
    const val MAX_REVISION_DESCRIPTION = 256
    const val MAX_EARLIER_REVISIONS = 64
    const val MAX_APPROVER_ID = 64

    /** Last name, first name and organization. */
    const val MAX_APPROVER_NAME = 128
    const val MAX_APPROVER_ROLE = 64
    private val DATE_PATTERN = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

    // Control, format (including bidi overrides), line and paragraph separators and lone surrogates.
    private val FORBIDDEN_IN_NAME =
        setOf(
            Character.CONTROL.toInt(),
            Character.FORMAT.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            Character.SURROGATE.toInt(),
        )
    private const val MAX_SHOWN = 64

    /** A script- or host-given value as it may appear in a message: at most [max] characters, printable ASCII only. */
    fun shown(
        value: String,
        max: Int = MAX_SHOWN,
    ): String = value.take(max).map { if (it in ' '..'~') it else '?' }.joinToString("")

    fun requireMaterialName(name: String) {
        val problem = nameProblem(name, MAX_MATERIAL_NAME) ?: return
        throw PartException(KStepPartCodes.INVALID_MATERIAL, "invalid material name '${shown(name)}': $problem")
    }

    fun requirePurchaseText(
        what: String,
        value: String,
        max: Int,
    ) {
        val problem = nameProblem(value, max) ?: return
        throw PartException(KStepPartCodes.INVALID_PURCHASE, "invalid purchase $what '${shown(value)}': $problem")
    }

    fun requireRevisionText(
        what: String,
        value: String,
        max: Int,
    ) {
        val problem = nameProblem(value, max) ?: return
        throw PartException(KStepPartCodes.INVALID_REVISION, "invalid revision $what '${shown(value)}': $problem")
    }

    /**
     * The date, or `null`. Never repeats a value in a message: it may be personal data (ADR-0235).
     *
     * @throws PartException `KSTEP-P-026`
     */
    fun requireApproval(
        status: RevisionStatus?,
        approver: RevisionApprover?,
        date: String?,
    ): LocalDate? {
        if (approver == null && date == null) return null
        if (status == null) throw invalidApproval("approver and approvalDate need a status")
        if (approver != null) {
            requireApproverText("person id", approver.personId, MAX_APPROVER_ID)
            approver.lastName?.let { requireApproverText("last name", it, MAX_APPROVER_NAME) }
            approver.firstName?.let { requireApproverText("first name", it, MAX_APPROVER_NAME) }
            if (approver.lastName == null && approver.firstName == null) {
                throw invalidApproval("invalid approver: a last name or a first name is required")
            }
            requireApproverText("organization", approver.organization, MAX_APPROVER_NAME)
            requireApproverText("role", approver.role, MAX_APPROVER_ROLE)
        }
        return date?.let { parseApprovalDate(it) }
    }

    private fun requireApproverText(
        what: String,
        value: String,
        max: Int,
    ) {
        val problem = nameProblem(value, max) ?: return
        throw invalidApproval("invalid approver $what: $problem")
    }

    private fun parseApprovalDate(text: String): LocalDate =
        parseDate(text)
            ?: throw invalidApproval("invalid approval date: must be a real date as yyyy-MM-dd, year 1582 to 9999")

    // ASCII digits only; no comparison with today, which would need the system clock
    private fun parseDate(text: String): LocalDate? {
        if (!DATE_PATTERN.matches(text)) return null
        val parsed =
            try {
                LocalDate.parse(text)
            } catch (e: DateTimeException) {
                return null
            }
        return parsed.takeIf { it.year >= UsageEffectivity.MIN_YEAR }
    }

    private fun invalidApproval(message: String) = PartException(KStepPartCodes.INVALID_APPROVAL, message)

    private fun nameProblem(
        value: String,
        max: Int,
    ): String? =
        when {
            value.isBlank() -> "must not be blank"
            value.length > max -> "must be at most $max characters"
            value.codePoints().anyMatch { Character.getType(it) in FORBIDDEN_IN_NAME } ->
                "must not contain control or format characters, line separators or lone surrogates"
            else -> null
        }

    fun requireChangeText(
        what: String,
        value: String,
        max: Int,
    ) {
        val problem = nameProblem(value, max) ?: return
        throw invalidChange("invalid $what '${shown(value)}': $problem")
    }

    /** Never repeats a value: it is personal data (ADR-0239). */
    fun requireRequester(requester: ChangeRequester) {
        fun check(
            what: String,
            value: String,
            max: Int,
        ) {
            val problem = nameProblem(value, max) ?: return
            throw invalidChange("invalid requester $what: $problem")
        }
        check("person id", requester.personId, ChangeRequest.MAX_PERSON_ID_CHARS)
        requester.lastName?.let { check("last name", it, ChangeRequest.MAX_NAME_CHARS) }
        requester.firstName?.let { check("first name", it, ChangeRequest.MAX_NAME_CHARS) }
        if (requester.lastName == null && requester.firstName == null) {
            throw invalidChange("invalid requester: a last name or a first name is required")
        }
        check("organization", requester.organization, ChangeRequest.MAX_NAME_CHARS)
    }

    fun invalidChange(message: String) = PartException(KStepPartCodes.INVALID_CHANGE, message)

    fun requireEffectivityId(id: String) {
        val problem = nameProblem(id, UsageEffectivity.MAX_ID_CHARS) ?: return
        throw invalidEffectivity("invalid effectivity id '${shown(id)}': $problem")
    }

    fun requireEffectivityDates(
        from: String?,
        until: String?,
    ): EffectivityRange.Dates {
        fun date(text: String): LocalDate =
            parseDate(text) ?: throw invalidEffectivity(
                "invalid effectivity date: must be a real date as yyyy-MM-dd, year 1582 to 9999",
            )
        if (from == null && until == null) throw invalidEffectivity("an effectivity needs a date: from, until or both")
        val start = from?.let { date(it) }
        val end = until?.let { date(it) }
        if (start != null && end != null && start.isAfter(end)) {
            throw invalidEffectivity("invalid effectivity dates: from is after until")
        }
        return EffectivityRange.Dates(start, end)
    }

    fun requireSerialNumbers(
        from: String,
        to: String?,
    ): EffectivityRange.SerialNumbers {
        for (number in listOfNotNull(from, to)) {
            val problem = nameProblem(number, UsageEffectivity.MAX_ID_CHARS) ?: continue
            throw invalidEffectivity("invalid effectivity serial number: $problem")
        }
        if (to != null && UsageEffectivity.isDescendingSerialRange(from, to)) {
            throw invalidEffectivity("invalid effectivity serial numbers: from is larger than to")
        }
        return EffectivityRange.SerialNumbers(from, to)
    }

    fun requireLot(
        lot: String,
        size: Int,
    ): EffectivityRange.Lot {
        val problem = nameProblem(lot, UsageEffectivity.MAX_ID_CHARS)
        if (problem != null) throw invalidEffectivity("invalid effectivity lot: $problem")
        if (size !in 1..UsageEffectivity.MAX_LOT_SIZE) {
            throw invalidEffectivity("invalid effectivity lot size: must be 1 to ${UsageEffectivity.MAX_LOT_SIZE}")
        }
        return EffectivityRange.Lot(lot, size)
    }

    fun invalidEffectivity(message: String) = PartException(KStepPartCodes.INVALID_EFFECTIVITY, message)

    fun requireConfigurationText(
        field: String,
        value: String,
        max: Int,
    ) {
        val problem = nameProblem(value, max) ?: return
        throw invalidConfiguration("invalid $field '${shown(value)}': $problem")
    }

    fun invalidConfiguration(message: String) = PartException(KStepPartCodes.INVALID_CONFIGURATION, message)

    fun requireDensity(densityKgPerM3: Double) {
        if (densityKgPerM3.isFinite() && densityKgPerM3 >= MIN_DENSITY && densityKgPerM3 <= MAX_DENSITY) return
        throw PartException(
            KStepPartCodes.INVALID_MATERIAL,
            "invalid material density $densityKgPerM3 kg/m3: must be between $MIN_DENSITY and $MAX_DENSITY kg/m3",
        )
    }

    fun requireText(
        what: String,
        value: String,
        max: Int,
    ) {
        val problem =
            when {
                value.isBlank() -> "must not be blank"
                value.length > max -> "must be at most $max characters"
                value.any { it.isISOControl() } -> "must not contain control characters"
                else -> return
            }
        throw PartException(KStepPartCodes.INVALID_TEXT, "invalid $what '${shown(value)}': $problem")
    }
}
