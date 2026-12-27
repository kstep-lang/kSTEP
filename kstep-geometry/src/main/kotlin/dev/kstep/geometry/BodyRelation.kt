package dev.kstep.geometry

/**
 * How two bodies stand to each other, see [OcctKernel.bodyRelation] (ADR-0216). Experimental until 1.0.
 */
sealed interface BodyRelation {
    /** The bodies keep [distanceMm] (more than [OcctKernel.CONTACT_TOLERANCE_MM]). */
    data class Separate(
        val distanceMm: Double,
    ) : BodyRelation

    /** The bodies touch: distance and mean thickness of an intersection are within the tolerance. */
    data object Contact : BodyRelation

    /**
     * The bodies penetrate each other. [volumeMm3] is `null` when the intersection is certain but its volume was not
     * completely determined.
     */
    data class Overlap(
        val volumeMm3: Double?,
    ) : BodyRelation

    /** Nothing is known about this pair. */
    data class Undetermined(
        val reason: UndeterminedReason,
    ) : BodyRelation
}

/** Why a relation is [BodyRelation.Undetermined]; [id] is the stable text of reports. */
enum class UndeterminedReason(
    val id: String,
) {
    INTERSECTION_FAILED("intersection_failed"),
    DISTANCE_FAILED("distance_failed"),
    CONTRADICTION("contradiction"),
    TOO_MANY_FACES("too_many_faces"),
    TOO_MANY_SOLIDS("too_many_solids"),
    NO_SOLID("no_solid"),
    LOOSE_GEOMETRY("loose_geometry"),
    GEOMETRY_ERROR("geometry_error"),
}

private const val VALUES = 4
private const val SEPARATE = 0.0
private const val CONTACT = 1.0
private const val OVERLAP = 2.0
private const val UNDETERMINED = 3.0

/** Decodes `[state, volume, distance, reason]` of the native bridge; anything unexpected is an error. */
internal fun decodeBodyRelation(raw: DoubleArray): BodyRelation {
    check(raw.size == VALUES) { "a body relation has $VALUES values, got ${raw.size}" }
    val (state, volume, distance, reason) = raw
    return when (state) {
        SEPARATE -> BodyRelation.Separate(number(distance, "distance"))
        CONTACT -> {
            number(distance, "distance")
            BodyRelation.Contact
        }
        OVERLAP -> BodyRelation.Overlap(if (volume.isNaN()) null else number(volume, "volume"))
        UNDETERMINED -> {
            val index = reason.toInt()
            check(reason == index.toDouble() && index in 1..UndeterminedReason.entries.size) {
                "unknown reason of a body relation: $reason"
            }
            BodyRelation.Undetermined(UndeterminedReason.entries[index - 1])
        }
        else -> error("unknown state of a body relation: $state")
    }
}

private fun number(
    value: Double,
    name: String,
): Double {
    check(value.isFinite() && value >= 0.0) { "the $name of a body relation is $value" }
    return value
}

private operator fun DoubleArray.component4(): Double = this[3]
