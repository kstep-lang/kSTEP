package dev.kstep.shape

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import java.time.LocalDate

/** What an effectivity is limited to (ADR-0237). Experimental until 1.0. */
sealed interface EffectivityRange {
    /** At least one date. Never taken from the system clock. */
    data class Dates(
        val from: LocalDate?,
        val until: LocalDate?,
    ) : EffectivityRange

    /** Serial number texts, not interpreted; [to] is optional. */
    data class SerialNumbers(
        val from: String,
        val to: String?,
    ) : EffectivityRange

    /** A lot and its size, a count. */
    data class Lot(
        val lotId: String,
        val size: Int,
    ) : EffectivityRange
}

/**
 * An effectivity of one assembly usage (ADR-0237). Without a [range] the [id] is a name only: it is not interpreted and
 * no date, serial number or lot is stated. With a [range] the file states that restriction; kSTEP does not evaluate it
 * (no selection, no comparison with a date or a serial number of a unit). Experimental until 1.0.
 */
class UsageEffectivity(
    val usage: NextAssemblyUsageOccurrence,
    val id: String,
    val range: EffectivityRange? = null,
) {
    companion object {
        /** Longest writable [id], serial number and lot id (UTF-16 characters). */
        const val MAX_ID_CHARS = 64

        /** Different ids one usage may carry. */
        const val MAX_PER_USAGE = 64

        /** Ids of all usages together; the number the importer reads. */
        const val MAX_TOTAL = 30_000

        /** Largest writable lot size. */
        const val MAX_LOT_SIZE = 1_000_000_000

        /** First writable year of a date; the schema requires a year above 1581. */
        const val MIN_YEAR = 1582

        /** Last writable year of a date. */
        const val MAX_YEAR = 9999

        /**
         * `true` only when both serial numbers are plain ASCII digits and [from] is the larger number. Other texts are
         * not interpreted. Linear in the length, no number is converted.
         */
        fun isDescendingSerialRange(
            from: String,
            to: String,
        ): Boolean {
            if (!isDigits(from) || !isDigits(to)) return false
            val a = from.trimStart('0')
            val b = to.trimStart('0')
            return if (a.length != b.length) a.length > b.length else a > b
        }

        private fun isDigits(text: String): Boolean = text.isNotEmpty() && text.all { it in '0'..'9' }
    }
}
