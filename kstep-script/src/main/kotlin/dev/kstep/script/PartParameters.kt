package dev.kstep.script

import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KProperty

/** The type of a part parameter. Experimental until 1.0. */
enum class ParamType { DOUBLE, INT }

/**
 * One parameter a `part` block declared with `by param(...)` in the run that produced the model (ADR-0192): the value
 * the run used, its default, its range and whether a host override supplied the value. [unit] is a label only (empty for
 * [ParamType.INT]); nothing is converted. Experimental until 1.0.
 */
data class ParamInfo(
    val partId: String,
    val name: String,
    val type: ParamType,
    val value: Number,
    val default: Number,
    val min: Number?,
    val max: Number?,
    val unit: String,
    val overridden: Boolean,
    /** The standard value this parameter is bound to by `param(standard(...))` (ADR-0203), or `null`. */
    val standard: StandardValue? = null,
) {
    /** The override key, `"<partId>.<name>"`. */
    val key: String get() = "$partId.$name"

    /** `true` if the parameter is bound to a standard value and the run used another one. Exact comparison. */
    val deviates: Boolean get() = standard != null && value.toDouble() != standard.value

    /**
     * Like the generated one, but without [value], [default], [min] and [max] for a value of a values file
     * (ADR-0205, ADR-0210): a limit bound to the value would be the value.
     */
    override fun toString(): String {
        val numbers =
            if (standard?.withheld == true) "withheld" else "value=$value, default=$default, min=$min, max=$max"
        return "ParamInfo(partId=$partId, name=$name, type=$type, $numbers, unit=$unit, " +
            "overridden=$overridden, standard=${standard?.source()})"
    }
}

/**
 * The delegate provider behind `val width by param(80.0)`: the property name becomes the parameter name. The value is
 * resolved once, when the property is declared. Experimental until 1.0.
 */
class ParamProvider<T : Number> internal constructor(
    private val declare: (String) -> T,
) {
    operator fun provideDelegate(
        thisRef: Any?,
        property: KProperty<*>,
    ): ReadOnlyProperty<Any?, T> {
        val value = declare(property.name)
        return ReadOnlyProperty { _, _ -> value }
    }
}

/** Limits and host-side checks of parameter overrides (ADR-0192). Override values are the only untrusted input. */
internal object ParamRules {
    const val MAX_PARAMS_PER_PART = 64
    const val MAX_PARTS_WITH_PARAMS = 8
    const val MAX_OVERRIDES = MAX_PARAMS_PER_PART * MAX_PARTS_WITH_PARAMS
    private const val MAX_PARAM_NAME = 64
    const val MAX_KEY = PartRules.MAX_PART_ID + 1 + MAX_PARAM_NAME
    const val MAX_UNIT = 16
    private const val MAX_LISTED = 8

    /** Linear: one character class followed by one bounded repetition. */
    val NAME = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")

    /**
     * Checks the overrides before anything is compiled, in this order: count, key length, key form, finite value. The
     * reported key is the first offending one in sorted order. `null` if all pass.
     */
    fun checkOverrides(values: Map<String, Double>): PartException? {
        if (values.size > MAX_OVERRIDES) {
            return PartException(
                KStepPartCodes.PARAMETER_LIMIT,
                "at most $MAX_OVERRIDES parameter overrides are allowed, got ${values.size}",
            )
        }
        val tooLong = values.keys.filter { it.length > MAX_KEY }.minOrNull()
        if (tooLong != null) {
            return keyError(
                KStepPartCodes.PARAMETER_LIMIT,
                tooLong,
                "a parameter key has at most $MAX_KEY characters",
            )
        }
        val malformed = values.keys.filterNot(::isKey).minOrNull()
        if (malformed != null) {
            return keyError(KStepPartCodes.PARAMETER_KEY, malformed, "expected the form <partId>.<name>")
        }
        val notFinite = values.filterValues { !it.isFinite() }.keys.minOrNull()
        if (notFinite != null) {
            return keyError(KStepPartCodes.PARAMETER_TYPE, notFinite, "the value must be a finite number")
        }
        return null
    }

    /**
     * Fail closed: an override counts as used only if the finished model lists a parameter with its key that took the
     * override. That covers branches not reached, parts whose failure the script caught and discarded `stepFile` blocks.
     */
    fun checkUsed(
        values: Map<String, Double>,
        declared: List<ParamInfo>,
    ): PartException? {
        if (values.isEmpty()) return null
        val used = declared.filter { it.overridden }.mapTo(HashSet()) { it.key }
        val unknown = values.keys.filterNot { it in used }.minOrNull() ?: return null
        val names = declared.map { it.key }.distinct()
        val listed =
            if (names.isEmpty()) {
                "none"
            } else {
                names.take(MAX_LISTED).joinToString(", ") { PartRules.shown(it) } +
                    if (names.size > MAX_LISTED) ", ..." else ""
            }
        return keyError(
            KStepPartCodes.UNKNOWN_PARAMETER,
            unknown,
            "the run did not use this override; declared parameters: $listed",
        )
    }

    // Split at the last dot: a part id may contain dots, a parameter name cannot.
    private fun isKey(key: String): Boolean {
        val dot = key.lastIndexOf('.')
        if (dot <= 0 || dot > PartRules.MAX_PART_ID) return false
        if (key.substring(0, dot).any { it.isISOControl() }) return false
        return NAME.matches(key.substring(dot + 1))
    }

    private fun keyError(
        code: String,
        key: String,
        problem: String,
    ): PartException {
        val shownKey = PartRules.shown(key, max = MAX_KEY)
        return PartException(code, "parameter '${PartRules.shown(key)}': $problem", shownKey)
    }
}
