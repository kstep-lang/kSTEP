package dev.kstep.shape

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence

/**
 * A named effectivity of one assembly usage (ADR-0237). [id] is a name only: it is not interpreted, and no date, serial
 * number or lot is stated. Experimental until 1.0.
 */
class UsageEffectivity(
    val usage: NextAssemblyUsageOccurrence,
    val id: String,
) {
    companion object {
        /** Longest writable [id] (UTF-16 characters). */
        const val MAX_ID_CHARS = 64

        /** Different ids one usage may carry. */
        const val MAX_PER_USAGE = 64

        /** Ids of all usages together; the number the importer reads. */
        const val MAX_TOTAL = 30_000
    }
}
