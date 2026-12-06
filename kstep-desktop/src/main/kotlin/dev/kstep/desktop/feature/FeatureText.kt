package dev.kstep.desktop.feature

import java.math.BigDecimal
import java.math.RoundingMode

/** Pure text helpers of the Features panel. */
internal object FeatureText {
    const val MAX_PARAMETER_CHARS = 60
    const val MAX_MESSAGE_CHARS = 200

    /** At most four decimals, no trailing zeros, `-0` becomes `0`, locale independent. */
    fun number(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "?"
        val rounded = BigDecimal(value).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (rounded.signum() == 0) "0" else rounded.toPlainString()
    }

    fun numbers(vararg values: Double): String = values.joinToString(", ") { number(it) }

    /** Replaces control characters by spaces and caps the length with an ellipsis. */
    fun clean(
        text: String,
        max: Int = MAX_MESSAGE_CHARS,
    ): String {
        val sb = StringBuilder()
        for (ch in text) sb.append(if (ch.isISOControl()) ' ' else ch)
        return end(sb.toString().trim(), max)
    }

    /** Cuts at the end with "…" when longer than [max]. */
    fun end(
        text: String,
        max: Int,
    ): String = if (text.length <= max) text else text.take(max - 1).trimEnd() + "…"

    /** Cuts in the middle with "…" when longer than [max] (file names in the header). */
    fun middle(
        text: String,
        max: Int,
    ): String {
        if (text.length <= max || max < 3) return if (text.length <= max) text else text.take(max)
        val keep = max - 1
        val head = (keep + 1) / 2
        val tail = keep - head
        return text.take(head) + "…" + text.takeLast(tail)
    }

    /** ` ← #2, #4` for 0-based [references], empty when there are none. */
    fun referenceSuffix(references: List<Int>): String =
        if (references.isEmpty()) "" else " ← " + references.joinToString(", ") { "#${it + 1}" }
}
