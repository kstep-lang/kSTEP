package dev.kstep.geometry

import dev.kstep.geometry.select.Point3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin validation of sweep and loft inputs (ADR-0108). Runs BEFORE any availability check or native call.
 * The native bridge re-checks the crash- and cost-relevant rules independently.
 */
internal object SweepLoftValidation {
    private const val CONTINUITY = 1e-7
    private const val START_Z_TOLERANCE = 1e-9
    private const val BOUND_SLACK = 1e-9
    private const val COLLINEAR_SINE = 1e-9
    private const val MIN_ARC_SAMPLES = 32

    /** A path segment with its derived geometry. */
    class Piece(
        val start: V,
        val end: V,
        val startTangent: V,
        val endTangent: V,
        val length: Double,
        /** Arc radius, or null for a line. */
        val radius: Double?,
        /** Point at parameter t in 0..1. */
        val at: (Double) -> V,
    )

    class V(
        val x: Double,
        val y: Double,
        val z: Double,
    ) {
        operator fun plus(o: V) = V(x + o.x, y + o.y, z + o.z)

        operator fun minus(o: V) = V(x - o.x, y - o.y, z - o.z)

        operator fun times(f: Double) = V(x * f, y * f, z * f)

        fun dot(o: V) = x * o.x + y * o.y + z * o.z

        fun cross(o: V) = V(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)

        fun norm() = sqrt(dot(this))

        fun unit() = this * (1.0 / norm())
    }

    private fun v(p: Point3) = V(p.x, p.y, p.z)

    private fun finitePoint(
        what: String,
        p: Point3,
    ) {
        require(p.x.isFinite() && p.y.isFinite() && p.z.isFinite()) {
            "$what must be finite, got (${p.x}, ${p.y}, ${p.z})"
        }
        val bound = OcctKernel.MAX_ABS_COORDINATE
        require(abs(p.x) <= bound && abs(p.y) <= bound && abs(p.z) <= bound) {
            "$what must be within +/-$bound, got (${p.x}, ${p.y}, ${p.z})"
        }
    }

    /** The path as [Piece]s; checks the segment count, the coordinates and that every segment is non-degenerate. */
    fun pieces(path: SweepPath): List<Piece> {
        require(path.segments.size in 1..OcctKernel.MAX_SWEEP_PATH_SEGMENTS) {
            "a sweep path must have between 1 and ${OcctKernel.MAX_SWEEP_PATH_SEGMENTS} segments, " +
                "got ${path.segments.size}"
        }
        finitePoint("path start", path.start)
        val min = OcctKernel.MIN_SWEEP_LOFT_FEATURE
        var from = v(path.start)
        return path.segments.mapIndexed { i, segment ->
            val where = "path segment $i"
            val a = from
            val piece =
                when (segment) {
                    is PathSegment.Line -> {
                        finitePoint("$where end", segment.end)
                        val b = v(segment.end)
                        val length = (b - a).norm()
                        require(length >= min) { "$where must be at least $min long, got $length" }
                        val t = (b - a).unit()
                        Piece(a, b, t, t, length, null) { a + (b - a) * it }
                    }
                    is PathSegment.Arc -> {
                        finitePoint("$where mid", segment.mid)
                        finitePoint("$where end", segment.end)
                        arc(where, a, v(segment.mid), v(segment.end))
                    }
                }
            from = piece.end
            piece
        }
    }

    private fun arc(
        where: String,
        a: V,
        m: V,
        b: V,
    ): Piece {
        val min = OcctKernel.MIN_SWEEP_LOFT_FEATURE
        val u = m - a
        val w = b - a
        require(w.norm() >= min && u.norm() >= CONTINUITY && (b - m).norm() >= CONTINUITY) {
            "$where arc points are too close (chord must be at least $min)"
        }
        val n = u.cross(w)
        require(n.norm() > COLLINEAR_SINE * u.norm() * w.norm()) { "$where is collinear, not an arc" }
        val center =
            a + (n.cross(u) * w.dot(w) + w.cross(n) * u.dot(u)) * (1.0 / (2.0 * n.dot(n)))
        val ra = a - center
        val radius = ra.norm()
        require(radius > OcctKernel.MIN_DIMENSION && radius <= OcctKernel.MAX_DIMENSION) {
            "$where radius must be within (${OcctKernel.MIN_DIMENSION}, ${OcctKernel.MAX_DIMENSION}], got $radius"
        }
        val axis = n.unit()
        val e1 = ra.unit()
        val e2 = axis.cross(e1)
        var angle = atan2((b - center).dot(e2), (b - center).dot(e1))
        if (angle <= 0.0) angle += 2.0 * PI
        val at = { t: Double -> center + (e1 * cos(angle * t) + e2 * sin(angle * t)) * radius }
        return Piece(a, b, e2, axis.cross((b - center).unit()), radius * angle, radius, at)
    }

    /** Rejects profile features small enough to crash OCCT (measured, ADR-0108). */
    private fun requireFeatureSize(
        what: String,
        loop: ProfileLoop,
    ) {
        val min = OcctKernel.MIN_SWEEP_LOFT_FEATURE
        loop.segments.forEachIndexed { s, seg ->
            val size =
                when (seg) {
                    is ProfileSegment.Circle -> seg.radius
                    else -> hypot(seg.endPoint().x - seg.startPoint().x, seg.endPoint().y - seg.startPoint().y)
                }
            require(size >= min) { "$what segment $s is smaller than $min (got $size)" }
        }
        if (loop.segments.size > 1) {
            val poly = RegionValidation.polygon(loop, dense = true)
            val perimeter =
                poly.indices.sumOf {
                    val p = poly[it]
                    val q = poly[(it + 1) % poly.size]
                    hypot(q.x - p.x, q.y - p.y)
                }
            val width = 2.0 * abs(RegionValidation.signedArea(poly)) / perimeter
            require(width >= min) { "$what is thinner than $min (mean width $width)" }
        }
    }

    /** Larger side of the bounding box of [loop]. */
    private fun extent(loop: ProfileLoop): Double {
        val p = RegionValidation.polygon(loop, dense = true)
        return max(p.maxOf { it.x } - p.minOf { it.x }, p.maxOf { it.y } - p.minOf { it.y })
    }

    fun validateSweep(
        region: ProfileRegion,
        path: SweepPath,
    ) {
        RegionValidation.validate(region)
        (listOf(region.outer) + region.holes).forEachIndexed { i, loop -> requireFeatureSize("loop $i", loop) }
        val pieces = pieces(path)
        val profileSegments = region.outer.segments.size + region.holes.sumOf { it.segments.size }
        val faces = profileSegments.toLong() * pieces.size
        require(faces <= OcctKernel.MAX_SWEEP_LATERAL_FACES) {
            "profile segments x path segments must be at most ${OcctKernel.MAX_SWEEP_LATERAL_FACES}, got $faces"
        }
        require(abs(path.start.z) <= START_Z_TOLERANCE) { "the path must start at z = 0, got ${path.start.z}" }
        requireTangents(pieces)
        requirePlanar(v(path.start), path, pieces)

        val samples = RegionValidation.polygon(region.outer, dense = true)
        val reach = samples.maxOf { hypot(it.x - path.start.x, it.y - path.start.y) }
        val halfExtent = extent(region.outer) / 2.0
        val minBend = reach * OcctKernel.SWEEP_BEND_CLEARANCE
        pieces.forEachIndexed { i, piece ->
            val r = piece.radius
            require(r == null || r >= minBend * (1.0 - BOUND_SLACK)) {
                "path segment $i bends too tightly: radius $r is below ${OcctKernel.SWEEP_BEND_CLEARANCE} x " +
                    "the profile reach $reach"
            }
        }
        val length = pieces.sumOf { it.length }
        require(length <= OcctKernel.MAX_DIMENSION) {
            "path length must be at most ${OcctKernel.MAX_DIMENSION}, got $length"
        }
        val maxLength = OcctKernel.MAX_SWEEP_SLENDERNESS * halfExtent
        require(length <= maxLength * (1.0 + BOUND_SLACK)) {
            "the sweep is too slender: path length $length exceeds ${OcctKernel.MAX_SWEEP_SLENDERNESS} x " +
                "the profile half extent $halfExtent"
        }
        requireNoSelfApproach(pieces, reach)
    }

    private fun requireTangents(pieces: List<Piece>) {
        val tolerance = OcctKernel.SWEEP_TANGENT_TOLERANCE

        fun parallel(
            a: V,
            b: V,
        ) = a.dot(b) > 0.0 && a.cross(b).norm() <= tolerance
        require(parallel(pieces.first().startTangent, V(0.0, 0.0, 1.0))) {
            "the path must start with tangent +Z"
        }
        for (i in 1 until pieces.size) {
            require(parallel(pieces[i - 1].endTangent, pieces[i].startTangent)) {
                "the path has a corner between segment ${i - 1} and $i (it must be tangent continuous)"
            }
        }
    }

    private fun requirePlanar(
        start: V,
        path: SweepPath,
        pieces: List<Piece>,
    ) {
        val points =
            path.segments.flatMapIndexed { i, s ->
                if (s is PathSegment.Arc) listOf(i to v(s.mid), i to v(s.end)) else listOf(i to pieces[i].end)
            }
        val extent = points.maxOf { (it.second - start).norm() }
        val tolerance = max(CONTINUITY, 1e-9 * extent)
        val first = points.firstOrNull { hypot(it.second.x - start.x, it.second.y - start.y) > tolerance } ?: return
        val l = hypot(first.second.x - start.x, first.second.y - start.y)
        val ux = (first.second.x - start.x) / l
        val uy = (first.second.y - start.y) / l
        points.forEach { (i, p) ->
            require(abs(ux * (p.y - start.y) - uy * (p.x - start.x)) <= tolerance) {
                "path segment $i leaves the plane of the path (only planar paths containing Z are supported)"
            }
        }
    }

    /** Conservative global check: far-apart parts of the path must stay more than two profile reaches apart. */
    private fun requireNoSelfApproach(
        pieces: List<Piece>,
        reach: Double,
    ) {
        val points = ArrayList<V>()
        val along = ArrayList<Double>()
        var offset = 0.0
        pieces.forEach { piece ->
            val bySpacing = ceil(piece.length / reach).toInt()
            val n = max(if (piece.radius == null) 1 else MIN_ARC_SAMPLES, bySpacing)
            for (k in 0..n) {
                val t = k.toDouble() / n
                points.add(piece.at(t))
                along.add(offset + piece.length * t)
            }
            offset += piece.length
        }
        for (i in points.indices) {
            for (j in i + 1 until points.size) {
                if (along[j] - along[i] > 4.0 * reach) {
                    require((points[j] - points[i]).norm() > 2.0 * reach) {
                        "the path comes too close to itself: parts ${along[i]} and ${along[j]} along the path are " +
                            "within twice the profile reach $reach"
                    }
                }
            }
        }
    }

    fun validateLoft(sections: List<LoftSection>) {
        require(sections.size in 2..OcctKernel.MAX_LOFT_SECTIONS) {
            "a loft needs between 2 and ${OcctKernel.MAX_LOFT_SECTIONS} sections, got ${sections.size}"
        }
        val counts = sections.map { it.loop.segments.size }
        require(counts.sumOf { it.toLong() } <= OcctKernel.MAX_LOFT_SEGMENTS) {
            "loft sections together may have at most ${OcctKernel.MAX_LOFT_SEGMENTS} segments, got ${counts.sum()}"
        }
        // OCCT splits edges until all sections match; with differing counts the sum is the upper bound.
        val perSpan = if (counts.distinct().size == 1) counts[0] else counts.sum()
        val faces = (sections.size - 1).toLong() * perSpan
        require(faces <= OcctKernel.MAX_LOFT_LATERAL_FACES) {
            "the loft may produce at most ${OcctKernel.MAX_LOFT_LATERAL_FACES} lateral faces, the estimate is $faces"
        }
        sections.forEachIndexed { i, s ->
            require(s.z.isFinite() && abs(s.z) <= OcctKernel.MAX_ABS_COORDINATE) {
                "section $i: z must be finite and within +/-${OcctKernel.MAX_ABS_COORDINATE}, got ${s.z}"
            }
            if (i > 0) {
                require(s.z - sections[i - 1].z >= OcctKernel.MIN_SWEEP_LOFT_FEATURE) {
                    "section $i: z must increase by at least ${OcctKernel.MIN_SWEEP_LOFT_FEATURE}, " +
                        "got ${sections[i - 1].z} then ${s.z}"
                }
            }
            try {
                RegionValidation.validate(ProfileRegion(s.loop))
                requireFeatureSize("loop 0", s.loop)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("section $i: ${e.message}", e)
            }
        }
        val extents = sections.map { extent(it.loop) }
        val smallest = extents.min()
        val ratio = extents.max() / smallest
        require(ratio <= OcctKernel.MAX_LOFT_SCALE_RATIO * (1.0 + BOUND_SLACK)) {
            "section sizes may differ by at most a factor of ${OcctKernel.MAX_LOFT_SCALE_RATIO}, got $ratio"
        }
        val centers =
            sections.map { s ->
                val p = RegionValidation.polygon(s.loop, dense = true)
                V((p.minOf { it.x } + p.maxOf { it.x }) / 2.0, (p.minOf { it.y } + p.maxOf { it.y }) / 2.0, s.z)
            }
        val span = (1 until centers.size).sumOf { (centers[it] - centers[it - 1]).norm() }
        require(span <= OcctKernel.MAX_LOFT_SLENDERNESS * smallest * (1.0 + BOUND_SLACK)) {
            "the loft is too slender: its length $span exceeds ${OcctKernel.MAX_LOFT_SLENDERNESS} x " +
                "the smallest section size $smallest"
        }
    }
}
