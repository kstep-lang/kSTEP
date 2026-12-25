package dev.kstep.script

import dev.kstep.generated.ap242v1.ProductContext
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionContext
import dev.kstep.geometry.OcctShape

/**
 * Marks the part scopes of the script DSL. It does **not** block access to the outer `stepFile` builder, which carries
 * no marker: `root(...)`, `shape(...)` or `part(...)` stay reachable inside a `part` block. Experimental until 1.0.
 */
@DslMarker
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class KStepDsl

/** Error codes of the `part { }` blocks (ADR-0191). `KSTEP-P-001` to `KSTEP-P-009` are reserved. */
object KStepPartCodes {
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
}

/** A structured failure of a `part` block; [code] is one of [KStepPartCodes]. Experimental until 1.0. */
class PartException(
    val code: String,
    message: String,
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

/** How a `feature(...)` block ended. Experimental until 1.0. */
sealed interface FeatureOutcome {
    data object Ok : FeatureOutcome

    /** The block threw; [message] is shortened to 512 characters. */
    data class Failed(
        val message: String,
    ) : FeatureOutcome
}

/**
 * What `part(...)` returns: the generated [productDefinition], its [shape] and the feature [history]. Deliberately not a
 * `data class`, so fields can be added later. Experimental until 1.0.
 */
class PartHandle internal constructor(
    val productDefinition: ProductDefinition,
    val shape: OcctShape,
    val history: List<FeatureRecord>,
)

/**
 * Receiver of a `part(...)` block. [feature] only labels and records a step (it is neither a geometry `Feature` nor
 * cached); [result] names the one shape of the part. Experimental until 1.0.
 */
@KStepDsl
class PartScope internal constructor(
    private val partId: String,
) {
    private var closed = false
    private var startedFeatures = 0
    private val featureNames = HashSet<String>()
    private val records = mutableListOf<FeatureRecord>()
    internal var shape: OcctShape? = null
        private set
    internal var shapeName = ""
        private set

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
    private const val MAX_SHOWN = 64

    /** A script-given value as it may appear in a message: at most 64 characters, printable ASCII only. */
    fun shown(value: String): String = value.take(MAX_SHOWN).map { if (it in ' '..'~') it else '?' }.joinToString("")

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
