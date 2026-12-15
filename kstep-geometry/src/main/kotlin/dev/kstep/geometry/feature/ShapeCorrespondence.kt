package dev.kstep.geometry.feature

import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.select.FaceInfo
import kotlin.math.abs
import kotlin.math.max

/**
 * Proves that two shapes carry the same faces in the same order (ADR-0164 wave 6b). Rebuilt shapes are new objects, so
 * a face index found on a rebuilt shape may only be used on another shape after this check: it compares face count and
 * volume, then kind, area, centroid and normal of every face by index.
 *
 * A replaced shape with an identical face list is accepted; that is correct, because the indices then point at the
 * same geometry.
 */
object ShapeCorrespondence {
    private const val RELATIVE_TOLERANCE = 1e-9

    /** Null when [actual] has the same faces as [expected], otherwise a short description of the first difference. */
    fun firstFaceMismatch(
        expected: OcctShape,
        actual: OcctShape,
    ): String? {
        val a = expected.faces
        val b = actual.faces
        if (a.size != b.size) return "face count ${a.size} vs ${b.size}"
        if (!close(expected.volume, actual.volume)) return "volume ${expected.volume} vs ${actual.volume}"
        for (i in a.indices) {
            val mismatch = faceMismatch(a[i], b[i])
            if (mismatch != null) return "face $i: $mismatch"
        }
        return null
    }

    private fun faceMismatch(
        x: FaceInfo,
        y: FaceInfo,
    ): String? {
        if (x.kind != y.kind) return "kind ${x.kind} vs ${y.kind}"
        if (!close(x.area, y.area)) return "area ${x.area} vs ${y.area}"
        if (!close(x.centroid.x, y.centroid.x) ||
            !close(x.centroid.y, y.centroid.y) ||
            !close(x.centroid.z, y.centroid.z)
        ) {
            return "centroid ${x.centroid} vs ${y.centroid}"
        }
        val nx = x.normal
        val ny = y.normal
        if ((nx == null) != (ny == null)) return "normal presence differs"
        if (nx != null && ny != null && (!close(nx.x, ny.x) || !close(nx.y, ny.y) || !close(nx.z, ny.z))) {
            return "normal $nx vs $ny"
        }
        return null
    }

    private fun close(
        p: Double,
        q: Double,
    ): Boolean = abs(p - q) <= RELATIVE_TOLERANCE * max(1.0, max(abs(p), abs(q)))
}
