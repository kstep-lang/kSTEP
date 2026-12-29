package dev.kstep.preview

import dev.kstep.geometry.ColoredMesh
import dev.kstep.render.explode.ExplodePart
import dev.kstep.render.explode.MeshExplosion
import dev.kstep.render.mesh.Camera

// The animations of a model at rest (ADR-0229): the explosion and the turntable. Pure: no OCCT call, no file I/O.

internal const val EXPLOSION_NEEDS_PARTS = "an explosion needs an assembly with at least two placed parts"
private const val NOT_COMPUTED = "a position could not be computed"
private const val NOTHING_DRAWN = "nothing of the model can be drawn"
private const val VALUES_PER_TRIANGLE = 9
private const val FULL_TURN_DEG = 360.0

/** A refusal with its text; [Refused] carries only the reasons of the desktop. */
internal class AnimationRefused(
    message: String,
) : RuntimeException(message)

/** One part per span that has triangles, with the box of its corners. */
internal fun explodeParts(
    mesh: ColoredMesh,
    spans: List<PartSpan>,
): List<ExplodePart> {
    val c = mesh.mesh.coordinates
    return spans.filter { it.sourceTriangleCount > 0 }.map { span ->
        val min = DoubleArray(3) { Double.POSITIVE_INFINITY }
        val max = DoubleArray(3) { Double.NEGATIVE_INFINITY }
        val from = span.sourceFirstTriangle * VALUES_PER_TRIANGLE
        for (i in from until from + span.sourceTriangleCount * VALUES_PER_TRIANGLE) {
            min[i % 3] = minOf(min[i % 3], c[i])
            max[i % 3] = maxOf(max[i % 3], c[i])
        }
        ExplodePart(span.sourceFirstTriangle, span.sourceTriangleCount, min, max)
    }
}

internal class ExplosionPlan(
    val parts: Int,
    val moving: Int,
    val sequence: PictureSequence,
)

/**
 * [count] pictures from assembled (factor 0) to the full explosion (factor 1) in even steps.
 *
 * @throws AnimationRefused when fewer than two parts are drawn, nothing would move apart or a position cannot be
 *   computed.
 */
internal fun explosionPlan(
    base: ColoredMesh,
    spans: List<PartSpan>,
    count: Int,
): ExplosionPlan {
    val parts = explodeParts(base, spans)
    if (parts.size < 2) throw AnimationRefused(EXPLOSION_NEEDS_PARTS)
    requireFinite(base)
    val vectors = MeshExplosion.vectors(parts)
    if (!vectors.spreads) throw AnimationRefused("all parts share one centre, so nothing would move apart")
    val offsets = MeshExplosion.explode(base, parts, vectors, 1.0).offsets
    // A part that would stay only because its end position overflows would jump in the middle of the film.
    val stuck = parts.indices.any { i -> offsets[i] == null && vectors.delta[i].any { it != 0.0 } }
    if (stuck) throw AnimationRefused(NOT_COMPUTED)
    val sequence =
        PictureSequence(count) { MeshExplosion.explode(base, parts, vectors, it.toDouble() / (count - 1)).mesh }
    return ExplosionPlan(parts.size, offsets.count { it != null }, sequence)
}

/** The azimuth of picture [index]: a full turn in [count] even steps, without the start picture a second time. */
internal fun turntableAzimuth(
    index: Int,
    count: Int,
): Double = Camera.ISOMETRIC.azimuthDeg + FULL_TURN_DEG * index / count

/**
 * [count] pictures of one turn around the vertical axis through the middle of the box of [base].
 *
 * @throws AnimationRefused for an empty mesh or a position that is not finite.
 */
internal fun turntableSequence(
    base: ColoredMesh,
    count: Int,
): PictureSequence {
    if (base.mesh.triangleCount == 0) throw AnimationRefused(NOTHING_DRAWN)
    requireFinite(base)
    val c = base.mesh.coordinates
    val min = DoubleArray(3) { Double.POSITIVE_INFINITY }
    val max = DoubleArray(3) { Double.NEGATIVE_INFINITY }
    for (i in c.indices) {
        min[i % 3] = minOf(min[i % 3], c[i])
        max[i % 3] = maxOf(max[i % 3], c[i])
    }
    // halves are added, so that min + max cannot overflow
    val centre = DoubleArray(3) { min[it] / 2.0 + max[it] / 2.0 }
    // The projection frames around the world origin, so the model is moved there once for all pictures.
    val centred = base.withCoordinates(DoubleArray(c.size) { c[it] - centre[it % 3] })
    val elevation = Camera.ISOMETRIC.elevationDeg
    return PictureSequence(
        count,
        camera = { Camera.of(turntableAzimuth(it, count), elevation) },
        axisCentred = true,
    ) { centred }
}

private fun requireFinite(mesh: ColoredMesh) {
    if (!mesh.mesh.coordinates.all { it.isFinite() }) throw AnimationRefused(NOT_COMPUTED)
}
