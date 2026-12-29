package dev.kstep.preview

import dev.kstep.geometry.ColoredMesh
import dev.kstep.render.mesh.MeshProjection
import dev.kstep.render.section.CAP_FLAG
import dev.kstep.render.section.Cutter
import dev.kstep.render.section.Doubles
import dev.kstep.render.section.Ints
import dev.kstep.render.section.Plane
import dev.kstep.render.section.UncapReason
import dev.kstep.render.section.WELD_TOLERANCE
import dev.kstep.render.section.frameDiagonal
import dev.kstep.render.section.soupOf
import java.util.concurrent.CancellationException

// The moving section plane (ADR-0230): every picture is a fresh cut of the unchanged model. Pure: no OCCT call, no file
// I/O, nothing is cached between pictures.

/** The distance of the first and last plane from the ends of the model, as a fraction of its size along the axis. */
private const val END_MARGIN = 0.01

private const val NOTHING_DRAWN = "nothing of the model can be drawn"
private const val NOT_COMPUTED = "a position could not be computed"
private const val NOTHING_CUT =
    "nothing can be cut: no closed section surface can be made (open, irregular or too complex surfaces)"

/**
 * The position of the plane in picture [index] of [count]: from just below [max] in picture 0 to just above [min] in the
 * last one, in even steps. Safe for huge coordinates.
 */
internal fun sectionPosition(
    index: Int,
    count: Int,
    min: Double,
    max: Double,
): Double {
    // (max - min) * END_MARGIN without overflow of the difference
    val margin = max * END_MARGIN - min * END_MARGIN
    val hi = max - margin
    val lo = min + margin
    val t = index.toDouble() / (count - 1)
    return hi * (1.0 - t) + lo * t
}

/**
 * [base] cut part by part with the plane across [axis] at [at]; what lies at or below [at] is kept and the cut is closed
 * where it can be. The second value says why a part has no cap. [base] is not changed. [min] is the lowest corner of the
 * model and [tolerance] the weld distance.
 */
@Suppress("LongParameterList")
internal fun sectionedMesh(
    base: ColoredMesh,
    spans: List<PartSpan>,
    min: DoubleArray,
    tolerance: Double,
    axis: Int,
    at: Double,
    checkCancelled: () -> Unit,
): Pair<MarkedMesh, Map<Int, UncapReason>> {
    val coordinates = Doubles()
    val normals = if (base.mesh.hasVertexNormals) Doubles() else null
    val source = Ints()
    val flags = Ints()
    val uncapped = LinkedHashMap<Int, UncapReason>()
    val planes = listOf(Plane.across(axis, at, 1.0))
    for ((part, span) in spans.withIndex()) {
        checkCancelled()
        if (span.sourceTriangleCount == 0) continue
        val input = soupOf(base, span.sourceFirstTriangle, span.sourceTriangleCount, checkCancelled)
        // a cutter keeps the failure of its part, so every part needs its own
        val cutter = Cutter(min, tolerance, checkCancelled)
        val soup = cutter.cut(input, planes)
        cutter.failure?.let { uncapped[part] = it }
        for (i in 0 until soup.corners.size) coordinates.add(soup.corners.data[i])
        soup.normals?.let { n -> for (i in 0 until n.size) normals!!.add(n.data[i]) }
        for (t in 0 until soup.count) {
            source.add(soup.source.data[t])
            flags.add(soup.flags.data[t])
        }
    }
    val mesh = base.derived(coordinates.toArray(), normals?.toArray(), source.data.copyOf(source.size))
    return MarkedMesh(mesh, ByteArray(flags.size) { flags.data[it].toByte() }) to uncapped
}

internal class SectionPlan(
    val from: Double,
    val to: Double,
    val sequence: PictureSequence,
    /** The parts that had no closed section surface in some picture drawn so far. */
    val uncapped: () -> Map<Int, UncapReason>,
)

/**
 * [count] pictures of a plane across [axis] that moves once from the top of [base] to the bottom. The frame is the box
 * of the uncut model, so that nothing shakes or rescales.
 *
 * @throws AnimationRefused before any picture when the model is empty or not finite, has no size along the axis, no
 *   picture would get a cap or the first or last picture would show nothing.
 */
internal fun sectionPlan(
    base: ColoredMesh,
    spans: List<PartSpan>,
    axis: SectionAxis,
    count: Int,
    checkCancelled: () -> Unit,
): SectionPlan {
    val c = base.mesh.coordinates
    if (base.mesh.triangleCount == 0) throw AnimationRefused(NOTHING_DRAWN)
    if (!c.all { it.isFinite() }) throw AnimationRefused(NOT_COMPUTED)
    val min = DoubleArray(3) { Double.POSITIVE_INFINITY }
    val max = DoubleArray(3) { Double.NEGATIVE_INFINITY }
    for (i in c.indices) {
        min[i % 3] = minOf(min[i % 3], c[i])
        max[i % 3] = maxOf(max[i % 3], c[i])
    }
    val tolerance = WELD_TOLERANCE * frameDiagonal(min, max)
    // a box whose size overflows has no usable tolerance
    if (!(max.indices.all { (max[it] - min[it]).isFinite() } && tolerance.isFinite())) {
        throw AnimationRefused(NOT_COMPUTED)
    }
    val across = axis.ordinal
    if (max[across] - min[across] <= tolerance) {
        throw AnimationRefused("the model has no size along ${axis.id}, so nothing can be cut")
    }
    val uncapped = LinkedHashMap<Int, UncapReason>()

    fun position(index: Int) = sectionPosition(index, count, min[across], max[across])

    fun cut(index: Int): MarkedMesh {
        val (marked, failures) =
            try {
                sectionedMesh(base, spans, min, tolerance, across, position(index), checkCancelled)
            } catch (e: CancellationException) {
                // an IllegalStateException too: a cancelled run is not a refusal
                throw e
            } catch (e: IllegalStateException) {
                throw AnimationRefused(NOT_COMPUTED)
            } catch (e: IllegalArgumentException) {
                throw AnimationRefused(NOT_COMPUTED)
            } catch (e: IndexOutOfBoundsException) {
                throw AnimationRefused(NOT_COMPUTED)
            } catch (e: NoSuchElementException) {
                throw AnimationRefused(NOT_COMPUTED)
            }
        uncapped.putAll(failures)
        return marked
    }

    fun shows(marked: MarkedMesh) = MeshProjection.screenBox(marked.mesh.mesh) != null

    // Before the first picture: the two ends show something and at least one picture gets a cap.
    val first = cut(0)
    val last = cut(count - 1)
    if (!shows(first) || !shows(last)) throw AnimationRefused(NOTHING_DRAWN)

    fun capped(marked: MarkedMesh) = marked.capFlags!!.any { it.toInt() and CAP_FLAG != 0 }
    if (!capped(first) && !capped(last) && (1 until count - 1).none { capped(cut(it)) }) {
        throw AnimationRefused(NOTHING_CUT)
    }
    val box = MeshProjection.screenBox(base.mesh) ?: throw AnimationRefused(NOTHING_DRAWN)
    val sequence = PictureSequence(count, box = box, marked = { cut(it) }) { cut(it).mesh }
    return SectionPlan(position(0), position(count - 1), sequence) { uncapped }
}

/** Says how many parts had no cap in some picture drawn so far, without any part name; `null` when all had one. */
internal fun SectionPlan.uncappedWarning(spans: List<PartSpan>): String? {
    val without = uncapped().size
    if (without == 0) return null
    val parts = spans.count { it.sourceTriangleCount > 0 }
    return "$without of $parts parts have no closed section surface in some pictures " +
        "(open, irregular or too complex surfaces)"
}
