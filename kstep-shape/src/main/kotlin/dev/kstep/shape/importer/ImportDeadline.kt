package dev.kstep.shape.importer

import java.time.Duration

/**
 * A cooperative per-call deadline (ADR-0120). Checked at points the Kotlin code controls; a native call in progress is
 * not interrupted. Per call, immutable apart from the injected clock: no global state.
 */
internal class ImportDeadline private constructor(
    private val endNanos: Long,
    private val timeoutMillis: Long,
    private val clock: () -> Long,
) {
    /** @throws StepImporter.LimitExceeded once the deadline has passed. */
    fun check() {
        if (expired()) throw StepImporter.LimitExceeded(message())
    }

    // Overflow-safe: compare the difference, not the absolute values.
    fun expired(): Boolean = clock() - endNanos >= 0

    fun message(): String = "import did not finish within $timeoutMillis ms (time limit set by the caller)"

    companion object {
        /** Starts a deadline of [timeout] on [clock] (nanoseconds), or `null` when there is no timeout. */
        fun startOrNull(
            timeout: Duration?,
            clock: () -> Long = System::nanoTime,
        ): ImportDeadline? {
            if (timeout == null) return null
            val nanos =
                try {
                    timeout.toNanos()
                } catch (e: ArithmeticException) {
                    Long.MAX_VALUE / 4
                }
            val millis =
                try {
                    timeout.toMillis()
                } catch (e: ArithmeticException) {
                    Long.MAX_VALUE
                }
            // Saturate so that start + nanos cannot wrap past the comparison range.
            val bounded = nanos.coerceAtMost(Long.MAX_VALUE / 4)
            return ImportDeadline(clock() + bounded, millis.coerceAtLeast(1), clock)
        }
    }
}
