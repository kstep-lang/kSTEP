package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.sketch.SolvedSketch
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import dev.kstep.step21.Part21Writer
import java.nio.file.Files
import java.nio.file.Path

/**
 * Writes the curves of one or several solved sketches as AP242 wireframe geometry into ONE ISO 10303-21 file
 * (ADR-0116): lines,
 * circles and arcs on the plane z = 0 of the part, collected in a `GEOMETRIC_CURVE_SET` inside a
 * `GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION` that hangs off the given product definition through
 * `PRODUCT_DEFINITION_SHAPE` + `SHAPE_DEFINITION_REPRESENTATION`, the same way [Ap242ShapeExporter] attaches a solid.
 * Pure Kotlin: no native bridge is needed to export; only solving the sketch needs one. Constraints, construction
 * geometry and stand-alone points are not exported.
 *
 * Several sketches (ADR-0132, amends ADR-0130): each becomes ONE product of its own with its own wireframe
 * representation; the products sit next to the script roots in one file. Since ADR-0144 a sketch product can be placed
 * in an assembly and carry an opaque instance colour (opt-in, see [PlacedSketches]); without that nothing is placed.
 */
object Ap242SketchExporter {
    /** Same schema identifier as [Ap242ShapeExporter.AP242_SCHEMA_IDENTIFIER]. */
    const val AP242_SCHEMA_IDENTIFIER: String = Ap242ShapeExporter.AP242_SCHEMA_IDENTIFIER

    /** At most this many curves per sketch (each costs at most six instances). */
    const val MAX_CURVES: Int = 10_000

    /** At most this many sketches per file (ADR-0132; same cap as [Ap242ShapeExporter.MAX_SHAPES]). */
    const val MAX_SKETCHES: Int = 256

    /** At most this many curves over all sketches of one file (ADR-0132). */
    const val MAX_TOTAL_CURVES: Int = 50_000

    /** Largest accepted magnitude of a coordinate or radius (same cap as the interactive drag target). */
    const val MAX_MAGNITUDE: Double = 1e7

    /** Exports [assignment]; see the class comment. @throws SketchExportException for numbers that must not be written. */
    fun export(
        header: Part21Header,
        assignment: SketchAssignment,
    ): String = export(header, listOf<Any>(assignment.productDefinition), listOf(assignment))

    /**
     * Exports [sketches] together with the product structure of [roots] (ADR-0132). The emitted roots are [roots] plus
     * the product definitions of the sketches (deduplicated by identity, extra ones appended after [roots] in order).
     * One `APPLICATION_PROTOCOL_DEFINITION` and one `PRODUCT_RELATED_PRODUCT_CATEGORY` are written, for the first sketch.
     * With one sketch and no further roots the text is byte-identical to the single-sketch export of v0.8.0.
     *
     * @throws SketchExportException if there is no sketch, a limit is exceeded, one product definition is used by two
     *   sketches ([SketchExportErrorKind.DUPLICATE_PRODUCT]) or a number must not be written. Nothing is emitted then.
     */
    fun export(
        header: Part21Header,
        roots: List<Any>,
        sketches: List<SketchAssignment>,
    ): String = export(header, roots, sketches, emptyList(), emptyList())

    /**
     * [export] with placements and instance colours for sketch products (ADR-0144, amends ADR-0132). A sketch product is
     * "placed" when a [UsagePlacement] or a [UsageStyle] names a usage whose child is exactly that product definition
     * ([PlacedSketches]); only then the placement chain (`CONTEXT_DEPENDENT_SHAPE_REPRESENTATION`, ADR-0028) is written for it
     * and its usage may carry an opaque instance colour (a curve style on its curves, written after everything else).
     * If no placement or colour targets a sketch product, the output is byte-identical to the export without them
     * (the legacy leniency: unrelated entries are ignored here, the CLI reports them). If at least one does, every entry is
     * validated fail closed, like in [Ap242ShapeExporter].
     *
     * @throws ShapeExportException for a placement or colour that cannot be written (unknown child, placed twice, translucent
     *   colour, too many items, id overflow)
     * @throws SketchExportException as for the plain [export]
     */
    fun export(
        header: Part21Header,
        roots: List<Any>,
        sketches: List<SketchAssignment>,
        placements: List<UsagePlacement>,
        usageStyles: List<UsageStyle> = emptyList(),
    ): String {
        checkSketches(sketches)
        val placedPds = PlacedSketches.definitions(sketches, placements, usageStyles)
        val structure = Part21Writer.emit(roots + sketches.map { it.productDefinition }, startId = 1)
        val ids = SketchIdAllocator(structure.nextId)
        val geometry = mutableListOf<Part21EntityInstance>()
        val bridge = mutableListOf<Part21EntityInstance>()
        val representationOf = java.util.IdentityHashMap<Any, Int>()
        for (sketch in sketches) {
            val block = Ap242SketchGeometry.build(sketch.curves, ids)
            geometry += block.instances
            if (placedPds.any { it === sketch.productDefinition }) {
                representationOf[sketch.productDefinition] = block.representationId
            }
            val productDefinitionShape = ids.next()
            val shapeDefinitionRepresentation = ids.next()
            bridge +=
                Ap242ShapeBridgeEntities.productDefinitionShape(
                    productDefinitionShape,
                    sketch.shapeName,
                    structure.idOf(sketch.productDefinition),
                )
            bridge +=
                Ap242ShapeBridgeEntities.shapeDefinitionRepresentation(
                    shapeDefinitionRepresentation,
                    productDefinitionShape,
                    block.representationId,
                )
        }

        var nextFree = ids.peek
        var plan: AssemblyGeometryPlan? = null
        var plannedStyles: List<PlannedUsageStyle> = emptyList()
        var usageRefs: List<UsageEntityRefs> = emptyList()
        if (placedPds.isNotEmpty()) {
            val placementPlan = AssemblyGeometryGraph.plan(roots, placedPds, placements)
            plan = placementPlan
            plannedStyles = Ap242InstanceStyleBridge.plan(usageStyles, placementPlan, emptyList(), placedPds)
            // without solids a colour on a sub-assembly has nothing to hang on (ADR-0144 D6): never drop it silently
            plannedStyles.firstOrNull { it.kind != StyledChildKind.SKETCH }?.let {
                throw ShapeExportException(
                    "the sub-assembly of assembly usage '${it.style.usage.id}' has no solid below it to carry an " +
                        "instance colour (sketches below a sub-assembly are not coloured; colour the sketch usage itself)",
                )
            }
            if (placementPlan.usages.isNotEmpty()) {
                val geometryById = geometry.associateBy { it.id }
                val result =
                    Ap242PlacementBridge.build(
                        plan = placementPlan,
                        startId = nextFree,
                        shapedRepresentationId = { representationOf[it] },
                        representation = { geometryById.getValue(it) },
                        contextId = {
                            contextOf(geometryById, representationOf.getValue(placedPds.first()))
                        },
                        productDefinitionId = { structure.idOf(it) },
                        usageId = { structure.idOf(it) },
                    )
                for (i in geometry.indices) {
                    result.replaced[geometry[i].id]?.let { geometry[i] = it }
                }
                bridge += result.added
                usageRefs = result.usageRefs
                nextFree = nextId(result.added.maxOf { it.id })
            }
        }

        val tail = SketchIdAllocator(nextFree)
        val applicationProtocol = tail.next()
        val category = tail.next()
        val pd = sketches.first().productDefinition
        bridge +=
            Ap242ShapeBridgeEntities.applicationProtocolDefinition(
                applicationProtocol,
                structure.idOf(pd.frameOfReference.frameOfReference),
            )
        bridge +=
            Ap242ShapeBridgeEntities.productRelatedProductCategory(category, structure.idOf(pd.formation.ofProduct))

        // sketch instance colours go behind everything else (ADR-0144)
        if (plannedStyles.isNotEmpty()) {
            val everything = (geometry + bridge).associateBy { it.id }
            val placementPlan = checkNotNull(plan)
            bridge +=
                Ap242InstanceStyleBridge.buildSketch(
                    planned = plannedStyles,
                    refs = usageRefs,
                    startId = tail.peek,
                    curveIdsOfChild = {
                        Ap242InstanceStyleBridge.curveIdsOf(
                            everything,
                            representationOf.getValue(it),
                        )
                    },
                    contextIdOf = { contextOf(everything, it) },
                    childOf = { r -> placementPlan.usages.first { it.usage === r.usage }.child },
                )
        }

        val merged = Part21Document.concat(Part21Document(header, structure.instances), geometry, bridge)
        return merged.copy(header = header.copy(schemaIdentifiers = listOf(AP242_SCHEMA_IDENTIFIER))).render()
    }

    private fun nextId(maxId: Int): Int =
        try {
            Math.addExact(maxId, 1)
        } catch (e: ArithmeticException) {
            throw ShapeExportException("bridge-entity id allocation overflowed a 32-bit Int after #$maxId", e)
        }

    private fun contextOf(
        byId: Map<Int, Part21EntityInstance>,
        representationId: Int,
    ): Int =
        ((byId[representationId] as? Part21SimpleInstance)?.args?.getOrNull(2) as? Part21Value.Ref)?.id
            ?: throw ShapeExportException("cannot find the representation context of representation #$representationId")

    /**
     * The checks of [sketches] that need no structure: count, total curves, product-definition clashes and the number
     * checks of every sketch. Shared with [Ap242ShapeExporter]. Messages carry a `sketch N: ` prefix only when there is
     * more than one sketch.
     */
    internal fun checkSketches(sketches: List<SketchAssignment>) {
        if (sketches.isEmpty()) {
            throw SketchExportException(SketchExportErrorKind.EMPTY, "the script registers no sketch to export")
        }
        if (sketches.size > MAX_SKETCHES) {
            throw SketchExportException(
                SketchExportErrorKind.LIMIT_EXCEEDED,
                "too many sketches: ${sketches.size} (limit $MAX_SKETCHES)",
            )
        }
        val total = sketches.sumOf { it.curves.size.toLong() }
        if (total > MAX_TOTAL_CURVES) {
            throw SketchExportException(
                SketchExportErrorKind.LIMIT_EXCEEDED,
                "too many curves over all sketches: $total (limit $MAX_TOTAL_CURVES)",
            )
        }
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        for (sketch in sketches) {
            if (seen.put(sketch.productDefinition, true) != null) {
                throw SketchExportException(
                    SketchExportErrorKind.DUPLICATE_PRODUCT,
                    "more than one sketch is bound to product definition '${sketch.productDefinition.id}'; " +
                        "a product definition carries exactly one representation",
                )
            }
        }
        sketches.forEachIndexed { index, sketch ->
            Ap242SketchGeometry.validate(sketch.curves, if (sketches.size > 1) "sketch ${index + 1}: " else "")
        }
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
    ): Path = write(export(header, assignment), target)

    /** Several sketches plus [roots]; see the multi-sketch [export]. */
    fun exportToFile(
        header: Part21Header,
        roots: List<Any>,
        sketches: List<SketchAssignment>,
        target: Path,
    ): Path = write(export(header, roots, sketches), target)

    /** Several sketches plus [roots], placements and instance colours; see the placing [export] (ADR-0144). */
    fun exportToFile(
        header: Part21Header,
        roots: List<Any>,
        sketches: List<SketchAssignment>,
        placements: List<UsagePlacement>,
        usageStyles: List<UsageStyle>,
        target: Path,
    ): Path = write(export(header, roots, sketches, placements, usageStyles), target)

    private fun write(
        text: String,
        target: Path,
    ): Path {
        val absolute = target.toAbsolutePath().normalize()
        Files.createDirectories(absolute.parent)
        Files.writeString(absolute, text)
        return absolute
    }
}
