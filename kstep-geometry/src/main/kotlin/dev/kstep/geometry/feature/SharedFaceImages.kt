package dev.kstep.geometry.feature

import dev.kstep.geometry.EdgeFate

/**
 * Result entity [image] (a face or an edge) is claimed by the followed entity [tracked] and by entity [other] of
 * operand [otherSlot].
 */
internal data class SharedImage(
    val image: Int,
    val tracked: Int,
    val otherSlot: Int,
    val other: Int,
)

/**
 * ADR-0159 / ADR-0160: detects that an operation gave a followed face (or edge) the same result entity as an input
 * entity that is not followed, so that the name could silently refer to a different (merged) one. Pure and OCCT-free;
 * linear in the number of input entities of a step.
 *
 * A `Kept` fate claims its image like a `Modified` one; `Deleted` and `Lost` claim nothing. Followed entities of the
 * tracked operand may share an image among themselves (the caller's `expected` count judges that).
 */
internal object SharedFaceImages {
    /**
     * The first (lowest followed index first) share between an entity of [tracked] in operand [trackedSlot] and an
     * input entity outside [tracked] of any operand for which [isMerge] is true, or null if there is none. Every share
     * is offered to [isMerge] (once per image) until one is accepted, so a harmless coincidence does not hide a later
     * real merge. [slots] holds the fates per operand of one operation; [tracked] indexes operand [trackedSlot] only.
     *
     * [isMerge] receives the image, the followed entities of the tracked operand that claim it, and the share. The
     * default treats every share as a merge (faces, ADR-0159).
     */
    fun firstShared(
        slots: List<List<EdgeFate>>,
        trackedSlot: Int,
        tracked: Set<Int>,
        isMerge: (image: Int, trackedClaimants: List<Int>, other: SharedImage) -> Boolean = { _, _, _ -> true },
    ): SharedImage? {
        val untrackedClaimants = HashMap<Int, Pair<Int, Int>>()
        slots.forEachIndexed { slot, fates ->
            fates.forEachIndexed { index, fate ->
                if (slot != trackedSlot || index !in tracked) {
                    fate.resultEdges.forEach { image -> untrackedClaimants.putIfAbsent(image, slot to index) }
                }
            }
        }
        val own = slots.getOrNull(trackedSlot) ?: return null
        val followed = tracked.sorted()
        val claimantsOf = HashMap<Int, MutableList<Int>>()
        for (index in followed) {
            for (image in own.getOrNull(index)?.resultEdges.orEmpty()) {
                claimantsOf.getOrPut(image) { ArrayList() }.add(index)
            }
        }
        val judged = HashSet<Int>()
        for (index in followed) {
            for (image in own.getOrNull(index)?.resultEdges.orEmpty()) {
                val (otherSlot, other) = untrackedClaimants[image] ?: continue
                if (!judged.add(image)) continue
                val share = SharedImage(image, index, otherSlot, other)
                if (isMerge(image, claimantsOf.getValue(image), share)) return share
            }
        }
        return null
    }
}
