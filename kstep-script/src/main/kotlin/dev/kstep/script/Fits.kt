package dev.kstep.script

import java.math.BigDecimal

/**
 * The kind of a fit of a hole and a shaft (ADR-0214), from the minimum and maximum clearance alone; no standard is
 * involved. Experimental until 1.0.
 */
enum class FitKind {
    /** The minimum clearance is zero or positive. */
    CLEARANCE,

    /** The minimum clearance is negative and the maximum is positive. */
    TRANSITION,

    /** The maximum clearance is zero or negative. */
    INTERFERENCE,
}

/**
 * Limit deviations of one side of a fit in mm, as stated by the script (ADR-0214). The [symbol] is shown as written; it
 * is never interpreted and never checked against a standard. Created only by `deviations(...)`. Experimental until 1.0.
 */
class FitDeviations internal constructor(
    internal val symbol: String,
    internal val lower: Double,
    internal val upper: Double,
) {
    // Never shows the numbers: they may come from a values file (ADR-0205).
    override fun toString(): String = "FitDeviations($symbol)"
}

/** Consistency rules of a fit. The messages name the side, the symbol and the problem, never a number. */
internal object FitRules {
    const val MAX_SYMBOL_CHARS = 64

    fun symbolProblem(symbol: String): String? =
        when {
            symbol.length > MAX_SYMBOL_CHARS -> "the symbol must have at most $MAX_SYMBOL_CHARS characters"
            // One line, not blank, no control, format or unpaired surrogate characters.
            ReportText.line(symbol, MAX_SYMBOL_CHARS) != symbol ->
                "the symbol must be one line of visible text without control or format characters"
            else -> null
        }

    fun deviationProblem(
        lower: Double,
        upper: Double,
    ): String? =
        when {
            !lower.isFinite() || !upper.isFinite() -> "the deviations must be finite numbers"
            lower >= upper -> "the lower deviation must be below the upper one"
            else -> null
        }

    /** The first problem of the whole fit, or `null`. */
    fun problem(
        nominal: Double,
        hole: FitDeviations,
        shaft: FitDeviations,
    ): String? {
        if (!nominal.isFinite() || nominal <= 0.0) return "the nominal size must be a finite number above zero"
        return sideProblem("hole", nominal, hole) ?: sideProblem("shaft", nominal, shaft)
    }

    private fun sideProblem(
        side: String,
        nominal: Double,
        deviations: FitDeviations,
    ): String? {
        val problem =
            symbolProblem(deviations.symbol)
                ?: deviationProblem(deviations.lower, deviations.upper)
                // Catches a part of the mix-ups of micrometres and millimetres.
                ?: "a deviation is not smaller than the nominal size; deviations are in mm"
                    .takeIf { maxOf(kotlin.math.abs(deviations.lower), kotlin.math.abs(deviations.upper)) >= nominal }
                ?: return null
        return "$side '${PartRules.shown(deviations.symbol)}': $problem"
    }
}

/** Minimum and maximum clearance in mm; a negative value is interference. Decimal arithmetic, so 0 stays 0. */
internal class FitClearance(
    val min: BigDecimal,
    val max: BigDecimal,
) {
    val kind: FitKind
        get() =
            when {
                min.signum() >= 0 -> FitKind.CLEARANCE
                max.signum() <= 0 -> FitKind.INTERFERENCE
                else -> FitKind.TRANSITION
            }

    companion object {
        fun of(
            hole: FitDeviations,
            shaft: FitDeviations,
        ): FitClearance =
            FitClearance(
                min = BigDecimal.valueOf(hole.lower) - BigDecimal.valueOf(shaft.upper),
                max = BigDecimal.valueOf(hole.upper) - BigDecimal.valueOf(shaft.lower),
            )
    }
}
