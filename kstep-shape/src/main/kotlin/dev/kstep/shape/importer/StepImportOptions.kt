package dev.kstep.shape.importer

import dev.kstep.geometry.StepImportLimits
import java.time.Duration

/**
 * Opt-in limits for library callers of [StepImporter] (ADR-0120). Limits can only be tightened: the defaults are the
 * fixed limits of [StepImportLimits], and the native pre-transfer checks stay in force.
 *
 * There is deliberately no heap limit: the JVM cannot bound the heap per call and Kotlin cannot reach OCCT's native
 * memory. [maxBytes] and [maxEntities] bound the memory indirectly. The [timeout] is cooperative: it is checked in
 * the Kotlin parts of the import and before and after the native transfer, which itself cannot be interrupted.
 *
 * @property maxBytes maximum input size in bytes, `1..`[StepImportLimits.MAX_FILE_BYTES].
 * @property maxEntities maximum STEP entity instances, `1..`[StepImportLimits.MAX_ENTITIES].
 * @property timeout wall-clock budget of one import call, or `null` for none (the behaviour without options).
 * @throws IllegalArgumentException if a value is out of range (a programming error, not bad input).
 */
class StepImportOptions(
    val maxBytes: Long = StepImportLimits.MAX_FILE_BYTES,
    val maxEntities: Int = StepImportLimits.MAX_ENTITIES,
    val timeout: Duration? = null,
) {
    init {
        require(maxBytes in 1..StepImportLimits.MAX_FILE_BYTES) {
            "maxBytes must be in 1..${StepImportLimits.MAX_FILE_BYTES}, was $maxBytes"
        }
        require(maxEntities in 1..StepImportLimits.MAX_ENTITIES) {
            "maxEntities must be in 1..${StepImportLimits.MAX_ENTITIES}, was $maxEntities"
        }
        require(timeout == null || (!timeout.isNegative && !timeout.isZero)) {
            "timeout must be positive, was $timeout"
        }
    }

    override fun equals(other: Any?): Boolean =
        other is StepImportOptions &&
            maxBytes == other.maxBytes &&
            maxEntities == other.maxEntities &&
            timeout == other.timeout

    override fun hashCode(): Int = (maxBytes.hashCode() * 31 + maxEntities) * 31 + (timeout?.hashCode() ?: 0)

    override fun toString(): String =
        "StepImportOptions(maxBytes=$maxBytes, maxEntities=$maxEntities, timeout=$timeout)"

    companion object {
        /** The fixed limits, no deadline. */
        val DEFAULT: StepImportOptions = StepImportOptions()
    }
}
