package dev.kstep.tests

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt

/** Open, non-manifold and wrongly oriented edge counts of a welded triangle mesh (ADR-0122). */
internal data class EdgeDefects(
    val open: Int,
    val nonManifold: Int,
    val misoriented: Int,
)

/** A triangle soup with coincident vertices merged: [vertices] holds x, y, z per vertex, [triangles] three vertex indices per triangle. */
internal class WeldedMesh(
    val vertices: DoubleArray,
    val triangles: IntArray,
)

/**
 * Plain-Kotlin mesh checks used by the draft validity matrix (ADR-0122): is the tessellated result a closed, consistently
 * oriented, non-self-intersecting surface? No OCCT involved, so the checks are unit-tested on hand-made meshes.
 *
 * Self-intersection is found by a segment/triangle piercing test (a proper intersection of two triangles always makes an
 * edge of one pierce the other). Triangles that share a vertex, coplanar overlaps and touching contacts are ignored.
 */
internal object MeshValidity {
    /** Merges vertices of a triangle soup (9 doubles per triangle) that lie within [tolerance] of one grid cell. */
    fun weld(
        soup: DoubleArray,
        tolerance: Double,
    ): WeldedMesh {
        require(soup.size % 9 == 0) { "soup size must be a multiple of 9" }
        require(tolerance > 0.0) { "tolerance must be > 0" }
        val ids = HashMap<Triple<Long, Long, Long>, Int>()
        val vertices = ArrayList<Double>()
        val triangles = IntArray(soup.size / 3)
        for (v in 0 until soup.size / 3) {
            val key =
                Triple(
                    round(soup[3 * v] / tolerance).toLong(),
                    round(soup[3 * v + 1] / tolerance).toLong(),
                    round(soup[3 * v + 2] / tolerance).toLong(),
                )
            triangles[v] =
                ids.getOrPut(key) {
                    vertices.add(soup[3 * v])
                    vertices.add(soup[3 * v + 1])
                    vertices.add(soup[3 * v + 2])
                    ids.size
                }
        }
        return WeldedMesh(vertices.toDoubleArray(), triangles)
    }

    /** Edges used once (open), more than twice (non-manifold) or twice in the same direction (misoriented). Degenerate triangles are skipped. */
    fun edgeDefects(triangles: IntArray): EdgeDefects {
        val edges = HashMap<Long, IntArray>() // key -> [forward, backward]
        for (t in 0 until triangles.size / 3) {
            val a = triangles[3 * t]
            val b = triangles[3 * t + 1]
            val c = triangles[3 * t + 2]
            if (a == b || b == c || a == c) continue
            for ((u, v) in listOf(a to b, b to c, c to a)) {
                val key = min(u, v).toLong() shl 32 or max(u, v).toLong()
                val counts = edges.getOrPut(key) { IntArray(2) }
                if (u < v) counts[0]++ else counts[1]++
            }
        }
        var open = 0
        var nonManifold = 0
        var misoriented = 0
        for (c in edges.values) {
            val total = c[0] + c[1]
            when {
                total == 1 -> open++
                total > 2 -> nonManifold++
                c[0] != 1 || c[1] != 1 -> misoriented++
            }
        }
        return EdgeDefects(open, nonManifold, misoriented)
    }

    /** Signed volume of the closed surface (positive for outward orientation). */
    fun signedVolume(
        vertices: DoubleArray,
        triangles: IntArray,
    ): Double {
        var v = 0.0
        for (t in 0 until triangles.size / 3) {
            val a = 3 * triangles[3 * t]
            val b = 3 * triangles[3 * t + 1]
            val c = 3 * triangles[3 * t + 2]
            val cx = vertices[b + 1] * vertices[c + 2] - vertices[b + 2] * vertices[c + 1]
            val cy = vertices[b + 2] * vertices[c] - vertices[b] * vertices[c + 2]
            val cz = vertices[b] * vertices[c + 1] - vertices[b + 1] * vertices[c]
            v += (vertices[a] * cx + vertices[a + 1] * cy + vertices[a + 2] * cz) / 6.0
        }
        return v
    }

    /**
     * Number of intersecting triangle pairs, counting stops at [limit] (the test is quadratic in the worst case, so the
     * first hit ends it). [margin] keeps touching contacts out.
     */
    fun selfIntersections(
        vertices: DoubleArray,
        triangles: IntArray,
        margin: Double,
        limit: Int = 1,
    ): Int {
        val n = triangles.size / 3
        val order = (0 until n).sortedBy { minCoordinate(vertices, triangles, it, 0) }
        var found = 0
        for (oi in order.indices) {
            val i = order[oi]
            val iMaxX = maxCoordinate(vertices, triangles, i, 0)
            for (oj in oi + 1 until n) {
                val j = order[oj]
                if (minCoordinate(vertices, triangles, j, 0) > iMaxX + margin) break
                if (apart(vertices, triangles, i, j, margin) || sharesVertex(triangles, i, j)) continue
                if (intersect(vertices, triangles, i, j, margin)) {
                    found++
                    if (found >= limit) return found
                }
            }
        }
        return found
    }

    private fun minCoordinate(
        v: DoubleArray,
        t: IntArray,
        tri: Int,
        axis: Int,
    ) = min(v[3 * t[3 * tri] + axis], min(v[3 * t[3 * tri + 1] + axis], v[3 * t[3 * tri + 2] + axis]))

    private fun maxCoordinate(
        v: DoubleArray,
        t: IntArray,
        tri: Int,
        axis: Int,
    ) = max(v[3 * t[3 * tri] + axis], max(v[3 * t[3 * tri + 1] + axis], v[3 * t[3 * tri + 2] + axis]))

    private fun apart(
        v: DoubleArray,
        t: IntArray,
        i: Int,
        j: Int,
        margin: Double,
    ): Boolean {
        for (axis in 0..2) {
            if (minCoordinate(v, t, j, axis) > maxCoordinate(v, t, i, axis) + margin ||
                maxCoordinate(v, t, j, axis) < minCoordinate(v, t, i, axis) - margin
            ) {
                return true
            }
        }
        return false
    }

    private fun sharesVertex(
        t: IntArray,
        i: Int,
        j: Int,
    ): Boolean {
        for (a in 0..2) for (b in 0..2) if (t[3 * i + a] == t[3 * j + b]) return true
        return false
    }

    private fun intersect(
        v: DoubleArray,
        t: IntArray,
        i: Int,
        j: Int,
        margin: Double,
    ): Boolean {
        for (k in 0..2) {
            if (pierces(v, t[3 * i + k], t[3 * i + (k + 1) % 3], t, j, margin)) return true
            if (pierces(v, t[3 * j + k], t[3 * j + (k + 1) % 3], t, i, margin)) return true
        }
        return false
    }

    /** Does the segment a-b cross the interior of triangle [tri] (with [margin] to its edges and its plane)? */
    private fun pierces(
        v: DoubleArray,
        a: Int,
        b: Int,
        t: IntArray,
        tri: Int,
        margin: Double,
    ): Boolean {
        val p0 = t[3 * tri] * 3
        val p1 = t[3 * tri + 1] * 3
        val p2 = t[3 * tri + 2] * 3
        val e1 = doubleArrayOf(v[p1] - v[p0], v[p1 + 1] - v[p0 + 1], v[p1 + 2] - v[p0 + 2])
        val e2 = doubleArrayOf(v[p2] - v[p0], v[p2 + 1] - v[p0 + 1], v[p2 + 2] - v[p0 + 2])
        val n = cross(e1, e2)
        val length = sqrt(dot(n, n))
        if (length < 1e-18) return false
        for (k in 0..2) n[k] /= length
        val da = n[0] * (v[3 * a] - v[p0]) + n[1] * (v[3 * a + 1] - v[p0 + 1]) + n[2] * (v[3 * a + 2] - v[p0 + 2])
        val db = n[0] * (v[3 * b] - v[p0]) + n[1] * (v[3 * b + 1] - v[p0 + 1]) + n[2] * (v[3 * b + 2] - v[p0 + 2])
        if (!((da > margin && db < -margin) || (da < -margin && db > margin))) return false
        val s = da / (da - db)
        val q = DoubleArray(3) { v[3 * a + it] + s * (v[3 * b + it] - v[3 * a + it]) }
        val corners = intArrayOf(p0, p1, p2)
        for (k in 0..2) {
            val from = corners[k]
            val to = corners[(k + 1) % 3]
            val edge = doubleArrayOf(v[to] - v[from], v[to + 1] - v[from + 1], v[to + 2] - v[from + 2])
            val rel = doubleArrayOf(q[0] - v[from], q[1] - v[from + 1], q[2] - v[from + 2])
            if (dot(cross(edge, rel), n) < margin * sqrt(dot(edge, edge))) return false
        }
        return true
    }

    private fun cross(
        a: DoubleArray,
        b: DoubleArray,
    ) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    private fun dot(
        a: DoubleArray,
        b: DoubleArray,
    ) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    /** Largest absolute difference of a coordinate list, used to scale tolerances. */
    fun diagonal(vertices: DoubleArray): Double {
        if (vertices.isEmpty()) return 1.0
        val lo = DoubleArray(3) { Double.MAX_VALUE }
        val hi = DoubleArray(3) { -Double.MAX_VALUE }
        for (i in vertices.indices) {
            lo[i % 3] = min(lo[i % 3], vertices[i])
            hi[i % 3] = max(hi[i % 3], vertices[i])
        }
        return max(1e-6, sqrt((0..2).sumOf { abs(hi[it] - lo[it]).let { d -> d * d } }))
    }
}
