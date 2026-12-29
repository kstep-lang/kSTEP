package dev.kstep.render.explode

import dev.kstep.geometry.ColoredMesh
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

// The offsets of the exploded view (ADR-0152), shared by kSTEP Desktop and `kstep motion-video` (ADR-0229).

/** A part whose centre is this close to the assembly centre, relative to the assembly diagonal, does not move. */
private const val COINCIDENT_TOLERANCE = 1e-9

private const val VALUES_PER_TRIANGLE = 9

/**
 * One part: its triangle range in the mesh and its box. A non-finite [centroid] keeps the part in place; `null` when the
 * caller tracks no centroid.
 */
class ExplodePart(
    val firstTriangle: Int,
    val triangleCount: Int,
    val boxMin: DoubleArray,
    val boxMax: DoubleArray,
    val centroid: DoubleArray? = null,
)

/** `delta[i] = c_i - c_A` per part; all zero for a part without a finite box or at the centre. */
class ExplodeVectors(
    val delta: List<DoubleArray>,
) {
    /** Whether at least one part would move. */
    val spreads: Boolean = delta.any { d -> d.any { it != 0.0 } }
}

/** [mesh] with the parts moved; `offsets[i] == null` means part `i` stayed where it was. */
class ExplodedMesh(
    val mesh: ColoredMesh,
    val offsets: List<DoubleArray?>,
)

/** Pure calculation: the given mesh is never changed. */
object MeshExplosion {
    /**
     * The direction and full distance of every part: from the centre of the box around all parts with a finite box to
     * the centre of the part's own box.
     */
    fun vectors(parts: List<ExplodePart>): ExplodeVectors {
        val finite = parts.filter { it.hasFiniteBox() }
        val zero = { ExplodeVectors(List(parts.size) { DoubleArray(3) }) }
        if (finite.isEmpty()) return zero()
        val min = DoubleArray(3) { axis -> finite.minOf { it.boxMin[axis] } }
        val max = DoubleArray(3) { axis -> finite.maxOf { it.boxMax[axis] } }
        // halves are added, so that min + max cannot overflow
        val centre = DoubleArray(3) { min[it] / 2.0 + max[it] / 2.0 }
        val half = DoubleArray(3) { max[it] / 2.0 - min[it] / 2.0 }
        if (!centre.allFinite() || !half.allFinite()) return zero()
        // COINCIDENT_TOLERANCE * diagonal, with diagonal = 2 * |half|, never forming |half| itself (it could overflow)
        val largestHalf = largestOf(half)
        val threshold =
            if (largestHalf == 0.0) 0.0 else 2.0 * COINCIDENT_TOLERANCE * largestHalf * unitLength(half, largestHalf)
        return ExplodeVectors(
            parts.map { part ->
                if (!part.hasFiniteBox()) return@map DoubleArray(3)
                val d = DoubleArray(3) { part.boxMin[it] / 2.0 + part.boxMax[it] / 2.0 - centre[it] }
                if (!d.allFinite()) return@map DoubleArray(3)
                val largest = largestOf(d)
                // an infinite length is larger than any threshold
                if (largest == 0.0 || largest * unitLength(d, largest) <= threshold) DoubleArray(3) else d
            },
        )
    }

    /**
     * Every part moved by `delta * factor`; [vectors] must have one entry per part. A part whose offset, box, centroid
     * or any corner would not be finite stays where it is as a whole. When nothing moves, the given [mesh] itself is
     * returned.
     */
    fun explode(
        mesh: ColoredMesh,
        parts: List<ExplodePart>,
        vectors: ExplodeVectors,
        factor: Double,
    ): ExplodedMesh {
        val offsets = arrayOfNulls<DoubleArray>(parts.size)
        if (!(factor > 0.0) || !factor.isFinite() || !vectors.spreads) return ExplodedMesh(mesh, offsets.asList())
        val source = mesh.mesh.coordinates
        var moved: DoubleArray? = null
        for ((index, part) in parts.withIndex()) {
            val offset = DoubleArray(3) { vectors.delta[index][it] * factor }
            if (offset.all { it == 0.0 } || !offset.allFinite()) continue
            if (!part.staysFinite(offset)) continue
            val from = part.firstTriangle * VALUES_PER_TRIANGLE
            val to = from + part.triangleCount * VALUES_PER_TRIANGLE
            // the whole range is checked before anything is written
            if ((from until to).any { !(source[it] + offset[it % 3]).isFinite() }) continue
            val target = moved ?: source.copyOf().also { moved = it }
            for (i in from until to) target[i] = source[i] + offset[i % 3]
            offsets[index] = offset
        }
        val coordinates = moved
        return ExplodedMesh(if (coordinates == null) mesh else mesh.withCoordinates(coordinates), offsets.asList())
    }

    private fun ExplodePart.hasFiniteBox(): Boolean = boxMin.allFinite() && boxMax.allFinite()

    private fun ExplodePart.staysFinite(offset: DoubleArray): Boolean =
        listOfNotNull(boxMin, boxMax, centroid).all { point -> (0..2).all { (point[it] + offset[it]).isFinite() } }

    private fun DoubleArray.allFinite(): Boolean = all { it.isFinite() }

    private fun largestOf(v: DoubleArray): Double = max(abs(v[0]), max(abs(v[1]), abs(v[2])))

    /** The length of [v] divided by [scale], so that the squares cannot overflow or underflow. */
    private fun unitLength(
        v: DoubleArray,
        scale: Double,
    ): Double = sqrt(v.sumOf { (it / scale) * (it / scale) })
}
