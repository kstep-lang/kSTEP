package dev.kstep.preview

import dev.kstep.geometry.ColoredMesh
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.render.mesh.ScreenBox
import dev.kstep.script.KStepScriptOutcome

// The pictures of `kstep motion-video` (ADR-0228): one freedom, one fixed camera, one PNG at a time. No file I/O.

/** What to draw: [frames] pictures of [joint] (or of the only freedom) from one end of its travel to the other. */
class MotionPicturesRequest(
    val source: PreviewSource,
    val joint: String?,
    val frames: Int,
    val width: Int,
    val height: Int,
)

/** Takes the pictures in order, [index] from 0. An exception it throws reaches the caller unchanged. */
fun interface MotionPictureSink {
    fun accept(
        index: Int,
        png: ByteArray,
    )
}

sealed interface MotionPicturesOutcome {
    class Done(
        val joint: String,
        val unit: String,
        val from: Double,
        val to: Double,
        val frames: Int,
        val held: List<String>,
        val warnings: List<String>,
    ) : MotionPicturesOutcome

    class ScriptFailed(
        val outcome: KStepScriptOutcome,
    ) : MotionPicturesOutcome

    /** The script read withheld values (ADR-0205): nothing was measured or drawn. */
    data object Withheld : MotionPicturesOutcome

    /** [code] is a travel or kinematics code; `null` for every other reason. */
    class Refused(
        val code: String?,
        val message: String,
    ) : MotionPicturesOutcome
}

private const val MATRIX_ROW = 4

/**
 * [base] with every moving part at [stop]; [partGroup] gives per span its group (`-1` rests). Coordinates are mapped by
 * the 3x4 matrix, normals by its rotation only. [base] is not changed.
 */
internal fun movedMesh(
    base: ColoredMesh,
    spans: List<PartSpan>,
    partGroup: IntArray,
    stop: PreviewStop,
): ColoredMesh {
    val coordinates = base.mesh.coordinates.copyOf()
    val normals = base.mesh.vertexNormals?.copyOf()
    for ((part, span) in spans.withIndex()) {
        val group = partGroup.getOrElse(part) { -1 }
        if (group < 0) continue
        val m = stop.matrices[group]
        val end = (span.sourceFirstTriangle + span.sourceTriangleCount) * 9
        var i = span.sourceFirstTriangle * 9
        while (i < end) {
            transform(coordinates, i, m, translate = true)
            if (normals != null) transform(normals, i, m, translate = false)
            i += 3
        }
    }
    return base.derived(coordinates, normals, IntArray(base.mesh.triangleCount) { it })
}

private fun transform(
    values: DoubleArray,
    offset: Int,
    m: DoubleArray,
    translate: Boolean,
) {
    val x = values[offset]
    val y = values[offset + 1]
    val z = values[offset + 2]
    for (row in 0..2) {
        val at = row * MATRIX_ROW
        var v = m[at] * x + m[at + 1] * y + m[at + 2] * z
        if (translate) v += m[at + 3]
        values[offset + row] = v
    }
}

/**
 * Draws every stop of [freedom] with one camera: a first pass takes the box of all poses, the second draws with it, so
 * nothing is cut off and resting parts do not move. Never holds more than one posed mesh and one picture.
 *
 * @throws Refused when no pose draws anything.
 */
internal fun writeMotionPictures(
    base: ColoredMesh,
    spans: List<PartSpan>,
    freedom: PreviewFreedom,
    width: Int,
    height: Int,
    sink: MotionPictureSink,
) {
    var box: ScreenBox? = null
    for (stop in freedom.stops) {
        val pose = MeshProjection.screenBox(movedMesh(base, spans, freedom.partGroup, stop).mesh) ?: continue
        box = box?.union(pose) ?: pose
    }
    val common = box ?: throw Refused(MotionRefusal.NO_PARTS)
    for ((index, stop) in freedom.stops.withIndex()) {
        val posed = movedMesh(base, spans, freedom.partGroup, stop)
        val triangles = MeshProjection.project(posed, width.toDouble(), height.toDouble(), common)
        sink.accept(index, MeshPreview.pngBytes(triangles, width, height))
    }
}
