package dev.kstep.geometry.feature

import dev.kstep.geometry.OcctShape

/**
 * The outcome of a successful [FeatureRebuilder.rebuild]: every [OcctShape] built along the way,
 * parallel-indexed to the [FeatureSequence.features] that produced them ([shapes]`[i]` is the
 * shape built from `features[i]`).
 *
 * [AutoCloseable]: closes ALL of [shapes], not just [final] -- an intermediate shape (e.g. the
 * un-filleted extrude result a later [FilletFeature] was built from) is just as real and
 * native-handle-owning as the final one, and leaking it would be exactly the kind of native
 * resource leak [dev.kstep.geometry.OcctShape]'s own KDoc warns against.
 */
class FeatureRebuildResult(
    val shapes: List<OcctShape>,
    /** The outcome of every face reference passed to `rebuild(sequence, finalFaces)`, in that order (ADR-0164 wave 6b). */
    val finalFaces: List<FinalFaceOutcome> = emptyList(),
) : AutoCloseable {
    /** The shape built from the last [Feature] in the sequence -- the rebuild's end result. */
    val final: OcctShape get() = shapes.last()

    override fun close() {
        shapes.forEach { it.close() }
    }
}

/**
 * What resolving one face reference against the FINAL shape of a rebuild came to. A refusal is stored, not thrown, so
 * the caller can first check that the rebuilt shape is the one it expected (ADR-0164 wave 6b).
 */
sealed interface FinalFaceOutcome {
    /** The reference named exactly one face: its index in the final shape's face list. */
    data class Resolved(
        val faceIndex: Int,
    ) : FinalFaceOutcome

    /** The reference was refused (unknown, merged, lost, ambiguous, no face history ...); [reason] is the original exception. */
    data class Refused(
        val reason: IllegalArgumentException,
    ) : FinalFaceOutcome
}

/** The face index of a [FinalFaceOutcome.Resolved]; rethrows the original exception of a [FinalFaceOutcome.Refused]. */
fun FinalFaceOutcome.faceIndexOrThrow(): Int =
    when (this) {
        is FinalFaceOutcome.Resolved -> faceIndex
        is FinalFaceOutcome.Refused -> throw reason
    }
