package dev.kstep.render.section

import kotlin.math.abs
import kotlin.math.max

private const val CHECK_EVERY = 256
private const val RELATIVE_EPSILON = 1e-12

/**
 * The planar part of the section caps (ADR-0155): loops of points `(u, v)` with a self intersection test, nesting by
 * the even-odd rule and ear clipping with bridges to the holes (after D. Eberly). Every loop point stays a corner of the
 * result, so the caps share all their edges with the cut surface. Pure.
 *
 * Shared by desktop and video, not a stable API.
 */
class CapTriangulator(
    private val u: DoubleArray,
    private val v: DoubleArray,
    private val checkCancelled: () -> Unit,
) {
    /** The threshold below which a cross product counts as zero, scaled to the size of the drawing. */
    private val epsilon: Double =
        run {
            var extent = 0.0
            if (u.isNotEmpty()) {
                var minU = u[0]
                var maxU = u[0]
                var minV = v[0]
                var maxV = v[0]
                for (i in u.indices) {
                    minU = minOf(minU, u[i])
                    maxU = maxOf(maxU, u[i])
                    minV = minOf(minV, v[i])
                    maxV = maxOf(maxV, v[i])
                }
                extent = max(maxU - minU, maxV - minV)
            }
            RELATIVE_EPSILON * extent * extent
        }

    private fun cross(
        a: Int,
        b: Int,
        c: Int,
    ): Double = (u[b] - u[a]) * (v[c] - v[a]) - (v[b] - v[a]) * (u[c] - u[a])

    private fun side(
        a: Int,
        b: Int,
        c: Int,
    ): Int {
        val x = cross(a, b, c)
        return if (abs(x) <= epsilon) {
            0
        } else if (x > 0) {
            1
        } else {
            -1
        }
    }

    private fun onSegment(
        a: Int,
        b: Int,
        p: Int,
    ): Boolean =
        u[p] >= minOf(u[a], u[b]) && u[p] <= maxOf(u[a], u[b]) && v[p] >= minOf(v[a], v[b]) && v[p] <= maxOf(v[a], v[b])

    private fun meet(
        a: Int,
        b: Int,
        c: Int,
        d: Int,
    ): Boolean {
        val o1 = side(a, b, c)
        val o2 = side(a, b, d)
        val o3 = side(c, d, a)
        val o4 = side(c, d, b)
        if (o1 * o2 < 0 && o3 * o4 < 0) return true
        return (o1 == 0 && onSegment(a, b, c)) ||
            (o2 == 0 && onSegment(a, b, d)) ||
            (o3 == 0 && onSegment(c, d, a)) ||
            (o4 == 0 && onSegment(c, d, b))
    }

    /** Whether any two edges of the [loops] that share no point cross or touch. */
    fun intersects(loops: List<IntArray>): Boolean {
        val from = ArrayList<Int>()
        val to = ArrayList<Int>()
        for (loop in loops) {
            for (i in loop.indices) {
                from += loop[i]
                to += loop[(i + 1) % loop.size]
            }
        }
        val order = from.indices.sortedBy { minOf(u[from[it]], u[to[it]]) }
        for (x in order.indices) {
            if (x % CHECK_EVERY == 0) checkCancelled()
            val i = order[x]
            val a = from[i]
            val b = to[i]
            val maxU = maxOf(u[a], u[b])
            val minV = minOf(v[a], v[b])
            val maxV = maxOf(v[a], v[b])
            for (y in x + 1 until order.size) {
                val j = order[y]
                val c = from[j]
                val d = to[j]
                if (minOf(u[c], u[d]) > maxU) break
                if (maxOf(v[c], v[d]) < minV || minOf(v[c], v[d]) > maxV) continue
                if (a == c || a == d || b == c || b == d) continue
                if (meet(a, b, c, d)) return true
            }
        }
        return false
    }

    /** Twice the signed area: positive for a counter clockwise loop. */
    fun signedArea(loop: IntArray): Double {
        var sum = 0.0
        val o = loop[0]
        for (i in 1 until loop.size - 1) sum += cross(o, loop[i], loop[i + 1])
        return sum
    }

    private fun contains(
        loop: IntArray,
        p: Int,
    ): Boolean {
        var inside = false
        var j = loop.size - 1
        for (i in loop.indices) {
            val a = loop[i]
            val b = loop[j]
            if ((v[a] > v[p]) != (v[b] > v[p]) && u[p] < (u[b] - u[a]) * (v[p] - v[a]) / (v[b] - v[a]) + u[a]) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    /** One filled region: its outer loop (counter clockwise) and its holes (clockwise). */
    class Region(
        val outer: IntArray,
        val holes: List<IntArray>,
    )

    /** Even-odd nesting: loops at even depth are outer borders, loops at odd depth holes of the loop around them. */
    fun regions(loops: List<IntArray>): List<Region> {
        val areas = DoubleArray(loops.size) { signedArea(loops[it]) }
        val minU = DoubleArray(loops.size) { i -> loops[i].minOf { u[it] } }
        val maxU = DoubleArray(loops.size) { i -> loops[i].maxOf { u[it] } }
        val around =
            List(loops.size) { i ->
                if (i % CHECK_EVERY == 0) checkCancelled()
                loops.indices.filter { j ->
                    j != i && minU[j] <= minU[i] && maxU[j] >= maxU[i] && contains(loops[j], loops[i][0])
                }
            }
        val holes = HashMap<Int, ArrayList<IntArray>>()
        for (i in loops.indices) {
            if (around[i].size % 2 == 0) continue
            val parent = around[i].minBy { abs(areas[it]) }
            holes.getOrPut(parent) { ArrayList() } += oriented(loops[i], areas[i], counterClockwise = false)
        }
        return loops.indices
            .filter { around[it].size % 2 == 0 }
            .map { Region(oriented(loops[it], areas[it], counterClockwise = true), holes[it].orEmpty()) }
    }

    private fun oriented(
        loop: IntArray,
        area: Double,
        counterClockwise: Boolean,
    ): IntArray = if ((area > 0) == counterClockwise) loop else loop.reversedArray()

    /** Triangles of [region] as point index triples, counter clockwise; `null` when it cannot be triangulated. */
    fun triangulate(region: Region): IntArray? {
        var polygon = region.outer.toList()
        for (hole in region.holes.sortedByDescending { h -> h.maxOf { u[it] } }) {
            checkCancelled()
            polygon = bridge(polygon, hole) ?: return null
        }
        return clipEars(polygon.toIntArray())
    }

    private fun bridge(
        polygon: List<Int>,
        hole: IntArray,
    ): List<Int>? {
        var start = 0
        for (i in hole.indices) if (u[hole[i]] > u[hole[start]]) start = i
        val m = hole[start]
        // the first upward edge right of m
        var hitU = Double.POSITIVE_INFINITY
        var candidate = -1
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            if (!(v[a] <= v[m] && v[b] >= v[m]) || v[a] == v[b]) continue
            val x = u[a] + (v[m] - v[a]) * (u[b] - u[a]) / (v[b] - v[a])
            if (x >= u[m] && x < hitU) {
                hitU = x
                candidate =
                    if (v[a] == v[m]) {
                        a
                    } else if (v[b] == v[m]) {
                        b
                    } else if (u[a] > u[b]) {
                        a
                    } else {
                        b
                    }
            }
        }
        if (candidate < 0) return null
        var target = candidate
        if (v[candidate] != v[m]) {
            // a reflex corner inside the triangle (m, hit, candidate) hides the candidate: take the flattest one
            var best = Double.NEGATIVE_INFINITY
            for (i in polygon.indices) {
                val r = polygon[i]
                if (r == candidate || u[r] < u[m]) continue
                val previous = polygon[(i + polygon.size - 1) % polygon.size]
                val next = polygon[(i + 1) % polygon.size]
                if (cross(previous, r, next) > epsilon) continue
                if (!inTriangle(u[m], v[m], hitU, v[m], u[candidate], v[candidate], u[r], v[r])) continue
                val du = u[r] - u[m]
                val dv = v[r] - v[m]
                val cosine = du / kotlin.math.hypot(du, dv)
                if (cosine > best) {
                    best = cosine
                    target = r
                }
            }
        }
        // a point that already carries a bridge occurs twice: take the corner that looks towards m
        val k =
            polygon.indices.firstOrNull { i ->
                polygon[i] == target &&
                    looksTowards(
                        polygon[(i + polygon.size - 1) % polygon.size],
                        target,
                        polygon[(i + 1) % polygon.size],
                        m,
                    )
            } ?: polygon.indexOf(target)
        val out = ArrayList<Int>(polygon.size + hole.size + 2)
        out.addAll(polygon.subList(0, k + 1))
        for (i in 0..hole.size) out += hole[(start + i) % hole.size]
        out.addAll(polygon.subList(k, polygon.size))
        return out
    }

    private fun looksTowards(
        previous: Int,
        corner: Int,
        next: Int,
        p: Int,
    ): Boolean {
        val leftOfIn = cross(previous, corner, p) > 0
        val leftOfOut = cross(corner, next, p) > 0
        return if (cross(previous, corner, next) >= 0) leftOfIn && leftOfOut else leftOfIn || leftOfOut
    }

    @Suppress("LongParameterList")
    private fun inTriangle(
        au: Double,
        av: Double,
        bu: Double,
        bv: Double,
        cu: Double,
        cv: Double,
        pu: Double,
        pv: Double,
    ): Boolean {
        val d1 = (bu - au) * (pv - av) - (bv - av) * (pu - au)
        val d2 = (cu - bu) * (pv - bv) - (cv - bv) * (pu - bu)
        val d3 = (au - cu) * (pv - cv) - (av - cv) * (pu - cu)
        val negative = d1 < -epsilon || d2 < -epsilon || d3 < -epsilon
        val positive = d1 > epsilon || d2 > epsilon || d3 > epsilon
        return !(negative && positive)
    }

    private fun samePlace(
        a: Int,
        b: Int,
    ): Boolean = u[a] == u[b] && v[a] == v[b]

    private fun clipEars(points: IntArray): IntArray? {
        val n = points.size
        if (n < 3) return null
        val previous = IntArray(n) { (it + n - 1) % n }
        val next = IntArray(n) { (it + 1) % n }
        val removed = BooleanArray(n)
        val blocking = LinkedHashSet<Int>()

        fun classify(i: Int) {
            if (cross(points[previous[i]], points[i], points[next[i]]) >
                epsilon
            ) {
                blocking.remove(i)
            } else {
                blocking.add(i)
            }
        }
        for (i in 0 until n) classify(i)

        fun isEar(i: Int): Boolean {
            val a = points[previous[i]]
            val b = points[i]
            val c = points[next[i]]
            if (!(cross(a, b, c) > epsilon)) return false
            for (j in blocking) {
                if (removed[j]) continue
                val p = points[j]
                if (samePlace(p, a) || samePlace(p, b) || samePlace(p, c)) continue
                if (inTriangle(u[a], v[a], u[b], v[b], u[c], v[c], u[p], v[p])) return false
            }
            return true
        }

        // only for a remainder without any convex ear: a flat corner between its neighbours, a triangle without area
        fun isFlat(i: Int): Boolean {
            val a = points[previous[i]]
            val b = points[i]
            val c = points[next[i]]
            return side(a, b, c) == 0 && (u[a] - u[b]) * (u[c] - u[b]) + (v[a] - v[b]) * (v[c] - v[b]) <= 0.0
        }

        val out = IntArray((n - 2) * 3)
        var written = 0
        var left = n
        var i = 0
        var since = 0
        var flatAllowed = false
        while (left > 3) {
            if (isEar(i) || (flatAllowed && isFlat(i))) {
                val p = previous[i]
                val q = next[i]
                out[written++] = points[p]
                out[written++] = points[i]
                out[written++] = points[q]
                next[p] = q
                previous[q] = p
                removed[i] = true
                blocking.remove(i)
                classify(p)
                classify(q)
                left--
                since = 0
                flatAllowed = false
                i = q
                if (left % CHECK_EVERY == 0) checkCancelled()
            } else {
                i = next[i]
                since++
                if (since > left) {
                    if (flatAllowed) return null
                    flatAllowed = true
                    since = 0
                }
            }
        }
        out[written++] = points[previous[i]]
        out[written++] = points[i]
        out[written] = points[next[i]]
        return out
    }
}
