package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.sketch.SketchCurve
import dev.kstep.sketch.SolvedSketch
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21Writer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Writes the curves of a solved sketch as AP242 wireframe geometry into ONE ISO 10303-21 file (ADR-0116): lines,
 * circles and arcs on the plane z = 0 of the part, collected in a `GEOMETRIC_CURVE_SET` inside a
 * `GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION` that hangs off the given product definition through
 * `PRODUCT_DEFINITION_SHAPE` + `SHAPE_DEFINITION_REPRESENTATION`, the same way [Ap242ShapeExporter] attaches a solid.
 * Pure Kotlin: no native bridge is needed to export; only solving the sketch needs one. Constraints, construction
 * geometry and stand-alone points are not exported.
 */
object Ap242SketchExporter {
    /** Same schema identifier as [Ap242ShapeExporter.AP242_SCHEMA_IDENTIFIER]. */
    const val AP242_SCHEMA_IDENTIFIER: String = Ap242ShapeExporter.AP242_SCHEMA_IDENTIFIER

    /** At most this many curves per file (each costs at most six instances). */
    const val MAX_CURVES: Int = 10_000

    /** Largest accepted magnitude of a coordinate or radius (same cap as the interactive drag target). */
    const val MAX_MAGNITUDE: Double = 1e7

    private const val MIN_LENGTH = 1e-9
    private const val ON_CIRCLE_TOLERANCE = 1e-6

    /** Exports [assignment]; see the class comment. @throws SketchExportException for numbers that must not be written. */
    fun export(
        header: Part21Header,
        assignment: SketchAssignment,
    ): String {
        validate(assignment.curves)
        val pd = assignment.productDefinition
        val structure = Part21Writer.emit(listOf<Any>(pd), startId = 1)
        val ids = IdAllocator(structure.nextId)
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

        val curveIds = ArrayList<Int>(assignment.curves.size)
        for (curve in assignment.curves) {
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

        val productDefinitionShape = ids.next()
        val shapeDefinitionRepresentation = ids.next()
        val applicationProtocol = ids.next()
        val category = ids.next()
        val bridge = mutableListOf<Part21EntityInstance>()
        bridge +=
            Ap242ShapeBridgeEntities.productDefinitionShape(
                productDefinitionShape,
                assignment.shapeName,
                structure.idOf(pd),
            )
        bridge +=
            Ap242ShapeBridgeEntities.shapeDefinitionRepresentation(
                shapeDefinitionRepresentation,
                productDefinitionShape,
                representation,
            )
        bridge +=
            Ap242ShapeBridgeEntities.applicationProtocolDefinition(
                applicationProtocol,
                structure.idOf(pd.frameOfReference.frameOfReference),
            )
        bridge +=
            Ap242ShapeBridgeEntities.productRelatedProductCategory(category, structure.idOf(pd.formation.ofProduct))

        val merged = Part21Document.concat(Part21Document(header, structure.instances), geometry, bridge)
        return merged.copy(header = header.copy(schemaIdentifiers = listOf(AP242_SCHEMA_IDENTIFIER))).render()
    }

    /** Exports the curves of [solved] for [productDefinition]. */
    fun export(
        header: Part21Header,
        productDefinition: ProductDefinition,
        solved: SolvedSketch,
        shapeName: String = "",
    ): String = export(header, SketchAssignment(productDefinition, solved.curves(), shapeName))

    /**
     * [export] plus writing the result to [target] (parent directories are created); nothing is written when the export
     * fails. Returns the absolute, normalized path.
     */
    fun exportToFile(
        header: Part21Header,
        assignment: SketchAssignment,
        target: Path,
    ): Path {
        val text = export(header, assignment)
        val absolute = target.toAbsolutePath().normalize()
        Files.createDirectories(absolute.parent)
        Files.writeString(absolute, text)
        return absolute
    }

    private class IdAllocator(
        private var next: Int,
    ) {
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

    private fun validate(curves: List<SketchCurve>) {
        if (curves.isEmpty()) {
            throw SketchExportException(
                SketchExportErrorKind.EMPTY,
                "the sketch has no curve to export",
            )
        }
        if (curves.size > MAX_CURVES) {
            throw SketchExportException(
                SketchExportErrorKind.LIMIT_EXCEEDED,
                "too many curves: ${curves.size} (limit $MAX_CURVES)",
            )
        }
        curves.forEachIndexed { index, curve ->
            when (curve) {
                is SketchCurve.Line -> {
                    val who = "curve $index (line)"
                    numbers(who, curve.start.x, curve.start.y, curve.end.x, curve.end.y)
                    if (hypot(curve.end.x - curve.start.x, curve.end.y - curve.start.y) < MIN_LENGTH) {
                        degenerate("$who has zero length")
                    }
                }
                is SketchCurve.Circle -> {
                    val who = "curve $index (circle)"
                    numbers(who, curve.center.x, curve.center.y, curve.radius)
                    radius(who, curve.radius)
                }
                is SketchCurve.Arc -> {
                    val who = "curve $index (arc)"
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
        if (values.any { abs(it) > MAX_MAGNITUDE }) {
            throw SketchExportException(
                SketchExportErrorKind.OUT_OF_RANGE,
                "$who has a coordinate or radius above the limit of $MAX_MAGNITUDE",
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
