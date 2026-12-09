package dev.kstep.shape

import dev.kstep.sketch.SketchCurve
import dev.kstep.step21.Part21EntityInstance
import kotlin.math.abs
import kotlin.math.hypot

/** The wireframe entities of ONE sketch (ADR-0116, ADR-0132): [instances] and the id of the wireframe representation. */
internal class SketchGeometryBlock(
    val instances: List<Part21EntityInstance>,
    val representationId: Int,
)

/** Hands out consecutive instance ids; an overflow is a [SketchExportErrorKind.LIMIT_EXCEEDED] refusal. */
internal class SketchIdAllocator(
    private var next: Int,
) {
    /** The id the next [next] call returns. */
    val peek: Int get() = next

    fun next(): Int {
        val id = next
        next =
            try {
                Math.addExact(next, 1)
            } catch (e: ArithmeticException) {
                throw SketchExportException(
                    SketchExportErrorKind.LIMIT_EXCEEDED,
                    "instance id allocation overflowed",
                    cause = e,
                )
            }
        return id
    }
}

/**
 * Number checks and entity construction for ONE sketch, shared by [Ap242SketchExporter] (sketch only) and
 * [Ap242ShapeExporter] (sketches next to solids, ADR-0132). Pure Kotlin.
 */
internal object Ap242SketchGeometry {
    private const val MIN_LENGTH = 1e-9
    private const val ON_CIRCLE_TOLERANCE = 1e-6

    /**
     * Builds the wireframe block of [curves] with ids taken from [ids] (origin, +z, +x, part axis, the curves, the
     * curve set, the unit context, the representation, in that order). [curves] must have passed [validate].
     */
    fun build(
        curves: List<SketchCurve>,
        ids: SketchIdAllocator,
    ): SketchGeometryBlock {
        val geometry = mutableListOf<Part21EntityInstance>()

        // shared helpers: origin, +z, +x, the part's own axis placement
        val origin = ids.next()
        val zDir = ids.next()
        val xDir = ids.next()
        val partAxis = ids.next()
        geometry += Ap242SketchEntities.cartesianPoint(origin, 0.0, 0.0)
        geometry += Ap242SketchEntities.direction(zDir, 0.0, 0.0, 1.0)
        geometry += Ap242SketchEntities.direction(xDir, 1.0, 0.0, 0.0)
        geometry += Ap242SketchEntities.axis2Placement3d(partAxis, origin, zDir, xDir)

        val curveIds = ArrayList<Int>(curves.size)
        for (curve in curves) {
            when (curve) {
                is SketchCurve.Line -> {
                    val dx = curve.end.x - curve.start.x
                    val dy = curve.end.y - curve.start.y
                    val length = hypot(dx, dy)
                    val point = ids.next()
                    val dir = ids.next()
                    val vec = ids.next()
                    val line = ids.next()
                    val trimmed = ids.next()
                    geometry += Ap242SketchEntities.cartesianPoint(point, curve.start.x, curve.start.y)
                    geometry += Ap242SketchEntities.direction(dir, dx / length, dy / length)
                    // magnitude 1: a LINE is point + t * vector, so the trim parameters below are lengths
                    geometry += Ap242SketchEntities.vector(vec, dir, 1.0)
                    geometry += Ap242SketchEntities.line(line, point, vec)
                    geometry += Ap242SketchEntities.trimmedLineByParameter(trimmed, line, length)
                    curveIds += trimmed
                }
                is SketchCurve.Circle -> {
                    val centre = ids.next()
                    val placement = ids.next()
                    val circle = ids.next()
                    geometry += Ap242SketchEntities.cartesianPoint(centre, curve.center.x, curve.center.y)
                    geometry += Ap242SketchEntities.axis2Placement3d(placement, centre, zDir, xDir)
                    geometry += Ap242SketchEntities.circle(circle, placement, curve.radius)
                    curveIds += circle
                }
                is SketchCurve.Arc -> {
                    val centre = ids.next()
                    val placement = ids.next()
                    val circle = ids.next()
                    val startPoint = ids.next()
                    val endPoint = ids.next()
                    val trimmed = ids.next()
                    geometry += Ap242SketchEntities.cartesianPoint(centre, curve.center.x, curve.center.y)
                    geometry += Ap242SketchEntities.axis2Placement3d(placement, centre, zDir, xDir)
                    geometry += Ap242SketchEntities.circle(circle, placement, curve.radius)
                    geometry += Ap242SketchEntities.cartesianPoint(startPoint, curve.start.x, curve.start.y)
                    geometry += Ap242SketchEntities.cartesianPoint(endPoint, curve.end.x, curve.end.y)
                    geometry +=
                        Ap242SketchEntities.trimmedCurveByPoints(trimmed, circle, startPoint, endPoint, curve.ccw)
                    curveIds += trimmed
                }
            }
        }
        val curveSet = ids.next()
        geometry += Ap242SketchEntities.geometricCurveSet(curveSet, curveIds)
        val contextFirst = ids.next()
        repeat(Ap242SketchEntities.UNIT_CONTEXT_INSTANCES - 1) { ids.next() }
        val contextId = contextFirst + Ap242SketchEntities.UNIT_CONTEXT_INSTANCES - 1
        geometry += Ap242SketchEntities.unitContext(contextFirst)
        val representation = ids.next()
        geometry += Ap242SketchEntities.wireframeRepresentation(representation, listOf(partAxis, curveSet), contextId)
        return SketchGeometryBlock(geometry, representation)
    }

    /**
     * Refuses numbers that must not be written. [label] is prepended to every message: empty for a single sketch (so
     * its messages stay unchanged), `"sketch N: "` when several sketches are exported.
     */
    fun validate(
        curves: List<SketchCurve>,
        label: String = "",
    ) {
        if (curves.isEmpty()) {
            throw SketchExportException(
                SketchExportErrorKind.EMPTY,
                "${label}the sketch has no curve to export",
            )
        }
        if (curves.size > Ap242SketchExporter.MAX_CURVES) {
            throw SketchExportException(
                SketchExportErrorKind.LIMIT_EXCEEDED,
                "${label}too many curves: ${curves.size} (limit ${Ap242SketchExporter.MAX_CURVES})",
            )
        }
        curves.forEachIndexed { index, curve ->
            when (curve) {
                is SketchCurve.Line -> {
                    val who = "${label}curve $index (line)"
                    numbers(who, curve.start.x, curve.start.y, curve.end.x, curve.end.y)
                    if (hypot(curve.end.x - curve.start.x, curve.end.y - curve.start.y) < MIN_LENGTH) {
                        degenerate("$who has zero length")
                    }
                }
                is SketchCurve.Circle -> {
                    val who = "${label}curve $index (circle)"
                    numbers(who, curve.center.x, curve.center.y, curve.radius)
                    radius(who, curve.radius)
                }
                is SketchCurve.Arc -> {
                    val who = "${label}curve $index (arc)"
                    numbers(
                        who,
                        curve.center.x,
                        curve.center.y,
                        curve.start.x,
                        curve.start.y,
                        curve.end.x,
                        curve.end.y,
                        curve.radius,
                    )
                    radius(who, curve.radius)
                    val tolerance = ON_CIRCLE_TOLERANCE * maxOf(1.0, curve.radius)
                    val ds = hypot(curve.start.x - curve.center.x, curve.start.y - curve.center.y)
                    val de = hypot(curve.end.x - curve.center.x, curve.end.y - curve.center.y)
                    if (abs(ds - curve.radius) > tolerance) degenerate("$who: the start point is not on the circle")
                    if (abs(de - curve.radius) > tolerance) degenerate("$who: the end point is not on the circle")
                    if (hypot(curve.end.x - curve.start.x, curve.end.y - curve.start.y) < MIN_LENGTH) {
                        degenerate("$who: start and end coincide (use a circle for a full turn)")
                    }
                }
            }
        }
    }

    private fun numbers(
        who: String,
        vararg values: Double,
    ) {
        if (values.any { !it.isFinite() }) {
            throw SketchExportException(SketchExportErrorKind.NON_FINITE, "$who has a non-finite coordinate or radius")
        }
        if (values.any { abs(it) > Ap242SketchExporter.MAX_MAGNITUDE }) {
            throw SketchExportException(
                SketchExportErrorKind.OUT_OF_RANGE,
                "$who has a coordinate or radius above the limit of ${Ap242SketchExporter.MAX_MAGNITUDE}",
            )
        }
    }

    private fun radius(
        who: String,
        value: Double,
    ) {
        if (value <= 0.0) {
            throw SketchExportException(SketchExportErrorKind.OUT_OF_RANGE, "$who has a radius that is not positive")
        }
        if (value < MIN_LENGTH) degenerate("$who has a vanishing radius")
    }

    private fun degenerate(message: String): Nothing =
        throw SketchExportException(SketchExportErrorKind.DEGENERATE, message)
}
