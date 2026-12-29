// The name stays: the file holds the section scene of the desktop, not only its result class.
@file:Suppress("ktlint:standard:filename")

package dev.kstep.desktop.pick

import dev.kstep.desktop.model.PartInfo
import dev.kstep.desktop.model.PartTable
import dev.kstep.geometry.ColoredMesh
import dev.kstep.render.section.CAP_FLAG
import dev.kstep.render.section.Cutter
import dev.kstep.render.section.Doubles
import dev.kstep.render.section.Ints
import dev.kstep.render.section.Plane
import dev.kstep.render.section.UncapReason
import dev.kstep.render.section.WELD_TOLERANCE
import dev.kstep.render.section.frameDiagonal
import dev.kstep.render.section.soupOf
import kotlin.math.sqrt

/** The cut picture: a derived copy, the source mesh and table are never changed. */
class SectionResult(
    val mesh: ColoredMesh,
    /** Same parts in the same order with new contiguous ranges, or `null` when there was no part list. */
    val pickParts: PartTable?,
    /** Per triangle of [mesh]: [CAP] for a cap, bits 1..3 when its edge 0, 1 or 2 is a cap boundary. */
    val capFlags: ByteArray,
    /** Indices of the parts that were cut but have no cap. */
    val uncapped: List<Int>,
    val uncappedReason: Map<Int, UncapReason>,
) {
    companion object {
        const val CAP = CAP_FLAG
    }
}

private const val VALUES = 9

private fun planes(
    frame: SectionFrame,
    state: SectionState,
): List<Plane> =
    when (state.mode) {
        // a contour cuts with its own pieces, not with planes of the whole part
        SectionMode.Off, SectionMode.Contour -> emptyList()
        SectionMode.Box ->
            (0..2).flatMap { axis ->
                listOf(
                    Plane.across(axis, frame.world(axis, state.boxMinPercent[axis]), -1.0),
                    Plane.across(axis, frame.world(axis, state.boxMaxPercent[axis]), 1.0),
                )
            }
        else -> {
            val axis = state.mode.ordinal - SectionMode.X.ordinal
            val sign = if (state.keep == SectionKeep.Below) 1.0 else -1.0
            listOf(Plane.across(axis, frame.world(axis, state.positionPercent), sign))
        }
    }

/**
 * Cuts [mesh] part by part with the planes of [state] in model space (ADR-0155). Cut outlines are closed with caps
 * where they can be; hidden parts get no triangles and are not computed. Without a part list the whole mesh is one
 * part. Pure; [checkCancelled] is called per part, per 65536 triangles and inside the cap work and may throw.
 */
fun sectionScene(
    mesh: ColoredMesh,
    parts: PartTable?,
    frame: SectionFrame,
    state: SectionState,
    hidden: BooleanArray? = null,
    checkCancelled: () -> Unit = {},
): SectionResult {
    val cuts = planes(frame, state)
    val contourWanted = state.mode == SectionMode.Contour && state.cuts
    val diagonal = frameDiagonal(frame.min, frame.max)
    val usableFrame = diagonal > 0.0 && diagonal.isFinite() && cuts.all { it.d.isFinite() }
    val tolerance = WELD_TOLERANCE * diagonal
    val withNormals = mesh.mesh.hasVertexNormals

    val contour =
        if (contourWanted && usableFrame) {
            checkNotNull(ContourCut.of(frame, state, checkCancelled)) { "the contour could not be computed" }
        } else {
            null
        }

    val partCount = parts?.parts?.size ?: 1
    val coordinates = Doubles()
    val normals = if (withNormals) Doubles() else null
    val source = Ints()
    val flags = Ints()
    val triangleToPart = Ints()
    val infos = ArrayList<PartInfo>()
    val uncapped = LinkedHashMap<Int, UncapReason>()

    for (index in 0 until partCount) {
        checkCancelled()
        val info = parts?.parts?.get(index)
        val first = info?.firstTriangle ?: 0
        val count = info?.triangleCount ?: mesh.mesh.triangleCount
        val from = source.size
        if (hidden == null || index >= hidden.size || !hidden[index]) {
            var soup = soupOf(mesh, first, count, checkCancelled)
            if ((cuts.isNotEmpty() || contourWanted) && count > 0) {
                if (!usableFrame || !allFinite(soup.corners)) {
                    uncapped[index] = UncapReason.NOT_FINITE
                } else if (contour != null) {
                    val done = contour.cut(soup, tolerance, checkCancelled)
                    soup = done.soup
                    done.failure?.let { uncapped[index] = it }
                } else {
                    val cutter = Cutter(frame.min, tolerance, checkCancelled)
                    soup = cutter.cut(soup, cuts)
                    cutter.failure?.let { uncapped[index] = it }
                }
            }
            for (i in 0 until soup.corners.size) coordinates.add(soup.corners.data[i])
            soup.normals?.let { n -> for (i in 0 until n.size) normals!!.add(n.data[i]) }
            for (t in 0 until soup.count) {
                source.add(soup.source.data[t])
                flags.add(soup.flags.data[t])
                triangleToPart.add(index)
            }
        }
        if (info != null) infos += described(info, coordinates.data, from, source.size - from)
    }

    val sectioned =
        mesh.derived(coordinates.toArray(), normals?.toArray(), source.data.copyOf(source.size))
    val table = parts?.let { PartTable(infos, triangleToPart.data.copyOf(triangleToPart.size)) }
    return SectionResult(
        sectioned,
        table,
        ByteArray(flags.size) { flags.data[it].toByte() },
        uncapped.keys.toList(),
        uncapped,
    )
}

private fun allFinite(values: Doubles): Boolean {
    for (i in 0 until values.size) if (!values.data[i].isFinite()) return false
    return true
}

/** [info] with its new range; box and centroid from the drawn triangles, the old ones for an empty range. */
private fun described(
    info: PartInfo,
    c: DoubleArray,
    first: Int,
    count: Int,
): PartInfo {
    if (count == 0) {
        return PartInfo(
            info.name,
            first,
            0,
            info.placement,
            info.colorHex,
            info.bboxMin,
            info.bboxMax,
            info.centroid,
            info.sourceLine,
            info.alpha,
        )
    }
    val min = DoubleArray(3) { Double.POSITIVE_INFINITY }
    val max = DoubleArray(3) { Double.NEGATIVE_INFINITY }
    val weighted = DoubleArray(3)
    var areaSum = 0.0
    for (t in first until first + count) {
        val o = t * VALUES
        for (k in 0 until VALUES) {
            min[k % 3] = minOf(min[k % 3], c[o + k])
            max[k % 3] = maxOf(max[k % 3], c[o + k])
        }
        val ux = c[o + 3] - c[o]
        val uy = c[o + 4] - c[o + 1]
        val uz = c[o + 5] - c[o + 2]
        val wx = c[o + 6] - c[o]
        val wy = c[o + 7] - c[o + 1]
        val wz = c[o + 8] - c[o + 2]
        val nx = uy * wz - uz * wy
        val ny = uz * wx - ux * wz
        val nz = ux * wy - uy * wx
        val area = 0.5 * sqrt(nx * nx + ny * ny + nz * nz)
        if (area.isFinite()) {
            areaSum += area
            for (a in 0 until 3) weighted[a] += area * (c[o + a] + c[o + 3 + a] + c[o + 6 + a]) / 3.0
        }
    }
    val centroid =
        if (areaSum > 0.0 && areaSum.isFinite()) {
            DoubleArray(3) { weighted[it] / areaSum }
        } else {
            DoubleArray(3) { min[it] / 2.0 + max[it] / 2.0 }
        }
    return PartInfo(
        info.name,
        first,
        count,
        info.placement,
        info.colorHex,
        min,
        max,
        centroid,
        info.sourceLine,
        info.alpha,
    )
}
