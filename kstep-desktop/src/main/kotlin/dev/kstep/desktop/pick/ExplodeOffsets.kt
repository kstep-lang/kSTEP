package dev.kstep.desktop.pick

import dev.kstep.desktop.menu.MenuReasons
import dev.kstep.desktop.model.PartInfo
import dev.kstep.desktop.model.PartTable
import dev.kstep.geometry.ColoredMesh
import dev.kstep.render.explode.ExplodePart
import dev.kstep.render.explode.ExplodeVectors
import dev.kstep.render.explode.MeshExplosion

/** The exploded view (ADR-0152) as pure functions: no Compose, the original mesh and table are never changed. */
internal const val EXPLODE_STEPS = 20
internal const val EXPLODE_PERCENT_PER_STEP = 5

/** The slider position [step] as a factor from 0.0 (assembled) to 1.0. */
internal fun explodeFactor(step: Int): Double = step.coerceIn(0, EXPLODE_STEPS).toDouble() / EXPLODE_STEPS

/**
 * The direction and full distance of every part: from the centre of the box around all parts with a finite box
 * (hidden and transparent parts included, visibility is not known here) to the centre of the part's own box.
 */
internal fun explodeVectors(parts: PartTable): ExplodeVectors = MeshExplosion.vectors(parts.explodeParts())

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
    val result = MeshExplosion.explode(mesh, parts.explodeParts(), vectors, factor)
    if (result.mesh === mesh) return ShownScene(mesh, parts)
    val infos =
        parts.parts.mapIndexed { index, part ->
            val offset = result.offsets[index] ?: return@mapIndexed part
            part.movedTo(part.bboxMin.plus(offset), part.bboxMax.plus(offset), part.centroid.plus(offset))
        }
    return ShownScene(result.mesh, PartTable(infos, parts.triangleToPartArray()))
}

private fun PartTable.explodeParts(): List<ExplodePart> =
    parts.map { ExplodePart(it.firstTriangle, it.triangleCount, it.bboxMin, it.bboxMax, it.centroid) }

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

private fun PartInfo.movedTo(
    min: DoubleArray,
    max: DoubleArray,
    centre: DoubleArray,
) = PartInfo(name, firstTriangle, triangleCount, placement, colorHex, min, max, centre, sourceLine, alpha)

private fun DoubleArray.plus(offset: DoubleArray) = DoubleArray(3) { this[it] + offset[it] }
