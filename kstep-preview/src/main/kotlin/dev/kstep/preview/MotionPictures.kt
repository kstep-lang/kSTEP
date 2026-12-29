package dev.kstep.preview

import dev.kstep.geometry.ColoredMesh
import dev.kstep.render.mesh.Camera
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.render.mesh.ProjectedTriangle
import dev.kstep.render.mesh.ScreenBox
import dev.kstep.script.KStepScriptOutcome
import kotlin.math.abs

// The pictures of `kstep motion-video` (ADR-0228, ADR-0229, ADR-0230): one PNG at a time, all with one common frame. No file I/O.

/** What the pictures show (ADR-0228, ADR-0229, ADR-0230). */
enum class PictureAnimation(
    val id: String,
) {
    MOTION("motion"),
    EXPLOSION("explosion"),
    TURNTABLE("turntable"),
    SECTION("section"),
}

/** The axis the moving section plane of [PictureAnimation.SECTION] is perpendicular to. */
enum class SectionAxis(
    val id: String,
) {
    X("x"),
    Y("y"),
    Z("z"),
}

/**
 * What to draw: [frames] pictures of [animation]. For [PictureAnimation.MOTION] they show [joint] (or the only freedom)
 * from one end of its travel to the other; [joint] must be `null` for every other animation.
 */
class MotionPicturesRequest(
    val source: PreviewSource,
    val joint: String?,
    val frames: Int,
    val width: Int,
    val height: Int,
    val animation: PictureAnimation = PictureAnimation.MOTION,
    /** Only used by [PictureAnimation.SECTION]. */
    val sectionAxis: SectionAxis = SectionAxis.Z,
    /** Called before every pose is computed and drawn; an exception it throws reaches the caller unchanged. */
    val checkCancelled: () -> Unit = {},
)

/** Takes the pictures in order, [index] from 0. An exception it throws reaches the caller unchanged. */
fun interface MotionPictureSink {
    fun accept(
        index: Int,
        png: ByteArray,
    )
}

/** What was shown. */
sealed interface ShownAnimation {
    /** The travel of one freedom; [held] are the other freedoms, which stayed at 0. */
    class Travel(
        val joint: String,
        val unit: String,
        val from: Double,
        val to: Double,
        val held: List<String>,
    ) : ShownAnimation

    /** An explosion: [moving] of the [parts] drawn parts move. */
    class Explosion(
        val parts: Int,
        val moving: Int,
    ) : ShownAnimation

    /** One turn of the camera around the model. */
    data object Turntable : ShownAnimation

    /** A plane across [axis] that moves from [from] to [to] (model units); what lies below it is kept. */
    class Section(
        val axis: SectionAxis,
        val from: Double,
        val to: Double,
    ) : ShownAnimation
}

sealed interface MotionPicturesOutcome {
    class Done(
        val shown: ShownAnimation,
        val frames: Int,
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

/** A mesh whose triangles may carry section cap marks (see [MeshPreview.pngBytes]). */
internal class MarkedMesh(
    val mesh: ColoredMesh,
    val capFlags: ByteArray?,
)

/**
 * [count] pictures: picture `i` shows [mesh] `(i)` seen by [camera] `(i)`. One frame holds all of them; with
 * [axisCentred] it is also symmetric left and right of the origin, so that the vertical axis through the origin stays in
 * the middle of the picture. Holds at most one posed mesh and one picture at a time.
 */
internal class PictureSequence(
    val count: Int,
    // The default must be the ISOMETRIC instance itself: the projection tells it apart by identity.
    val camera: (Int) -> Camera = { Camera.ISOMETRIC },
    val axisCentred: Boolean = false,
    /** A fixed frame for all pictures; `null` takes the box of all poses in a first pass. */
    val box: ScreenBox? = null,
    /** Replaces [mesh] with a mesh that carries cap marks; `null` draws [mesh] without marks. */
    val marked: ((Int) -> MarkedMesh)? = null,
    val mesh: (Int) -> ColoredMesh,
)

/**
 * The fixed [PictureSequence.box], or the box around every picture in the screen plane; `null` when no picture would
 * show anything. [checkCancelled] is called before every pose.
 */
internal fun PictureSequence.commonBox(checkCancelled: () -> Unit = {}): ScreenBox? {
    box?.let { return it }
    var union: ScreenBox? = null
    for (i in 0 until count) {
        checkCancelled()
        val pose = MeshProjection.screenBox(mesh(i).mesh, camera(i)) ?: continue
        union = union?.union(pose) ?: pose
    }
    val all = union ?: return null
    if (!axisCentred) return all
    val reach = maxOf(abs(all.minX), abs(all.maxX))
    return ScreenBox(-reach, all.minY, reach, all.maxY)
}

internal fun PictureSequence.triangles(
    index: Int,
    width: Int,
    height: Int,
    box: ScreenBox,
): List<ProjectedTriangle> =
    MeshProjection.project(mesh(index), width.toDouble(), height.toDouble(), box, camera(index))

/**
 * Draws every picture with the common frame: a first pass takes the box (unless [PictureSequence.box] is set), the
 * second draws with it, so nothing is cut off. `false` when no picture would show anything; then nothing reached
 * [sink]. [checkCancelled] is called before every pose of both passes.
 */
internal fun PictureSequence.write(
    width: Int,
    height: Int,
    checkCancelled: () -> Unit = {},
    sink: MotionPictureSink,
): Boolean {
    val frame = commonBox(checkCancelled) ?: return false
    if (!listOf(frame.minX, frame.minY, frame.maxX, frame.maxY).all { it.isFinite() }) return false
    for (i in 0 until count) {
        checkCancelled()
        val png =
            marked?.let {
                val pose = it(i)
                val drawn = MeshProjection.project(pose.mesh, width.toDouble(), height.toDouble(), frame, camera(i))
                MeshPreview.pngBytes(drawn, width, height, pose.capFlags)
            } ?: MeshPreview.pngBytes(triangles(i, width, height, frame), width, height)
        sink.accept(i, png)
    }
    return true
}

/**
 * Draws every stop of [freedom] with one fixed camera, so that resting parts do not move.
 *
 * @throws Refused when no pose draws anything.
 */
internal fun writeMotionPictures(
    base: ColoredMesh,
    spans: List<PartSpan>,
    freedom: PreviewFreedom,
    width: Int,
    height: Int,
    checkCancelled: () -> Unit = {},
    sink: MotionPictureSink,
) {
    val sequence =
        PictureSequence(freedom.stops.size) { movedMesh(base, spans, freedom.partGroup, freedom.stops[it]) }
    if (!sequence.write(width, height, checkCancelled, sink)) throw Refused(MotionRefusal.NO_PARTS)
}
