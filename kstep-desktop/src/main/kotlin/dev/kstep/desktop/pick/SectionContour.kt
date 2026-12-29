package dev.kstep.desktop.pick

import dev.kstep.render.section.CAP_FLAG
import dev.kstep.render.section.CapTriangulator
import dev.kstep.render.section.Cutter
import dev.kstep.render.section.Plane
import dev.kstep.render.section.Soup
import dev.kstep.render.section.UncapReason
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

private const val PIECE_PLANES = 3
private const val RECT_MARGIN = 0.01
private const val FLAT = 1e-12
private const val CHECK_EDGES = 1024
private const val CAP_EDGE = 2

/** One convex prism of the contour: the three half spaces of a triangle and its box in `(u, v)`. */
internal class ContourPiece(
    val planes: List<Plane>,
    val minU: Double,
    val maxU: Double,
    val minV: Double,
    val maxV: Double,
)

/** A cut part; [failure] says why it has no cap. */
internal class ContourResult(
    val soup: Soup,
    val failure: UncapReason?,
)

/**
 * The contour cut (ADR-0155 D11): the polygon (keep inside) or the face around it (keep outside) is triangulated, and
 * every part is cut by each triangle's prism; the pieces together are the result. Only the planes on polygon edges are
 * capped, the planes between two triangles are not.
 */
internal class ContourCut private constructor(
    private val frame: SectionFrame,
    private val axisU: Int,
    private val axisV: Int,
    /** The polygon in model coordinates, counter clockwise in `(u, v)`. */
    private val u: DoubleArray,
    private val v: DoubleArray,
    private val keepInside: Boolean,
    val pieces: List<ContourPiece>,
) {
    fun cut(
        soup: Soup,
        tolerance: Double,
        checkCancelled: () -> Unit,
    ): ContourResult {
        val box = boxOf(soup)
        // a part that the contour does not touch is kept or removed as a whole, never split along a diagonal
        wholly(box, tolerance)?.let { inside ->
            return ContourResult(if (inside == keepInside) soup else Soup(soup.normals != null), null)
        }
        val welder = Cutter(frame.min, tolerance, checkCancelled)
        welder.weld(soup)
        val points = welder.points()
        val near =
            pieces.filter {
                it.maxU >= box[0] - tolerance &&
                    it.minU <= box[1] + tolerance &&
                    it.maxV >= box[2] - tolerance &&
                    it.minV <= box[3] + tolerance
            }
        var failure: UncapReason? = null

        fun cutAll(capped: Boolean): List<Soup> {
            val out = ArrayList<Soup>()
            for (piece in near) {
                checkCancelled()
                val cutter = Cutter(frame.min, tolerance, checkCancelled, points)
                val planes = if (capped) piece.planes else piece.planes.map { it.open() }
                val cut = cutter.cut(soup.copy(), planes)
                cutter.failure?.let {
                    failure = it
                    return out
                }
                if (cut.count > 0) out += cut
            }
            return out
        }
        var cuts = cutAll(capped = true)
        // a part is never half capped
        val reason = failure
        if (reason != null) {
            failure = null
            cuts = cutAll(capped = false)
        }
        val all = Soup(soup.normals != null)
        cuts.forEach(all::addTriangles)
        val result = if (cuts.size > 1) stitched(all, frame, tolerance, checkCancelled) else all
        return ContourResult(result, reason)
    }

    /** `minU, maxU, minV, maxV` of the corners. */
    private fun boxOf(soup: Soup): DoubleArray {
        val box =
            doubleArrayOf(
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY,
            )
        val c = soup.corners.data
        for (o in 0 until soup.corners.size step 3) {
            box[0] = minOf(box[0], c[o + axisU])
            box[1] = maxOf(box[1], c[o + axisU])
            box[2] = minOf(box[2], c[o + axisV])
            box[3] = maxOf(box[3], c[o + axisV])
        }
        return box
    }

    /** `true` when [box] is inside the polygon, `false` when outside, `null` when an edge touches it. */
    private fun wholly(
        box: DoubleArray,
        tolerance: Double,
    ): Boolean? {
        for (i in u.indices) {
            val j = (i + 1) % u.size
            if (touches(i, j, box, tolerance)) return null
        }
        // no edge meets the box, so one corner stands for all of it
        return contains(box[0], box[2])
    }

    /** Whether the edge i-j meets the box grown by [tolerance] (Liang and Barsky). */
    private fun touches(
        i: Int,
        j: Int,
        box: DoubleArray,
        tolerance: Double,
    ): Boolean {
        var from = 0.0
        var to = 1.0
        val start = doubleArrayOf(u[i], v[i])
        val step = doubleArrayOf(u[j] - u[i], v[j] - v[i])
        for (k in 0..1) {
            val low = box[k * 2] - tolerance - start[k]
            val high = box[k * 2 + 1] + tolerance - start[k]
            if (step[k] == 0.0) {
                if (low > 0.0 || high < 0.0) return false
            } else {
                val a = low / step[k]
                val b = high / step[k]
                from = maxOf(from, minOf(a, b))
                to = minOf(to, maxOf(a, b))
            }
        }
        return from <= to
    }

    private fun contains(
        pu: Double,
        pv: Double,
    ): Boolean {
        var inside = false
        var j = u.size - 1
        for (i in u.indices) {
            if ((v[i] > pv) != (v[j] > pv) && pu < (u[j] - u[i]) * (pv - v[i]) / (v[j] - v[i]) + u[i]) inside = !inside
            j = i
        }
        return inside
    }

    companion object {
        /** `null` when the face has no size or the region cannot be triangulated. */
        fun of(
            frame: SectionFrame,
            state: SectionState,
            checkCancelled: () -> Unit = {},
        ): ContourCut? {
            val axis = state.contourAxis
            val n = state.contourPointCount
            if (n < ContourRules.MIN_POINTS || !frame.contourFaceUsable(axis)) return null
            val (axisU, axisV) = contourPlaneAxes(axis)
            var u = DoubleArray(n) { frame.world(axisU, state.contourPoints[it * 2]) }
            var v = DoubleArray(n) { frame.world(axisV, state.contourPoints[it * 2 + 1]) }
            var twice = 0.0
            for (i in 0 until n) twice += u[i] * v[(i + 1) % n] - u[(i + 1) % n] * v[i]
            if (twice < 0.0) {
                u = u.reversedArray()
                v = v.reversedArray()
            }
            val keepInside = state.contourKeep == ContourKeep.Inside
            var allU = u
            var allV = v
            val region =
                if (keepInside) {
                    CapTriangulator.Region(IntArray(n) { it }, emptyList())
                } else {
                    // the face around the polygon, a little larger than the model; the polygon is its hole
                    val margin =
                        RECT_MARGIN *
                            sqrt((0..2).sumOf { (frame.max[it] - frame.min[it]) * (frame.max[it] - frame.min[it]) })
                    val lowU = frame.min[axisU] - margin
                    val highU = frame.max[axisU] + margin
                    val lowV = frame.min[axisV] - margin
                    val highV = frame.max[axisV] + margin
                    allU = u + doubleArrayOf(lowU, highU, highU, lowU)
                    allV = v + doubleArrayOf(lowV, lowV, highV, highV)
                    CapTriangulator.Region(IntArray(4) { n + it }, listOf(IntArray(n) { n - 1 - it }))
                }
            val triangles = CapTriangulator(allU, allV, checkCancelled).triangulate(region) ?: return null
            val pieces = piecesOf(triangles, allU, allV, n, axis)
            return if (pieces.isEmpty()) null else ContourCut(frame, axisU, axisV, u, v, keepInside, pieces)
        }

        private fun piecesOf(
            triangles: IntArray,
            u: DoubleArray,
            v: DoubleArray,
            polygon: Int,
            axis: Int,
        ): List<ContourPiece> {
            val (axisU, axisV) = contourPlaneAxes(axis)
            val shared = HashMap<Pair<Int, Int>, Plane>()

            // the plane of the edge a-b of a counter clockwise triangle, its normal pointing out of the triangle
            fun side(
                a: Int,
                b: Int,
            ): Plane {
                val wall = a < polygon && b < polygon && (abs(a - b) == 1 || abs(a - b) == polygon - 1)
                // between two triangles both use one plane with opposite signs, so both sides agree exactly
                val from = if (wall) a else minOf(a, b)
                val to = if (wall) b else maxOf(a, b)
                val stored =
                    shared.getOrPut(from to to) {
                        val length = hypot(u[to] - u[from], v[to] - v[from])
                        val normal = DoubleArray(3)
                        normal[axisU] = (v[to] - v[from]) / length
                        normal[axisV] = -(u[to] - u[from]) / length
                        Plane(
                            normal[0],
                            normal[1],
                            normal[2],
                            normal[axisU] * u[from] + normal[axisV] * v[from],
                            1.0,
                            axis = -1,
                            along = axis,
                            capped = wall,
                        )
                    }
                if (from == a) return stored
                return Plane(stored.nx, stored.ny, stored.nz, stored.d, -1.0, -1, axis, capped = false)
            }

            var extent = 0.0
            for (i in u.indices) extent = maxOf(extent, abs(u[i] - u[0]), abs(v[i] - v[0]))
            val pieces = ArrayList<ContourPiece>(triangles.size / PIECE_PLANES)
            for (t in 0 until triangles.size / PIECE_PLANES) {
                val corners = IntArray(PIECE_PLANES) { triangles[t * PIECE_PLANES + it] }
                val (a, b, c) = Triple(corners[0], corners[1], corners[2])
                val area = (u[b] - u[a]) * (v[c] - v[a]) - (v[b] - v[a]) * (u[c] - u[a])
                // a triangle without area cuts nothing out
                if (!(area > FLAT * extent * extent)) continue
                // the walls first: a plane without cap opens the surface, and a cap needs it closed
                val planes = listOf(side(a, b), side(b, c), side(c, a)).sortedByDescending { it.capped }
                pieces +=
                    ContourPiece(
                        planes,
                        corners.minOf { u[it] },
                        corners.maxOf { u[it] },
                        corners.minOf { v[it] },
                        corners.maxOf { v[it] },
                    )
            }
            return pieces
        }
    }
}

/** A corner to insert into an edge. */
private class Corner(
    val position: DoubleArray,
    val normal: DoubleArray?,
)

/** A triangle that may still have corners to insert: `inner[k]` lies on the edge from corner k to the next. */
private class Open(
    val corners: List<Corner>,
    val inner: List<List<Corner>>,
    val flags: Int,
)

/**
 * The pieces split the same surface at different places along their common planes. Every triangle with a free edge gets
 * the points of the other side that lie on that edge, so that the pieces share all their edges.
 */
private fun stitched(
    soup: Soup,
    frame: SectionFrame,
    tolerance: Double,
    checkCancelled: () -> Unit,
): Soup {
    val welder = Cutter(frame.min, tolerance, checkCancelled)
    welder.weld(soup)
    val points = welder.points()

    fun key(
        a: Int,
        b: Int,
    ) = (a.toLong() shl Int.SIZE_BITS) or b.toLong()
    val uses = HashMap<Long, Int>()
    for (t in 0 until soup.count) {
        for (k in 0 until 3) uses.merge(key(soup.ids.data[t * 3 + k], soup.ids.data[t * 3 + (k + 1) % 3]), 1, Int::plus)
    }

    fun free(
        a: Int,
        b: Int,
    ) = a != b && uses.getValue(key(a, b)) > (uses[key(b, a)] ?: 0)

    val loose = LinkedHashSet<Int>()
    for (t in 0 until soup.count) {
        for (k in 0 until 3) {
            val a = soup.ids.data[t * 3 + k]
            val b = soup.ids.data[t * 3 + (k + 1) % 3]
            if (free(a, b)) {
                loose += a
                loose += b
            }
        }
    }
    if (loose.isEmpty()) return soup
    val sorted = Array(3) { axis -> loose.sortedBy { points[it * 3 + axis] }.toIntArray() }

    /** The loose points strictly between [a] and [b], in this order, with their place on the edge. */
    fun between(
        a: Int,
        b: Int,
    ): List<Pair<Int, Double>> {
        val d = DoubleArray(3) { points[b * 3 + it] - points[a * 3 + it] }
        val length = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        if (!(length > tolerance)) return emptyList()
        var axis = 0
        for (k in 1..2) if (abs(d[k]) > abs(d[axis])) axis = k
        val list = sorted[axis]
        val from = minOf(points[a * 3 + axis], points[b * 3 + axis]) - tolerance
        val to = maxOf(points[a * 3 + axis], points[b * 3 + axis]) + tolerance
        var low = 0
        var high = list.size
        while (low < high) {
            val middle = (low + high) / 2
            if (points[list[middle] * 3 + axis] < from) low = middle + 1 else high = middle
        }
        val found = ArrayList<Pair<Int, Double>>()
        var i = low
        while (i < list.size && points[list[i] * 3 + axis] <= to) {
            val p = list[i++]
            if (p == a || p == b) continue
            val rel = DoubleArray(3) { points[p * 3 + it] - points[a * 3 + it] }
            val s = (rel[0] * d[0] + rel[1] * d[1] + rel[2] * d[2]) / (length * length)
            if (s * length <= tolerance || (1.0 - s) * length <= tolerance) continue
            val off = DoubleArray(3) { rel[it] - s * d[it] }
            if (sqrt(off[0] * off[0] + off[1] * off[1] + off[2] * off[2]) <= tolerance) found += p to s
        }
        found.sortBy { it.second }
        return found
    }

    val out = Soup(soup.normals != null)
    for (t in 0 until soup.count) {
        if (t % CHECK_EDGES == CHECK_EDGES - 1) checkCancelled()
        val corners =
            List(3) { k ->
                Corner(
                    soup.corners.data.copyOfRange(t * 9 + k * 3, t * 9 + k * 3 + 3),
                    soup.normals?.data?.copyOfRange(t * 9 + k * 3, t * 9 + k * 3 + 3),
                )
            }
        val inner =
            List(3) { k ->
                val a = soup.ids.data[t * 3 + k]
                val b = soup.ids.data[t * 3 + (k + 1) % 3]
                if (!free(a, b)) {
                    emptyList()
                } else {
                    between(a, b).map { (p, s) ->
                        Corner(
                            points.copyOfRange(p * 3, p * 3 + 3),
                            mixed(corners[k].normal, corners[(k + 1) % 3].normal, s),
                        )
                    }
                }
            }
        emit(Open(corners, inner, soup.flags.data[t]), soup.source.data[t], out)
    }
    return out
}

private fun mixed(
    a: DoubleArray?,
    b: DoubleArray?,
    s: Double,
): DoubleArray? {
    if (a == null || b == null) return null
    val n = DoubleArray(3) { a[it] * (1.0 - s) + b[it] * s }
    val length = sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2])
    return if (length > 0.0 && length.isFinite()) DoubleArray(3) { n[it] / length } else a
}

/** Splits [triangle] at its inner points and appends the parts to [out]; the new edges are no cap boundary. */
private fun emit(
    triangle: Open,
    source: Int,
    out: Soup,
) {
    val todo = ArrayDeque<Open>()
    todo.add(triangle)
    while (todo.isNotEmpty()) {
        val t = todo.removeLast()
        val k = t.inner.indexOfFirst { it.isNotEmpty() }
        if (k < 0) {
            for (corner in t.corners) {
                corner.position.forEach(out.corners::add)
                corner.normal?.forEach { out.normals!!.add(it) }
            }
            out.source.add(source)
            out.flags.add(t.flags)
            continue
        }
        val a = t.corners[k]
        val b = t.corners[(k + 1) % 3]
        val c = t.corners[(k + 2) % 3]
        val middle = t.inner[k].size / 2
        val m = t.inner[k][middle]
        val cap = t.flags and CAP_FLAG
        val ab = t.flags and (CAP_EDGE shl k) != 0
        val bc = t.flags and (CAP_EDGE shl (k + 1) % 3) != 0
        val ca = t.flags and (CAP_EDGE shl (k + 2) % 3) != 0

        fun bits(
            first: Boolean,
            second: Boolean,
            third: Boolean,
        ) = cap or (if (first) 2 else 0) or (if (second) 4 else 0) or (if (third) 8 else 0)
        todo.add(
            Open(
                listOf(m, b, c),
                listOf(t.inner[k].subList(middle + 1, t.inner[k].size), t.inner[(k + 1) % 3], emptyList()),
                bits(ab, bc, false),
            ),
        )
        todo.add(
            Open(
                listOf(a, m, c),
                listOf(t.inner[k].subList(0, middle), emptyList(), t.inner[(k + 2) % 3]),
                bits(ab, false, ca),
            ),
        )
    }
}
