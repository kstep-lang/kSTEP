package dev.kstep.geometry.feature

import dev.kstep.geometry.EdgeFate

/** Result face [image] is claimed by the followed face [trackedFace] and by face [otherFace] of operand [otherSlot]. */
internal data class SharedImage(
    val image: Int,
    val trackedFace: Int,
    val otherSlot: Int,
    val otherFace: Int,
)

/**
 * ADR-0159: detects that an operation merged a followed face with an input face that is not followed, so that the name
 * would silently refer to a different (merged) face. Pure and OCCT-free; linear in the number of input faces of a step.
 *
 * A `Kept` fate claims its image like a `Modified` one; `Deleted` and `Lost` claim nothing. Followed faces of the
 * tracked operand may share an image among themselves (the caller's `expected` count judges that).
 */
internal object SharedFaceImages {
    /**
     * The first (lowest followed face index first) result face that a face of [tracked] in operand [trackedSlot] shares
     * with an input face outside [tracked] of any operand, or null if there is none. [slots] holds the face fates per
     * operand of one operation; [tracked] indexes the faces of operand [trackedSlot] only.
     */
    fun firstShared(
        slots: List<List<EdgeFate>>,
        trackedSlot: Int,
        tracked: Set<Int>,
    ): SharedImage? {
        val untrackedClaimants = HashMap<Int, Pair<Int, Int>>()
        slots.forEachIndexed { slot, fates ->
            fates.forEachIndexed { face, fate ->
                if (slot != trackedSlot || face !in tracked) {
                    fate.resultEdges.forEach { image -> untrackedClaimants.putIfAbsent(image, slot to face) }
                }
            }
        }
        val own = slots.getOrNull(trackedSlot) ?: return null
        for (face in tracked.sorted()) {
            for (image in own.getOrNull(face)?.resultEdges.orEmpty()) {
                val (otherSlot, otherFace) = untrackedClaimants[image] ?: continue
                return SharedImage(image, face, otherSlot, otherFace)
            }
        }
        return null
    }
}
