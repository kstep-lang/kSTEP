package dev.kstep.render.section

import dev.kstep.geometry.ColoredMesh
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

// The pure plane cut with caps (ADR-0155), shared by the desktop viewer and the section video (ADR-0230).

/** Why a cut part got no cap; a face is never invented (ADR-0155). Shared by desktop and video, not a stable API. */
enum class UncapReason {
    /** The cut outline is not closed: the surface has a gap. */
    OPEN_MESH,

    /** More than two outline segments meet, or the winding is not consistent. */
    NON_MANIFOLD,

    /** The outline crosses or touches itself. */
    SELF_INTERSECTING,

    /** The outline has more than [MAX_CAP_LOOP_VERTICES] points. */
    TOO_COMPLEX,

    /** Coordinates or the frame are not finite or have no size: the part is not cut at all. */
    NOT_FINITE,
}

/** Shared by desktop and video, not a stable API. */
const val MAX_CAP_LOOP_VERTICES = 20_000

/** Bit of a cap triangle in the flags of a cut; bits 1..3 mark its edges 0..2 as cap boundary. */
const val CAP_FLAG = 1

/** The weld distance as a fraction of the diagonal of the model. */
const val WELD_TOLERANCE = 1e-7

private const val VALUES = 9
private const val WELD_CELL_FACTOR = 4.0
private const val CHECK_TRIANGLES = 65_536

/**
 * One cutting plane: keeps `sign * (n . p - d) <= 0`. With [axis] 0..2 the normal is that unit vector, so the cut stays
 * the exact comparison of one coordinate; with -1 it is free, perpendicular to the axis [along]. Only a [capped] plane
 * closes the outline it leaves.
 *
 * Shared by desktop and video, not a stable API.
 */
class Plane(
    val nx: Double,
    val ny: Double,
    val nz: Double,
    val d: Double,
    val sign: Double,
    val axis: Int,
    val along: Int = -1,
    val capped: Boolean = true,
) {
    fun distance(
        c: DoubleArray,
        o: Int,
    ): Double =
        if (axis >= 0) {
            sign * (c[o + axis] - d)
        } else {
            sign * (nx * c[o] + ny * c[o + 1] + nz * c[o + 2] - d)
        }

    /** The same plane that never gets a cap. */
    fun open() = Plane(nx, ny, nz, d, sign, axis, along, capped = false)

    companion object {
        fun across(
            axis: Int,
            at: Double,
            sign: Double,
        ) = Plane(
            if (axis == 0) 1.0 else 0.0,
            if (axis == 1) 1.0 else 0.0,
            if (axis == 2) 1.0 else 0.0,
            at,
            sign,
            axis,
        )
    }
}

/** A growing list of doubles. Shared by desktop and video, not a stable API. */
class Doubles(
    capacity: Int = 16,
) {
    var data = DoubleArray(capacity)
    var size = 0

    fun add(v: Double) {
        if (size == data.size) data = data.copyOf(max(16, size * 2))
        data[size++] = v
    }

    fun add3(
        source: DoubleArray,
        from: Int,
    ) {
        add(source[from])
        add(source[from + 1])
        add(source[from + 2])
    }

    fun toArray(): DoubleArray = data.copyOf(size)
}

/** A growing list of ints. Shared by desktop and video, not a stable API. */
class Ints(
    capacity: Int = 16,
) {
    var data = IntArray(capacity)
    var size = 0

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(max(16, size * 2))
        data[size++] = v
    }
}

/**
 * A triangle set in the making: corner values per triangle, its source triangle, flags and welded point ids.
 * Shared by desktop and video, not a stable API.
 */
class Soup(
    withNormals: Boolean,
) {
    val corners = Doubles()
    val normals: Doubles? = if (withNormals) Doubles() else null
    val source = Ints()
    val flags = Ints()
    val ids = Ints()
    val count: Int get() = source.size

    /** Appends the triangles of [other], without its point ids. */
    fun addTriangles(other: Soup) {
        for (i in 0 until other.corners.size) corners.add(other.corners.data[i])
        other.normals?.let { n -> for (i in 0 until n.size) normals!!.add(n.data[i]) }
        for (t in 0 until other.count) {
            source.add(other.source.data[t])
            flags.add(other.flags.data[t])
        }
    }

    /** A copy that can be cut again. */
    fun copy(): Soup {
        val out = Soup(normals != null)
        out.addTriangles(this)
        for (i in 0 until ids.size) out.ids.add(ids.data[i])
        return out
    }
}

private class Vertex(
    val id: Int,
    val values: DoubleArray,
    val offset: Int,
    val normals: DoubleArray?,
    /** Whether the edge from this polygon point to the next one is a cap boundary. */
    var edge: Boolean,
)

/** The triangles [first] until [first] + [count] of [mesh] as an uncut [Soup]. Shared, not a stable API. */
fun soupOf(
    mesh: ColoredMesh,
    first: Int,
    count: Int,
    checkCancelled: () -> Unit,
): Soup {
    val c = mesh.mesh.coordinates
    val n = mesh.mesh.vertexNormals
    val soup = Soup(n != null)
    for (t in first until first + count) {
        if (t % CHECK_TRIANGLES == CHECK_TRIANGLES - 1) checkCancelled()
        for (k in 0 until 3) {
            soup.corners.add3(c, t * VALUES + k * 3)
            if (n != null) soup.normals!!.add3(n, t * VALUES + k * 3)
        }
        soup.source.add(t)
        soup.flags.add(0)
    }
    return soup
}

/** The diagonal of the box, without overflow; 0.0 when the box has no usable size. Shared, not a stable API. */
fun frameDiagonal(
    min: DoubleArray,
    max: DoubleArray,
): Double {
    val sizes = DoubleArray(3) { max[it] - min[it] }
    val largest = max(sizes[0], max(sizes[1], sizes[2]))
    return if (largest > 0.0 && largest.isFinite()) {
        largest * sqrt(sizes.sumOf { (it / largest) * (it / largest) })
    } else {
        0.0
    }
}

/**
 * Cuts one part. Points are welded once, so that every later step works on ids instead of coordinates. [origin] is
 * the lowest corner of the model; the weld cells start there.
 * Shared by desktop and video, not a stable API.
 */
class Cutter(
    private val origin: DoubleArray,
    private val tolerance: Double,
    private val checkCancelled: () -> Unit,
    /** The points of an input that is welded already, or `null`. */
    welded: DoubleArray? = null,
) {
    var failure: UncapReason? = null
        private set

    private val points = Doubles()
    private val isWelded = welded != null

    init {
        welded?.forEach(points::add)
    }

    /** The points so far; after [weld] the ones the ids of the soup refer to. */
    fun points(): DoubleArray = points.toArray()

    private data class Cell(
        val x: Long,
        val y: Long,
        val z: Long,
    )

    private fun newPoint(
        x: Double,
        y: Double,
        z: Double,
    ): Int {
        points.add(x)
        points.add(y)
        points.add(z)
        return points.size / 3 - 1
    }

    /** One id for all corners closer than the tolerance. */
    fun weld(soup: Soup) {
        val size = tolerance * WELD_CELL_FACTOR
        val cells = HashMap<Cell, Ints>()
        val c = soup.corners.data
        val candidates = Array(3) { LongArray(2) }
        val choices = IntArray(3)
        for (corner in 0 until soup.count * 3) {
            if (corner % CHECK_TRIANGLES == CHECK_TRIANGLES - 1) checkCancelled()
            val o = corner * 3
            for (a in 0 until 3) {
                val position = (c[o + a] - origin[a]) / size
                val base = floor(position).toLong()
                candidates[a][0] = base
                choices[a] = 1
                val within = position - floor(position)
                if (within * WELD_CELL_FACTOR < 1.0) {
                    candidates[a][1] = base - 1
                    choices[a] = 2
                } else if ((1.0 - within) * WELD_CELL_FACTOR < 1.0) {
                    candidates[a][1] = base + 1
                    choices[a] = 2
                }
            }
            var found = -1
            search@ for (i in 0 until choices[0]) {
                for (j in 0 until choices[1]) {
                    for (k in 0 until choices[2]) {
                        val bucket = cells[Cell(candidates[0][i], candidates[1][j], candidates[2][k])] ?: continue
                        for (b in 0 until bucket.size) {
                            val id = bucket.data[b]
                            if (abs(points.data[id * 3] - c[o]) <= tolerance &&
                                abs(points.data[id * 3 + 1] - c[o + 1]) <= tolerance &&
                                abs(points.data[id * 3 + 2] - c[o + 2]) <= tolerance
                            ) {
                                found = id
                                break@search
                            }
                        }
                    }
                }
            }
            if (found < 0) {
                found = newPoint(c[o], c[o + 1], c[o + 2])
                cells.getOrPut(Cell(candidates[0][0], candidates[1][0], candidates[2][0])) { Ints(2) }.add(found)
            }
            soup.ids.add(found)
        }
    }

    fun cut(
        input: Soup,
        planes: List<Plane>,
    ): Soup {
        var soup = input
        var welded = isWelded
        for (plane in planes) {
            checkCancelled()
            var low = Double.POSITIVE_INFINITY
            var high = Double.NEGATIVE_INFINITY
            for (i in 0 until soup.corners.size step 3) {
                val d = plane.distance(soup.corners.data, i)
                low = minOf(low, d)
                high = maxOf(high, d)
            }
            // wholly on the kept side: nothing to do; wholly removed: nothing is left
            if (high < -tolerance) continue
            if (low > tolerance) return Soup(soup.normals != null)
            if (!welded) {
                weld(soup)
                welded = true
            }
            soup = clip(soup, plane)
            if (failure == null && plane.capped) cap(soup, plane)
        }
        return soup
    }

    private fun distance(
        id: Int,
        plane: Plane,
    ): Double = plane.distance(points.data, id * 3)

    private fun clip(
        soup: Soup,
        plane: Plane,
    ): Soup {
        val out = Soup(soup.normals != null)
        val crossings = HashMap<Long, Int>()
        for (t in 0 until soup.count) {
            if (t % CHECK_TRIANGLES == CHECK_TRIANGLES - 1) checkCancelled()
            val ids = IntArray(3) { soup.ids.data[t * 3 + it] }
            val d = DoubleArray(3) { distance(ids[it], plane) }
            val removed = d.count { it > tolerance }
            if (removed == 0) {
                // a face in the plane stays only when the body behind it stays, so that no face is drawn twice
                if (d.all { it >= -tolerance } && !facesRemovedSide(soup, t, plane)) continue
                keep(soup, t, out)
            } else if (d.any { it < -tolerance }) {
                split(soup, t, plane, ids, d, crossings, out)
            }
        }
        return out
    }

    private fun facesRemovedSide(
        soup: Soup,
        t: Int,
        plane: Plane,
    ): Boolean {
        val c = soup.corners.data
        val o = t * VALUES
        val e = DoubleArray(3) { c[o + 3 + it] - c[o + it] }
        val f = DoubleArray(3) { c[o + 6 + it] - c[o + it] }
        if (plane.axis >= 0) {
            val a = (plane.axis + 1) % 3
            val b = (plane.axis + 2) % 3
            return plane.sign * (e[a] * f[b] - e[b] * f[a]) > 0.0
        }
        val dot =
            plane.nx * (e[1] * f[2] - e[2] * f[1]) +
                plane.ny * (e[2] * f[0] - e[0] * f[2]) +
                plane.nz * (e[0] * f[1] - e[1] * f[0])
        return plane.sign * dot > 0.0
    }

    private fun keep(
        soup: Soup,
        t: Int,
        out: Soup,
    ) {
        for (k in 0 until VALUES) out.corners.add(soup.corners.data[t * VALUES + k])
        soup.normals?.let { n -> for (k in 0 until VALUES) out.normals!!.add(n.data[t * VALUES + k]) }
        for (k in 0 until 3) out.ids.add(soup.ids.data[t * 3 + k])
        out.source.add(soup.source.data[t])
        out.flags.add(soup.flags.data[t])
    }

    @Suppress("LongParameterList")
    private fun split(
        soup: Soup,
        t: Int,
        plane: Plane,
        ids: IntArray,
        d: DoubleArray,
        crossings: HashMap<Long, Int>,
        out: Soup,
    ) {
        val flags = soup.flags.data[t]
        val isCap = flags and CAP_FLAG != 0
        val polygon = ArrayList<Vertex>(4)
        for (i in 0 until 3) {
            val j = (i + 1) % 3
            val outline = flags and (2 shl i) != 0
            val kept = d[i] <= tolerance
            if (kept) {
                val leaves = d[j] > tolerance
                // a point on the plane that leaves it: the next polygon edge lies in the plane
                val onPlane = d[i] >= -tolerance
                polygon +=
                    Vertex(
                        ids[i],
                        soup.corners.data.copyOfRange(t * VALUES + i * 3, t * VALUES + i * 3 + 3),
                        0,
                        soup.normals?.data?.copyOfRange(t * VALUES + i * 3, t * VALUES + i * 3 + 3),
                        if (leaves && onPlane) isCap else outline,
                    )
                if (leaves && !onPlane) polygon += crossing(soup, t, i, j, plane, ids, d, crossings, isCap)
            } else if (d[j] < -tolerance) {
                polygon += crossing(soup, t, i, j, plane, ids, d, crossings, outline)
            }
        }
        for (k in 1 until polygon.size - 1) {
            val corners = arrayOf(polygon[0], polygon[k], polygon[k + 1])
            for (v in corners) {
                out.corners.add3(v.values, v.offset)
                v.normals?.let { out.normals!!.add3(it, 0) }
                out.ids.add(v.id)
            }
            var bits = flags and CAP_FLAG
            if (k == 1 && polygon[0].edge) bits = bits or 2
            if (polygon[k].edge) bits = bits or 4
            if (k + 1 == polygon.size - 1 && polygon[k + 1].edge) bits = bits or 8
            out.source.add(soup.source.data[t])
            out.flags.add(bits)
        }
    }

    /** The point where the edge i-j crosses the plane: computed once per welded edge, so neighbours agree exactly. */
    @Suppress("LongParameterList")
    private fun crossing(
        soup: Soup,
        t: Int,
        i: Int,
        j: Int,
        plane: Plane,
        ids: IntArray,
        d: DoubleArray,
        crossings: HashMap<Long, Int>,
        edge: Boolean,
    ): Vertex {
        var low = minOf(ids[i], ids[j])
        var high = maxOf(ids[i], ids[j])
        val id =
            crossings.getOrPut(edgeKey(low, high)) {
                // a free plane is shared by two pieces whose ids differ: order the ends by place, not by id
                if (plane.axis < 0 && before(high, low)) low = high.also { high = low }
                val dl = distance(low, plane)
                val dh = distance(high, plane)
                val s = dl / (dl - dh)
                val p = DoubleArray(3) { points.data[low * 3 + it] * (1.0 - s) + points.data[high * 3 + it] * s }
                if (plane.axis >= 0) p[plane.axis] = plane.d
                newPoint(p[0], p[1], p[2])
            }
        val values = points.data.copyOfRange(id * 3, id * 3 + 3)
        val normals =
            soup.normals?.let { n ->
                val s = d[i] / (d[i] - d[j])
                val a = t * VALUES + i * 3
                val b = t * VALUES + j * 3
                val mixed = DoubleArray(3) { n.data[a + it] * (1.0 - s) + n.data[b + it] * s }
                val length = sqrt(mixed.sumOf { it * it })
                if (length > 0.0 && length.isFinite()) {
                    DoubleArray(3) { mixed[it] / length }
                } else {
                    n.data.copyOfRange(a, a + 3)
                }
            }
        return Vertex(id, values, 0, normals, edge)
    }

    private fun before(
        a: Int,
        b: Int,
    ): Boolean {
        for (k in 0 until 3) {
            val x = points.data[a * 3 + k]
            val y = points.data[b * 3 + k]
            if (x != y) return x < y
        }
        return false
    }

    private fun edgeKey(
        low: Int,
        high: Int,
    ): Long = (low.toLong() shl Int.SIZE_BITS) or high.toLong()

    private class Segment {
        var net = 0
        var source = -1
    }

    /** Closes the outline that [plane] left in [soup]; on any doubt nothing is added and [failure] says why. */
    private fun cap(
        soup: Soup,
        plane: Plane,
    ) {
        checkCancelled()
        // the outline is every edge in the plane that the kept surface uses in one direction only
        val edges = LinkedHashMap<Long, Segment>()
        for (t in 0 until soup.count) {
            if (t % CHECK_TRIANGLES == CHECK_TRIANGLES - 1) checkCancelled()
            for (k in 0 until 3) {
                val a = soup.ids.data[t * 3 + k]
                val b = soup.ids.data[t * 3 + (k + 1) % 3]
                if (a == b || abs(distance(a, plane)) > tolerance || abs(distance(b, plane)) > tolerance) continue
                val segment = edges.getOrPut(edgeKey(minOf(a, b), maxOf(a, b))) { Segment() }
                segment.net += if (a < b) 1 else -1
                segment.source = soup.source.data[t]
            }
        }
        val outline = edges.entries.filter { it.value.net != 0 }
        if (outline.isEmpty()) return
        if (outline.size > MAX_CAP_LOOP_VERTICES) {
            failure = UncapReason.TOO_COMPLEX
            return
        }
        val next = LinkedHashMap<Int, Int>()
        val degree = HashMap<Int, Int>()
        val sourceOf = HashMap<Int, Int>()
        var inconsistent = false
        for ((key, segment) in outline) {
            val low = (key ushr Int.SIZE_BITS).toInt()
            val high = key.toInt()
            // the cap runs against the kept surface
            val a = if (segment.net > 0) high else low
            val b = if (segment.net > 0) low else high
            if (abs(segment.net) != 1 || next.put(a, b) != null) inconsistent = true
            degree.merge(a, 1, Int::plus)
            degree.merge(b, 1, Int::plus)
            sourceOf[a] = segment.source
        }
        if (degree.values.any { it > 2 }) {
            failure = UncapReason.NON_MANIFOLD
            return
        }
        if (degree.values.any { it < 2 }) {
            failure = UncapReason.OPEN_MESH
            return
        }
        if (inconsistent) {
            failure = UncapReason.NON_MANIFOLD
            return
        }
        triangulate(soup, plane, next, sourceOf)
    }

    /** The points in coordinates of the plane: `u x v` points towards the removed side. */
    private fun projected(
        ids: IntArray,
        plane: Plane,
    ): Pair<DoubleArray, DoubleArray> {
        if (plane.axis >= 0) {
            var first = (plane.axis + 1) % 3
            var second = (plane.axis + 2) % 3
            if (plane.sign < 0) first = second.also { second = first }
            return DoubleArray(ids.size) { points.data[ids[it] * 3 + first] } to
                DoubleArray(ids.size) { points.data[ids[it] * 3 + second] }
        }
        // v is the extrusion axis and u = v x m for the outward normal m, both in the plane
        val m = doubleArrayOf(plane.sign * plane.nx, plane.sign * plane.ny, plane.sign * plane.nz)
        val v = DoubleArray(3).also { it[plane.along] = 1.0 }
        val u =
            doubleArrayOf(
                v[1] * m[2] - v[2] * m[1],
                v[2] * m[0] - v[0] * m[2],
                v[0] * m[1] - v[1] * m[0],
            )

        fun dot(
            a: DoubleArray,
            id: Int,
        ) = a[0] * points.data[id * 3] + a[1] * points.data[id * 3 + 1] + a[2] * points.data[id * 3 + 2]
        return DoubleArray(ids.size) { dot(u, ids[it]) } to DoubleArray(ids.size) { dot(v, ids[it]) }
    }

    private fun triangulate(
        soup: Soup,
        plane: Plane,
        next: LinkedHashMap<Int, Int>,
        sourceOf: Map<Int, Int>,
    ) {
        val ids = next.keys.toIntArray()
        val local = HashMap<Int, Int>(ids.size * 2)
        for (i in ids.indices) local[ids[i]] = i
        val (u, v) = projected(ids, plane)
        val triangulator = CapTriangulator(u, v, checkCancelled)
        val visited = BooleanArray(ids.size)
        val loops = ArrayList<IntArray>()
        for (start in ids.indices) {
            if (visited[start]) continue
            val loop = Ints()
            var at = start
            while (!visited[at]) {
                visited[at] = true
                loop.add(at)
                at = local.getValue(next.getValue(ids[at]))
            }
            loops += loop.data.copyOf(loop.size)
        }
        if (loops.any { it.size < 3 } || triangulator.intersects(loops)) {
            failure = UncapReason.SELF_INTERSECTING
            return
        }
        val regions = triangulator.regions(loops)
        val triangles = ArrayList<IntArray>(regions.size)
        for (region in regions) {
            triangles +=
                triangulator.triangulate(region) ?: run {
                    failure = UncapReason.SELF_INTERSECTING
                    return
                }
        }
        val normal =
            if (plane.axis >= 0) {
                DoubleArray(3).also { it[plane.axis] = plane.sign }
            } else {
                doubleArrayOf(plane.sign * plane.nx, plane.sign * plane.ny, plane.sign * plane.nz)
            }
        for ((region, corners) in regions.zip(triangles)) {
            val source = sourceOf.getValue(ids[region.outer[0]])
            for (t in 0 until corners.size / 3) {
                var bits = CAP_FLAG
                for (k in 0 until 3) {
                    val id = ids[corners[t * 3 + k]]
                    val other = ids[corners[t * 3 + (k + 1) % 3]]
                    soup.corners.add3(points.data, id * 3)
                    soup.normals?.add3(normal, 0)
                    soup.ids.add(id)
                    if (next[id] == other || next[other] == id) bits = bits or (2 shl k)
                }
                soup.source.add(source)
                soup.flags.add(bits)
            }
        }
    }
}
