package dev.kstep.desktop.pick

import dev.kstep.desktop.menu.MenuReasons
import dev.kstep.desktop.model.PartInfo
import dev.kstep.desktop.model.PartTable
import dev.kstep.geometry.ColoredMesh
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** The exploded view (ADR-0152) as pure functions: no Compose, the original mesh and table are never changed. */
internal const val EXPLODE_STEPS = 20
internal const val EXPLODE_PERCENT_PER_STEP = 5

/** A part whose centre is this close to the assembly centre, relative to the assembly diagonal, does not move. */
private const val COINCIDENT_TOLERANCE = 1e-9

private const val VALUES_PER_TRIANGLE = 9

/** The slider position [step] as a factor from 0.0 (assembled) to 1.0. */
internal fun explodeFactor(step: Int): Double = step.coerceIn(0, EXPLODE_STEPS).toDouble() / EXPLODE_STEPS

/** `delta[i] = c_i - c_A` per part; all zero for a part without a finite box or at the centre. */
internal class ExplodeVectors(
    val delta: List<DoubleArray>,
) {
    /** Whether at least one part would move. */
    val spreads: Boolean = delta.any { d -> d.any { it != 0.0 } }
}

/**
 * The direction and full distance of every part: from the centre of the box around all parts with a finite box
 * (hidden and transparent parts included, visibility is not known here) to the centre of the part's own box.
 */
internal fun explodeVectors(parts: PartTable): ExplodeVectors {
    val finite = parts.parts.filter { it.hasFiniteBox() }
    val zero = { ExplodeVectors(List(parts.parts.size) { DoubleArray(3) }) }
    if (finite.isEmpty()) return zero()
    val min = DoubleArray(3) { axis -> finite.minOf { it.bboxMin[axis] } }
    val max = DoubleArray(3) { axis -> finite.maxOf { it.bboxMax[axis] } }
    // halves are added, so that min + max cannot overflow
    val centre = DoubleArray(3) { min[it] / 2.0 + max[it] / 2.0 }
    val half = DoubleArray(3) { max[it] / 2.0 - min[it] / 2.0 }
    if (!centre.allFinite() || !half.allFinite()) return zero()
    // COINCIDENT_TOLERANCE * diagonal, with diagonal = 2 * |half|, never forming |half| itself (it could overflow)
    val largestHalf = largestOf(half)
    val threshold =
        if (largestHalf == 0.0) 0.0 else 2.0 * COINCIDENT_TOLERANCE * largestHalf * unitLength(half, largestHalf)
    return ExplodeVectors(
        parts.parts.map { part ->
            if (!part.hasFiniteBox()) return@map DoubleArray(3)
            val d = DoubleArray(3) { part.bboxMin[it] / 2.0 + part.bboxMax[it] / 2.0 - centre[it] }
            if (!d.allFinite()) return@map DoubleArray(3)
            val largest = largestOf(d)
            // an infinite length is larger than any threshold
            if (largest == 0.0 || largest * unitLength(d, largest) <= threshold) DoubleArray(3) else d
        },
    )
}

/** What the canvas draws ([mesh]) and what a click is tested against ([pickParts]). */
internal class ShownScene(
    val mesh: ColoredMesh,
    val pickParts: PartTable,
)

/**
 * The scene with every part moved by `delta * factor`. A part whose offset, box or any corner would not be finite stays
 * where it is as a whole. When nothing moves, the given [mesh] and [parts] themselves are returned.
 */
internal fun explodedScene(
    mesh: ColoredMesh,
    parts: PartTable,
    vectors: ExplodeVectors,
    factor: Double,
): ShownScene {
    val unchanged = ShownScene(mesh, parts)
    if (!(factor > 0.0) || !factor.isFinite() || !vectors.spreads) return unchanged
    val source = mesh.mesh.coordinates
    var moved: DoubleArray? = null
    val infos =
        parts.parts.mapIndexed { index, part ->
            val offset = DoubleArray(3) { vectors.delta[index][it] * factor }
            if (offset.all { it == 0.0 } || !offset.allFinite()) return@mapIndexed part
            val from = part.firstTriangle * VALUES_PER_TRIANGLE
            val to = from + part.triangleCount * VALUES_PER_TRIANGLE
            val min = part.bboxMin.plus(offset)
            val max = part.bboxMax.plus(offset)
            val centroid = part.centroid.plus(offset)
            if (!min.allFinite() || !max.allFinite() || !centroid.allFinite()) return@mapIndexed part
            // the whole range is checked before anything is written
            for (i in from until to) {
                if (!(source[i] + offset[i % 3]).isFinite()) return@mapIndexed part
            }
            val target = moved ?: source.copyOf().also { moved = it }
            for (i in from until to) target[i] = source[i] + offset[i % 3]
            part.movedTo(min, max, centroid)
        }
    val coordinates = moved ?: return unchanged
    return ShownScene(mesh.withCoordinates(coordinates), PartTable(infos, parts.triangleToPartArray()))
}

/** Why the slider is disabled, or `null` when it is enabled. */
internal fun explodeDisabledReason(
    parts: PartTable?,
    vectors: ExplodeVectors?,
): String? =
    when {
        parts == null -> MenuReasons.NO_PART_LIST
        parts.parts.size < 2 -> MenuReasons.SINGLE_PART
        vectors?.spreads != true -> MenuReasons.NO_SPREAD
        else -> null
    }

private fun PartInfo.hasFiniteBox(): Boolean = bboxMin.allFinite() && bboxMax.allFinite()

private fun PartInfo.movedTo(
    min: DoubleArray,
    max: DoubleArray,
    centre: DoubleArray,
) = PartInfo(name, firstTriangle, triangleCount, placement, colorHex, min, max, centre, sourceLine, alpha)

private fun DoubleArray.allFinite(): Boolean = all { it.isFinite() }

private fun DoubleArray.plus(offset: DoubleArray) = DoubleArray(3) { this[it] + offset[it] }

private fun largestOf(v: DoubleArray): Double = max(abs(v[0]), max(abs(v[1]), abs(v[2])))

/** The length of [v] divided by [scale], so that the squares cannot overflow or underflow. */
private fun unitLength(
    v: DoubleArray,
    scale: Double,
): Double = sqrt(v.sumOf { (it / scale) * (it / scale) })
