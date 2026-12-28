package dev.kstep.desktop.pick

import dev.kstep.desktop.model.MotionFreedom
import dev.kstep.desktop.model.PartInfo
import dev.kstep.desktop.model.PartTable
import dev.kstep.geometry.ColoredMesh

/**
 * The scene of stop [stopIndex] of [freedom] (ADR-0225). The originals are never changed; without any moved part the
 * same objects come back. A part whose result is not finite stays as a whole at its start position.
 */
internal fun movedScene(
    mesh: ColoredMesh,
    parts: PartTable,
    freedom: MotionFreedom,
    stopIndex: Int,
): ShownScene {
    val stop = freedom.stops.getOrNull(stopIndex)
    if (stop == null || stop.v == 0.0 || freedom.partGroup.size != parts.parts.size) return ShownScene(mesh, parts)
    val source = mesh.mesh
    val coordinates = source.coordinates.copyOf()
    val normals = source.vertexNormals?.copyOf()
    val infos = parts.parts.toMutableList()
    var changed = false
    parts.parts.forEachIndexed { index, part ->
        val group = freedom.partGroup[index]
        if (group < 0) return@forEachIndexed
        val m = stop.matrices.getOrNull(group) ?: return@forEachIndexed
        val start = part.firstTriangle * VALUES_PER_TRIANGLE
        val end = start + part.triangleCount * VALUES_PER_TRIANGLE
        if (start < 0 || end > coordinates.size) return@forEachIndexed
        val moved = moved(source.coordinates, start, end, m) ?: return@forEachIndexed
        moved.coordinates.copyInto(coordinates, start)
        if (normals != null) rotate(source.vertexNormals!!, normals, start, end, m)
        infos[index] = moved.info(part, m)
        changed = true
    }
    if (!changed) return ShownScene(mesh, parts)
    val shown =
        if (normals == null) {
            mesh.withCoordinates(coordinates)
        } else {
            mesh.derived(coordinates, normals, IntArray(source.triangleCount) { it })
        }
    return ShownScene(shown, PartTable(infos, parts.triangleToPartArray()))
}

private const val VALUES_PER_TRIANGLE = 9

private class MovedRange(
    val coordinates: DoubleArray,
    val min: DoubleArray,
    val max: DoubleArray,
) {
    fun info(
        part: PartInfo,
        m: DoubleArray,
    ): PartInfo {
        val centroid = part.centroid
        val movedCentroid = transformed(m, centroid[0], centroid[1], centroid[2])
        return PartInfo(
            part.name,
            part.firstTriangle,
            part.triangleCount,
            part.placement,
            part.colorHex,
            min,
            max,
            movedCentroid,
            part.sourceLine,
            part.alpha,
        )
    }
}

private fun transformed(
    m: DoubleArray,
    x: Double,
    y: Double,
    z: Double,
): DoubleArray = DoubleArray(3) { r -> m[r * 4] * x + m[r * 4 + 1] * y + m[r * 4 + 2] * z + m[r * 4 + 3] }

private fun moved(
    source: DoubleArray,
    start: Int,
    end: Int,
    m: DoubleArray,
): MovedRange? {
    if (end == start) return null
    val out = DoubleArray(end - start)
    val min = DoubleArray(3) { Double.POSITIVE_INFINITY }
    val max = DoubleArray(3) { Double.NEGATIVE_INFINITY }
    var i = start
    while (i < end) {
        val p = transformed(m, source[i], source[i + 1], source[i + 2])
        for (a in 0..2) {
            if (!p[a].isFinite()) return null
            out[i - start + a] = p[a]
            if (p[a] < min[a]) min[a] = p[a]
            if (p[a] > max[a]) max[a] = p[a]
        }
        i += 3
    }
    return MovedRange(out, min, max)
}

private fun rotate(
    source: DoubleArray,
    target: DoubleArray,
    start: Int,
    end: Int,
    m: DoubleArray,
) {
    var i = start
    while (i < end) {
        for (r in 0..2) {
            target[i + r] = m[r * 4] * source[i] + m[r * 4 + 1] * source[i + 1] + m[r * 4 + 2] * source[i + 2]
        }
        i += 3
    }
}
