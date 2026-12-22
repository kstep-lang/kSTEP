package dev.kstep.geometry.drawing

/**
 * A drawing scale from the ISO 5455 recommended series (ADR-0170 D4): `1:1`, reductions `1:X` and enlargements `X:1`.
 * Only the standard series can be constructed, via [parse].
 */
class DrawingScale private constructor(
    val numerator: Int,
    val denominator: Int,
) {
    /** Sheet millimetres per model millimetre; exactly 1.0 for 1:1. */
    val factor: Double get() = numerator.toDouble() / denominator

    override fun toString(): String = "$numerator:$denominator"

    override fun equals(other: Any?): Boolean =
        other is DrawingScale && other.numerator == numerator && other.denominator == denominator

    override fun hashCode(): Int = 31 * numerator + denominator

    companion object {
        val ONE: DrawingScale = DrawingScale(1, 1)

        /** The ISO 5455 series, largest factor first (50:1 down to 1:10000). */
        val STANDARD: List<DrawingScale> =
            listOf(50, 20, 10, 5, 2).map { DrawingScale(it, 1) } +
                ONE +
                listOf(2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000).map { DrawingScale(1, it) }

        private val SHAPE = Regex("^[1-9][0-9]{0,4}:[1-9][0-9]{0,4}$")

        /** Strict: only `N:M` with plain ASCII digits and only if the pair is in [STANDARD]; otherwise `null`. */
        fun parse(text: String): DrawingScale? {
            if (text.length > 11 || !SHAPE.matches(text)) return null
            val i = text.indexOf(':')
            val n = text.substring(0, i).toInt()
            val d = text.substring(i + 1).toInt()
            return STANDARD.firstOrNull { it.numerator == n && it.denominator == d }
        }

        fun standardIds(): List<String> = STANDARD.map { it.toString() }
    }
}

/** The scale request: pick the largest standard scale that fits the sheet, or a fixed one. */
sealed interface ScaleChoice {
    data object Auto : ScaleChoice {
        override fun toString(): String = "auto"
    }

    data class Fixed(
        val scale: DrawingScale,
    ) : ScaleChoice {
        override fun toString(): String = scale.toString()
    }

    companion object {
        /** `auto` (case-insensitive) or a standard ratio; anything else is `null`. */
        fun parse(text: String): ScaleChoice? =
            if (text.equals("auto", ignoreCase = true)) Auto else DrawingScale.parse(text)?.let { Fixed(it) }

        fun ids(): List<String> = listOf("auto") + DrawingScale.standardIds()
    }
}
