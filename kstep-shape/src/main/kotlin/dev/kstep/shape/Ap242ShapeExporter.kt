package dev.kstep.shape

import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.generated.ap242v1.ProductDefinitionFormation
import dev.kstep.shape.importer.ChangeRead
import dev.kstep.shape.importer.ChangeReadStatus
import dev.kstep.shape.importer.ChangeReader
import dev.kstep.shape.importer.ConfigurationReadStatus
import dev.kstep.shape.importer.ConfigurationReader
import dev.kstep.shape.importer.EffectivityReader
import dev.kstep.shape.importer.ImportedApprovalDetailState
import dev.kstep.shape.importer.ImportedApprovalState
import dev.kstep.shape.importer.ImportedChangeRequest
import dev.kstep.shape.importer.ImportedEffectivity
import dev.kstep.shape.importer.ImportedEffectivityState
import dev.kstep.shape.importer.ImportedRevision
import dev.kstep.shape.importer.ImportedSequenceState
import dev.kstep.shape.importer.RevisionReader
import dev.kstep.shape.importer.Stated
import dev.kstep.shape.importer.ValidationPropertyReader
import dev.kstep.shape.kinematics.Ap242Kinematics
import dev.kstep.shape.kinematics.KinematicUsage
import dev.kstep.shape.kinematics.KinematicsContext
import dev.kstep.shape.kinematics.Mechanism
import dev.kstep.shape.kinematics.MechanismStructure
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PartPmi
import dev.kstep.shape.pmi.PmiContext
import dev.kstep.shape.pmi.PmiErrorKind
import dev.kstep.shape.pmi.PmiException
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.shape.validation.Ap242ValidationProperties
import dev.kstep.shape.validation.KStepExchangeCodes
import dev.kstep.shape.validation.MeasuredProperties
import dev.kstep.shape.validation.PartProperties
import dev.kstep.shape.validation.ValidationPropertyException
import dev.kstep.shape.validation.ValidationPropertyTarget
import dev.kstep.shape.validation.measuredProperties
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21EmitResult
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21Header
import dev.kstep.step21.Part21LimitExceededException
import dev.kstep.step21.Part21RawDocument
import dev.kstep.step21.Part21ReadLimits
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import dev.kstep.step21.Part21Writer
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

private val logger = KotlinLogging.logger {}

/**
 * Merges a validated `kstep-core` AP242 product structure with an OCCT-produced B-Rep solid
 * into ONE ISO 10303-21 physical file — kSTEP Geometrie Welle 4, see ADR-0009 for the full
 * design rationale (why a Part-21-level merge instead of `STEPCAFControl_Writer`/XCAF, why
 * OCCT's own placeholder product structure is discarded and replaced, the DoS/injection
 * analysis).
 */
object Ap242ShapeExporter {
    /**
     * The FILE_SCHEMA identifier OCCT's own AP242 writer emits — adopted verbatim here because
     * the merged file's geometry entities ARE the AP242 MIM entities (see ADR-0009 §7, Open
     * Question 3), so their schema identifier is carried over rather than kSTEP's own,
     * bare-object-identifier-free short form.
     */
    const val AP242_SCHEMA_IDENTIFIER: String =
        "AP242_MANAGED_MODEL_BASED_3D_ENGINEERING_MIM_LF {1 0 10303 442 1 1 4 }"

    /**
     * Produces one complete ISO 10303-21 file text from [assignment]'s validated
     * `kstep-core` product structure (reachable from [ShapeAssignment.productDefinition]) and
     * its OCCT B-Rep geometry ([ShapeAssignment.shape]), connected via
     * `PRODUCT_DEFINITION_SHAPE` + `SHAPE_DEFINITION_REPRESENTATION`.
     *
     * @throws ShapeExportException if OCCT's own STEP output does not have the expected
     *   structure — see [Ap242GeometryExtraction].
     * @throws dev.kstep.geometry.OcctUnavailableException if the native OCCT bridge is not available.
     * @throws dev.kstep.geometry.OcctGeometryException if OCCT's writer itself fails.
     * @throws IllegalStateException if [ShapeAssignment.shape] is already closed.
     * @throws Part21LimitExceededException if one shape's OCCT output exceeds [Part21ReadLimits.OWN_OCCT_OUTPUT].
     */
    fun export(
        header: Part21Header,
        assignment: ShapeAssignment,
    ): String = export(header, listOf(assignment.productDefinition), listOf(assignment), emptyList())

    /**
     * Multi-root, multi-shape variant (ADR-0027): emits ALL of [roots] (so assembly structure --
     * `NEXT_ASSEMBLY_USAGE_OCCURRENCE` roots -- is preserved, unlike the single-assignment
     * overload, which only emits its one product definition) and binds each of [assignments] to
     * its product definition via `PRODUCT_DEFINITION_SHAPE` + `SHAPE_DEFINITION_REPRESENTATION`.
     *
     * Assembly usages whose child carries geometry (directly or through descendants) additionally
     * get a `CONTEXT_DEPENDENT_SHAPE_REPRESENTATION` chain (ADR-0028), without which OCCT/FreeCAD
     * drop the child from the assembly. Without [placements] every such usage is placed at the
     * identity; [placements] position the component relative to its parent
     * (`pParent = R * pChild + t`). Usages whose subtree carries no geometry, and exports without any
     * assembly usage, are written exactly as before ADR-0028.
     *
     * @param placements at most one per usage; the usage must be a root with a geometric child
     * @param usageStyles instance colours (ADR-0044, ADR-0046): at most one colour per usage, which may be translucent (Welle Y); the usage must be a
     *   root whose child has a shape of its own or carries geometry below it (a sub-assembly). They are written at the very
     *   end of the file, behind every other entity: first the block of the parts (ADR-0044), then the block of the
     *   sub-assemblies (ADR-0046), then the block of the sketch products (ADR-0144). So a file without instance colours is a byte-for-byte prefix of the same file with
     *   them, and a file with only part colours is a prefix of the same file with sub-assembly colours added.
     *
     * @param sketches wireframe sketches written next to the solids (ADR-0132, amends ADR-0130). Each is one product of
     *   its own (`PRODUCT_DEFINITION_SHAPE` + `SHAPE_DEFINITION_REPRESENTATION` on a wireframe representation); sketch
     *   products can be placed and carry an opaque instance colour (ADR-0144, opt-in: a placement or colour on a usage
     *   whose child is the sketch product; otherwise nothing about the sketch changes). Their colours are the last block
     *   of the instance colours (curve styles). Sketch products not reachable from [roots] are emitted as
     *   extra roots after them. Their ids come after those of the shapes; without sketches nothing changes.
     *
     * @param pmi semantic PMI (ADR-0164): datums, linear distances, sizes, form tolerances and tolerances with a
     *   datum system on the planar and cylindrical faces of the parts. At most one [PartPmi]
     *   per product definition, bound to that part's exact shape. It is written as the last block of the file (ids after
     *   every other entity), so a file without PMI is byte-identical to one written before PMI existed, and every written
     *   item is read back and compared before the text is returned.
     *
     * @param mechanisms kinematics (ADR-0221): the links, joints and pairs of each mechanism, and which component belongs
     *   to which link. Written as the very last block of the file (behind PMI), so a file without it is a byte-for-byte
     *   prefix of the file with it (up to the closing `ENDSEC`). Every component of every link needs geometry.
     *
     * @param validationProperties geometric validation properties (ADR-0223): volume, surface area and centroid of every
     *   part, written behind PMI and before the kinematics. Without the flag nothing changes; with it (and without
     *   mechanisms) the file without them is a byte-for-byte prefix of the file with them (up to the closing `ENDSEC`).
     *
     * @param revisionStatuses the release status of revisions (ADR-0232): one `APPROVAL` per entry, assigned to the
     *   formation of its product definition, at most one per formation. An entry may name an approver and a date
     *   (ADR-0235); they are personal data, written unencrypted. A text that does not read back exactly (too long,
     *   empty, control characters) refuses the whole export without repeating it. Written directly behind the product structure
     *   and the geometry, before instance colours, PMI, validation properties and kinematics, so the prefix promises of
     *   those blocks keep holding. Without entries nothing changes; what is written is read back before the text is
     *   returned.
     *
     * @param revisionSequences the earlier revisions of products (ADR-0236): further formations of the same product
     *   without definition or geometry, and the relationships that order them. At most one sequence per product, and the
     *   product may have no other formation in the exported structure. Written directly behind the block of
     *   [revisionStatuses] and before everything optional, so the prefix promises above keep holding. Without entries
     *   nothing changes; what is written is read back before the text is returned.
     *
     * @param usageEffectivities effectivities of assembly usages (ADR-0237): per entry one
     *   `PRODUCT_DEFINITION_EFFECTIVITY` (a name only) or, with a range, a complex instance with a dated, serial number
     *   or lot part and the dates, unit and measure it needs. Every usage must be part of the exported structure; ids
     *   are unique per usage. Written directly behind the block of [revisionSequences] and before
     *   everything optional; without entries nothing changes. What is written is read back before the text is returned.
     *
     * @param configurations configuration items with their product concepts and designs (ADR-0238): of every design the
     *   formation (revision) is named. Every design and the application context of the first design of a concept must be
     *   part of the exported structure. Written directly behind the block of [usageEffectivities] and before everything
     *   optional; without entries nothing changes. What is written is read back before the text is returned.
     *
     * @param changeRequests change requests with the revisions they name and, optionally, their requester (ADR-0239).
     *   Every revision must be part of the exported structure. The requester is personal data, written unencrypted.
     *   Written directly behind the block of [configurations] and before everything optional; without entries nothing
     *   changes. What is written is read back before the text is returned.
     *
     * @param changeOrders change orders (ADR-0239), each naming requests of [changeRequests].
     *
     * @throws dev.kstep.shape.validation.ValidationPropertyException if a part has no usable values (checked before any
     *   OCCT STEP write) or the units are not millimetres.
     * @throws dev.kstep.shape.kinematics.KinematicsException if a mechanism cannot be written (checked before any
     *   OCCT call).
     * @throws PmiException if a PMI item cannot be verified or does not belong to an exported shape.
     * @throws ShapeExportException if [assignments] is empty or exceeds [MAX_SHAPES], two
     *   assignments share one product definition, an assignment's product definition is not
     *   reachable from [roots], or OCCT's STEP output has an unexpected structure.
     * @throws dev.kstep.geometry.OcctUnavailableException if the native OCCT bridge is not available.
     * @throws dev.kstep.geometry.OcctGeometryException if OCCT's writer itself fails.
     * @throws IllegalStateException if an assignment's shape is already closed.
     */
    fun export(
        header: Part21Header,
        roots: List<Any>,
        assignments: List<ShapeAssignment>,
        placements: List<UsagePlacement> = emptyList(),
        usageStyles: List<UsageStyle> = emptyList(),
        sketches: List<SketchAssignment> = emptyList(),
        pmi: List<PartPmi> = emptyList(),
        mechanisms: List<Mechanism> = emptyList(),
        validationProperties: Boolean = false,
        revisionStatuses: List<RevisionStatusAssignment> = emptyList(),
        revisionSequences: List<RevisionSequence> = emptyList(),
        usageEffectivities: List<UsageEffectivity> = emptyList(),
        configurations: List<ConfigurationItem> = emptyList(),
        changeRequests: List<ChangeRequest> = emptyList(),
        changeOrders: List<ChangeOrder> = emptyList(),
    ): String {
        if (assignments.isEmpty()) throw ShapeExportException("at least one shape assignment is required")
        if (assignments.size > MAX_SHAPES) {
            throw ShapeExportException("too many shape assignments: ${assignments.size} (limit $MAX_SHAPES)")
        }
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        for (a in assignments) {
            if (seen.put(a.productDefinition, true) != null) {
                throw ShapeExportException(
                    "more than one shape is bound to product definition '${a.productDefinition.id}'; " +
                        "exactly one shape per product definition is supported -- combine several bodies with " +
                        "OcctKernel.compound(...) (ADR-0036)",
                )
            }
        }

        if (sketches.isNotEmpty()) checkSketchesBesideShapes(sketches, assignments)
        val pmiOf = checkPmi(pmi, assignments)
        Ap242RevisionStatus.check(revisionStatuses)
        Ap242RevisionSequence.check(revisionSequences)
        Ap242UsageEffectivity.check(usageEffectivities)
        Ap242ProductConfiguration.check(configurations)
        Ap242ChangeManagement.check(changeRequests, changeOrders)
        // every part is measured before the first OCCT STEP write (ADR-0223): refuse early, write nothing
        val measured = if (validationProperties) assignments.map { measureForExport(it) } else emptyList()

        // sketch products that no root reaches become extra roots AFTER the script roots (ADR-0132)
        val structure =
            Part21Writer.emit(
                if (sketches.isEmpty()) roots else roots + sketches.map { it.productDefinition },
                startId = 1,
            )
        val ids =
            assignments.map { a ->
                try {
                    structure.idOf(a.productDefinition)
                } catch (e: NoSuchElementException) {
                    throw ShapeExportException(
                        "a shape is bound to product definition '${a.productDefinition.id}' " +
                            "that is not reachable from the exported roots",
                        e,
                    )
                }
            }

        val formationIds = java.util.IdentityHashMap<Any, Int>()
        for (r in revisionStatuses) {
            val formation = r.productDefinition.formation
            formationIds[formation] =
                try {
                    structure.idOf(formation)
                } catch (e: NoSuchElementException) {
                    throw ShapeExportException(
                        "a revision status is set for a revision that is not reachable from the exported roots",
                        e,
                    )
                }
        }

        val sequenceIds = sequenceTargetIds(revisionSequences, structure)
        val effectivityUsageIds = usageEffectivityIds(usageEffectivities, structure)
        val configurationIds = configurationTargetIds(configurations, structure)
        val changeIds = changeTargetIds(changeRequests, structure)

        // sketch products targeted by a placement or an instance colour take part like solids (ADR-0144, opt-in)
        val placedSketchDefs = PlacedSketches.definitions(sketches, placements, usageStyles)
        val plan =
            AssemblyGeometryGraph.plan(roots, assignments.map { it.productDefinition } + placedSketchDefs, placements)
        val plannedStyles =
            Ap242InstanceStyleBridge.plan(
                usageStyles,
                plan,
                assignments.map { it.productDefinition },
                placedSketchDefs,
            )

        // everything that cannot be written is refused before the first OCCT call (ADR-0221)
        if (mechanisms.isNotEmpty()) {
            MechanismStructure.validate(mechanisms, roots)
            Ap242Kinematics.check(mechanisms, plan.usages.map { it.usage })
        }

        var offset = structure.nextId - 1
        var totalInstances = 0
        val geometryAll = mutableListOf<Part21EntityInstance>()
        // PD (identity) -> id of its already-renumbered shape representation
        val representationOf = java.util.IdentityHashMap<Any, Int>()
        val bridge = mutableListOf<Part21EntityInstance>()
        val pendingPmi = mutableListOf<PendingPmi>()
        val validationTargets = mutableListOf<ValidationPropertyTarget>()
        var usageRefs: List<UsageEntityRefs> = emptyList()
        for ((index, assignment) in assignments.withIndex()) {
            val partPmi = pmiOf[assignment]
            val written = writeOcctStepText(assignment, partPmi?.faceIndices().orEmpty())
            val occtText = written.text
            val occtDoc =
                readShapeText(
                    // Only the styled path: OCCT wraps string literals longer than ~70 characters (layer names) with a
                    // bare line feed INSIDE the literal, which the Part 21 reader rejects (ADR-0039 D8).
                    if (assignment.style.isEmpty) occtText else unwrapStringLiterals(occtText),
                    assignment.shapeName.ifEmpty { assignment.productDefinition.id },
                )
            val geometry =
                if (assignment.style.isEmpty) {
                    Ap242GeometryExtraction.extract(occtDoc)
                } else {
                    Ap242GeometryExtraction.extractStyled(occtDoc)
                }
            totalInstances += geometry.instances.size
            if (totalInstances > MAX_TOTAL_GEOMETRY_INSTANCES) {
                throw ShapeExportException(
                    "combined geometry exceeds the instance limit of $MAX_TOTAL_GEOMETRY_INSTANCES",
                )
            }

            // The two Part21Document algebra operations ADR-0009 introduces this merge for.
            // Wrapping the geometry subgraph in a throwaway Part21Document keeps this the SAME
            // renumbering path Part21DocumentMergeTest exercises directly.
            val renumbered: List<Part21EntityInstance> =
                Part21Document(header, geometry.instances).renumbered(offset).instances
            val rootRepresentationId = geometry.rootRepresentationId + offset
            val nextFreeId = addExactId(renumbered.maxOf { it.id }, 1)
            val productDefinitionShapeId = nextFreeId
            val shapeDefinitionRepresentationId = addExactId(nextFreeId, 1)
            geometryAll += renumbered
            if (partPmi != null) {
                pendingPmi +=
                    PendingPmi(
                        pmi = partPmi,
                        pdsId = productDefinitionShapeId,
                        representationId = rootRepresentationId,
                        faceIds = written.faceNumbers.mapValues { addExactId(it.value, offset) },
                        partIds = renumbered.mapTo(HashSet()) { it.id },
                    )
            }
            representationOf[assignment.productDefinition] = rootRepresentationId
            if (validationProperties) {
                validationTargets +=
                    ValidationPropertyTarget(productDefinitionShapeId, rootRepresentationId, measured[index])
            }
            bridge +=
                Ap242ShapeBridgeEntities.productDefinitionShape(
                    productDefinitionShapeId,
                    assignment.shapeName,
                    ids[index],
                )
            bridge +=
                Ap242ShapeBridgeEntities.shapeDefinitionRepresentation(
                    shapeDefinitionRepresentationId,
                    productDefinitionShapeId,
                    rootRepresentationId,
                )
            offset = shapeDefinitionRepresentationId
        }

        if (sketches.isNotEmpty()) {
            // Only placed sketches (ADR-0144) go into representationOf and get a CONTEXT_DEPENDENT_SHAPE_REPRESENTATION chain.
            val sketchIds = SketchIdAllocator(addExactId(offset, 1))
            for (sketch in sketches) {
                val block =
                    try {
                        Ap242SketchGeometry.build(sketch.curves, sketchIds)
                    } catch (e: SketchExportException) {
                        throw ShapeExportException(e.message ?: "sketch export failed", e)
                    }
                totalInstances = addExactCount(totalInstances, block.instances.size)
                if (totalInstances > MAX_TOTAL_GEOMETRY_INSTANCES) {
                    throw ShapeExportException(
                        "combined geometry exceeds the instance limit of $MAX_TOTAL_GEOMETRY_INSTANCES",
                    )
                }
                val productDefinitionShapeId = sketchIds.next()
                val shapeDefinitionRepresentationId = sketchIds.next()
                geometryAll += block.instances
                if (placedSketchDefs.any { it === sketch.productDefinition }) {
                    representationOf[sketch.productDefinition] = block.representationId
                }
                bridge +=
                    Ap242ShapeBridgeEntities.productDefinitionShape(
                        productDefinitionShapeId,
                        sketch.shapeName,
                        structure.idOf(sketch.productDefinition),
                    )
                bridge +=
                    Ap242ShapeBridgeEntities.shapeDefinitionRepresentation(
                        shapeDefinitionRepresentationId,
                        productDefinitionShapeId,
                        block.representationId,
                    )
                offset = shapeDefinitionRepresentationId
            }
        }

        if (plan.usages.isNotEmpty()) {
            val geometryById = geometryAll.associateBy { it.id }
            val result =
                Ap242PlacementBridge.build(
                    plan = plan,
                    startId = addExactId(offset, 1),
                    shapedRepresentationId = { representationOf[it] },
                    representation = { geometryById.getValue(it) },
                    contextId = {
                        sharedRepresentationContextId(
                            geometryById,
                            representationOf.getValue(assignments.first().productDefinition),
                        )
                    },
                    productDefinitionId = { structure.idOf(it) },
                    usageId = { structure.idOf(it) },
                )
            for (i in geometryAll.indices) {
                result.replaced[geometryAll[i].id]?.let { geometryAll[i] = it }
            }
            bridge += result.added
            usageRefs = result.usageRefs
            offset = result.added.maxOf { it.id }
        }

        // applicationProtocolDefinition + productRelatedProductCategory hang off the application
        // context / product, not off a shape: emitted exactly once (first assignment's product).
        val first = assignments.first()
        val applicationProtocolDefinitionId = addExactId(offset, 1)
        val productRelatedProductCategoryId = addExactId(offset, 2)
        bridge +=
            Ap242ShapeBridgeEntities.applicationProtocolDefinition(
                applicationProtocolDefinitionId,
                structure.idOf(first.productDefinition.frameOfReference.frameOfReference),
            )
        bridge +=
            Ap242ShapeBridgeEntities.productRelatedProductCategory(
                productRelatedProductCategoryId,
                structure.idOf(first.productDefinition.formation.ofProduct),
            )

        // Revision status (ADR-0232) comes before every optional block; without any, nothing here runs.
        var tailId = productRelatedProductCategoryId
        if (revisionStatuses.isNotEmpty()) {
            val block =
                buildRevisionBlock(revisionStatuses, addExactId(tailId, 1), structure.instances) {
                    formationIds.getValue(it)
                }
            bridge += block
            tailId = block.maxOf { it.id }
        }
        // Revision sequences (ADR-0236) directly behind the statuses; without any, nothing here runs.
        if (revisionSequences.isNotEmpty()) {
            val block =
                buildSequenceBlock(
                    revisionSequences,
                    addExactId(tailId, 1),
                    structure.instances,
                    bridge,
                    sequenceIds,
                )
            bridge += block
            tailId = block.maxOf { it.id }
        }

        // Effectivities (ADR-0237) directly behind the sequences; without any, nothing here runs.
        if (usageEffectivities.isNotEmpty()) {
            val block =
                buildEffectivityBlock(
                    usageEffectivities,
                    addExactId(tailId, 1),
                    structure.instances,
                    bridge,
                    effectivityUsageIds,
                )
            bridge += block
            tailId = block.maxOf { it.id }
        }

        // Configurations (ADR-0238) directly behind the effectivities; without any, nothing here runs.
        if (configurations.isNotEmpty()) {
            val block =
                buildConfigurationBlock(
                    configurations,
                    addExactId(tailId, 1),
                    structure.instances,
                    bridge,
                    configurationIds,
                )
            bridge += block
            tailId = block.maxOf { it.id }
        }

        // Change requests and orders (ADR-0239) directly behind the configurations; without any, nothing here runs.
        if (changeRequests.isNotEmpty()) {
            val block =
                buildChangeBlock(
                    changeRequests,
                    changeOrders,
                    addExactId(tailId, 1),
                    structure.instances,
                    bridge,
                    changeIds,
                )
            bridge += block
            tailId = block.maxOf { it.id }
        }

        // Instance colours go behind everything else (ADR-0044, ADR-0046); without any, nothing here runs.
        if (plannedStyles.isNotEmpty()) {
            val everything = (geometryAll + bridge).associateBy { it.id }
            val solidsOfDefinition = java.util.IdentityHashMap<Any, List<Int>>()
            for (assignment in assignments) {
                val root = everything[representationOf.getValue(assignment.productDefinition)] as? Part21SimpleInstance
                val items = (root?.args?.getOrNull(1) as? Part21Value.ListValue)?.items.orEmpty()
                solidsOfDefinition[assignment.productDefinition] =
                    items.filterIsInstance<Part21Value.Ref>().map { it.id }.filter {
                        (everything[it] as? Part21SimpleInstance)?.entityName == "MANIFOLD_SOLID_BREP"
                    }
            }
            val childOfRefs = { r: UsageEntityRefs -> plan.usages.first { it.usage === r.usage }.child }
            // block 1: colours of parts (Welle V, unchanged bytes); block 2: colours of sub-assemblies (Welle X)
            val partEntities =
                Ap242InstanceStyleBridge.build(
                    planned = plannedStyles,
                    refs = usageRefs,
                    startId = addExactId(tailId, 1),
                    solidIdsOfChild = { solidsOfDefinition[it].orEmpty() },
                    contextIdOf = { sharedContextOf(everything, it) },
                    childOf = childOfRefs,
                )
            bridge += partEntities
            val subassemblyEntities =
                Ap242InstanceStyleBridge.buildSubassembly(
                    planned = plannedStyles,
                    refs = usageRefs,
                    startId = addExactId(partEntities.maxOfOrNull { it.id } ?: tailId, 1),
                    leafSolidsOf = { child ->
                        Ap242InstanceStyleBridge.leafSolidsBelow(child, plan) { solidsOfDefinition[it].orEmpty() }
                    },
                    contextIdOf = { sharedContextOf(everything, it) },
                    childOf = childOfRefs,
                )
            bridge += subassemblyEntities
            // block 3: colours of sketch products (ADR-0144), curve styles; absent without a coloured sketch
            val sketchEntities =
                Ap242InstanceStyleBridge.buildSketch(
                    planned = plannedStyles,
                    refs = usageRefs,
                    startId =
                        addExactId(
                            subassemblyEntities.maxOfOrNull { it.id }
                                ?: partEntities.maxOfOrNull { it.id }
                                ?: tailId,
                            1,
                        ),
                    curveIdsOfChild = {
                        Ap242InstanceStyleBridge.curveIdsOf(everything, representationOf.getValue(it))
                    },
                    contextIdOf = { sharedContextOf(everything, it) },
                    childOf = childOfRefs,
                )
            bridge += sketchEntities
        }

        // Semantic PMI goes behind everything else (ADR-0164); without any, nothing here runs.
        if (pendingPmi.isNotEmpty()) {
            bridge += buildPmiBlock(pendingPmi, structure.instances, geometryAll, bridge)
        }

        // Validation properties come behind PMI and before the kinematics (ADR-0223); without the flag nothing runs.
        if (validationProperties) {
            bridge +=
                buildValidationBlock(validationTargets, ids, assignments, structure.instances, geometryAll, bridge)
        }

        // Kinematics is the last block (ADR-0221); without a mechanism nothing here runs.
        if (mechanisms.isNotEmpty()) {
            val byId = HashMap<Int, Part21EntityInstance>()
            for (i in structure.instances) byId[i.id] = i
            for (i in geometryAll) byId[i.id] = i
            for (i in bridge) byId[i.id] = i
            val usages =
                java.util.IdentityHashMap<dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence, KinematicUsage>()
            for ((i, u) in plan.usages.withIndex()) {
                val refs = usageRefs[i]
                usages[u.usage] = KinematicUsage(u.placement, refs.childOriginAxisId, refs.childRepresentationId)
            }
            bridge +=
                Ap242Kinematics.build(
                    mechanisms,
                    KinematicsContext(
                        startId = addExactId(byId.keys.max(), 1),
                        byId = byId,
                        sharedContextId =
                            sharedRepresentationContextId(
                                byId,
                                representationOf.getValue(assignments.first().productDefinition),
                            ),
                        productDefinitionId = { structure.idOf(it) },
                        usageId = { structure.idOf(it) },
                        usages = usages,
                    ),
                )
        }

        // Part21Document.concat's own duplicate-#N guard (Part21WriteException) is real
        // protection against a future change to the offset arithmetic above.
        val structureDoc = Part21Document(header, structure.instances)
        val merged = Part21Document.concat(structureDoc, geometryAll, bridge)
        val document = merged.copy(header = header.copy(schemaIdentifiers = listOf(AP242_SCHEMA_IDENTIFIER)))
        return document.render()
    }

    // ADR-0232: built and read back, so a status is never written in a form the importer would not see.
    private fun buildRevisionBlock(
        statuses: List<RevisionStatusAssignment>,
        startId: Int,
        structure: List<Part21EntityInstance>,
        formationId: (ProductDefinitionFormation) -> Int,
    ): List<Part21EntityInstance> {
        val block = Ap242RevisionStatus.build(statuses, startId, formationId)
        val read = RevisionReader.read(structure + block)
        val complete =
            read.summary.unrecognised == 0 &&
                !read.summary.truncated &&
                !read.summary.detailsTruncated &&
                statuses.all { s ->
                    val revision = read.byFormation[formationId(s.productDefinition.formation)]
                    revision != null &&
                        revision.approvals == 1 &&
                        revision.approvalState == ImportedApprovalState.READ &&
                        revision.status == s.status &&
                        readsBack(revision, s)
                }
        if (!complete) {
            throw ShapeExportException(
                "the revision status written does not read back as requested; nothing was exported",
            )
        }
        return block
    }

    private class SequenceIds(
        val formations: java.util.IdentityHashMap<Any, Int>,
        val products: java.util.IdentityHashMap<Any, Int>,
    )

    // ADR-0236: formation and product must be part of the structure, and the product may have no second formation there
    // (the id of a formation is unique per product). No value is repeated in a message.
    private fun sequenceTargetIds(
        sequences: List<RevisionSequence>,
        structure: Part21EmitResult,
    ): SequenceIds {
        val ids = SequenceIds(java.util.IdentityHashMap(), java.util.IdentityHashMap())
        if (sequences.isEmpty()) return ids
        val formationsOfProduct = HashMap<Int, Int>()
        for (i in structure.instances) {
            if (i !is Part21SimpleInstance || !RevisionReader.isFormation(i)) continue
            val product = i.args.getOrNull(2) as? Part21Value.Ref ?: continue
            formationsOfProduct.merge(product.id, 1, Int::plus)
        }
        for (s in sequences) {
            val formation = s.productDefinition.formation
            try {
                ids.formations[formation] = structure.idOf(formation)
                ids.products[formation.ofProduct] = structure.idOf(formation.ofProduct)
            } catch (e: NoSuchElementException) {
                throw ShapeExportException(
                    "a revision sequence is set for a revision that is not reachable from the exported roots",
                    e,
                )
            }
            if (formationsOfProduct[ids.products.getValue(formation.ofProduct)] != 1) {
                throw ShapeExportException(
                    "a revision sequence is set for a product that already has another formation",
                )
            }
        }
        return ids
    }

    // ADR-0236: built and read back, like the statuses
    private fun buildSequenceBlock(
        sequences: List<RevisionSequence>,
        startId: Int,
        structure: List<Part21EntityInstance>,
        bridge: List<Part21EntityInstance>,
        ids: SequenceIds,
    ): List<Part21EntityInstance> {
        val block =
            Ap242RevisionSequence.build(
                sequences,
                startId,
                { ids.formations.getValue(it) },
                { ids.products.getValue(it) },
            )
        // the bridge holds the status block; geometry is not needed to read revisions
        val read = RevisionReader.read(structure + bridge + block)
        val complete =
            read.summary.relationshipsUnrecognised == 0 &&
                read.summary.relationshipsNotEvaluated == 0 &&
                !read.summary.sequenceTruncated &&
                sequences.all { s ->
                    val revision = read.byFormation[ids.formations.getValue(s.productDefinition.formation)]
                    val sequence = revision?.sequence
                    sequence != null &&
                        sequence.state == ImportedSequenceState.READ &&
                        !sequence.laterStated &&
                        sequence.earlier.map { it.id to it.description } ==
                        s.earlier.map { it.id to it.description }
                }
        if (!complete) {
            throw ShapeExportException(
                "the revision sequence written does not read back as requested; nothing was exported",
            )
        }
        return block
    }

    // ADR-0237: every usage must be part of the structure. No value is repeated in a message.
    private fun usageEffectivityIds(
        effectivities: List<UsageEffectivity>,
        structure: Part21EmitResult,
    ): java.util.IdentityHashMap<Any, Int> {
        val ids = java.util.IdentityHashMap<Any, Int>()
        for (e in effectivities) {
            ids[e.usage] =
                try {
                    structure.idOf(e.usage)
                } catch (ex: NoSuchElementException) {
                    throw ShapeExportException(
                        "an effectivity is set for an assembly usage that is not reachable from the exported roots",
                        ex,
                    )
                }
        }
        return ids
    }

    // ADR-0237: built and read back, like the sequences
    private fun buildEffectivityBlock(
        effectivities: List<UsageEffectivity>,
        startId: Int,
        structure: List<Part21EntityInstance>,
        bridge: List<Part21EntityInstance>,
        usageIds: java.util.IdentityHashMap<Any, Int>,
    ): List<Part21EntityInstance> {
        val block = Ap242UsageEffectivity.build(effectivities, startId) { usageIds.getValue(it) }
        val read = EffectivityReader.read(structure + bridge + block)
        val asked = LinkedHashMap<Int, ArrayList<UsageEffectivity>>()
        for (e in effectivities) asked.getOrPut(usageIds.getValue(e.usage)) { ArrayList() }.add(e)
        val complete =
            read.summary.unrecognised == 0 &&
                read.summary.notEvaluated == 0 &&
                !read.summary.truncated &&
                asked.all { (usage, entries) -> readsBack(read.byUsage[usage], entries) }
        if (!complete) {
            throw ShapeExportException("the effectivity written does not read back as requested; nothing was exported")
        }
        return block
    }

    // names and restrictions are reported apart, each in the order written
    private fun readsBack(
        stated: ImportedEffectivity?,
        entries: List<UsageEffectivity>,
    ): Boolean =
        stated != null &&
            stated.state == ImportedEffectivityState.READ &&
            stated.ids == entries.filter { it.range == null }.map { it.id } &&
            stated.ranges.map { it.id to it.range } == entries.mapNotNull { e -> e.range?.let { e.id to it } }

    private class ConfigurationIds(
        val contexts: java.util.IdentityHashMap<ProductDefinition, Int>,
        val formations: java.util.IdentityHashMap<ProductDefinitionFormation, Int>,
    )

    // ADR-0238: every design and the context of a concept must be part of the structure. No value is repeated in a message.
    private fun configurationTargetIds(
        items: List<ConfigurationItem>,
        structure: Part21EmitResult,
    ): ConfigurationIds {
        val ids = ConfigurationIds(java.util.IdentityHashMap(), java.util.IdentityHashMap())
        for (item in items) {
            for (design in item.designs) {
                try {
                    structure.idOf(design)
                    ids.formations[design.formation] = structure.idOf(design.formation)
                    ids.contexts[design] = structure.idOf(design.frameOfReference.frameOfReference)
                } catch (e: NoSuchElementException) {
                    throw ShapeExportException(
                        "a configuration design names a revision that is not reachable from the exported roots",
                        e,
                    )
                }
            }
        }
        return ids
    }

    // ADR-0238: built and read back, like the effectivities
    private fun buildConfigurationBlock(
        items: List<ConfigurationItem>,
        startId: Int,
        structure: List<Part21EntityInstance>,
        bridge: List<Part21EntityInstance>,
        ids: ConfigurationIds,
    ): List<Part21EntityInstance> {
        val block =
            Ap242ProductConfiguration.build(
                items,
                startId,
                { ids.contexts.getValue(it) },
                { ids.formations.getValue(it) },
            )
        val read = ConfigurationReader.read(structure + bridge + block)
        val summary = read.summary
        val complete =
            summary.status == ConfigurationReadStatus.READ &&
                summary.unrecognised == 0 &&
                summary.notEvaluated == 0 &&
                !summary.truncated &&
                summary.items.size == items.size &&
                items.indices.all { index ->
                    val asked = items[index]
                    val found = summary.items[index]
                    val concept = found.concept
                    concept != null &&
                        found.id == asked.id &&
                        found.name == asked.name &&
                        found.description == asked.description &&
                        found.purpose == asked.purpose &&
                        concept.id == asked.concept.id &&
                        concept.name == asked.concept.name &&
                        concept.description == asked.concept.description &&
                        concept.marketSegment == asked.concept.marketSegment &&
                        read.designFormations[index] == asked.designs.map { ids.formations.getValue(it.formation) }
                }
        if (!complete) {
            throw ShapeExportException(
                "the configuration written does not read back as requested; nothing was exported",
            )
        }
        return block
    }

    // ADR-0239: every revision must be part of the structure. No value is repeated in a message.
    private fun changeTargetIds(
        requests: List<ChangeRequest>,
        structure: Part21EmitResult,
    ): java.util.IdentityHashMap<ProductDefinitionFormation, Int> {
        val ids = java.util.IdentityHashMap<ProductDefinitionFormation, Int>()
        for (request in requests) {
            for (revision in request.revisions) {
                try {
                    structure.idOf(revision)
                    ids[revision.formation] = structure.idOf(revision.formation)
                } catch (e: NoSuchElementException) {
                    throw ShapeExportException(
                        "a change request names a revision that is not reachable from the exported roots",
                        e,
                    )
                }
            }
        }
        return ids
    }

    // ADR-0239: built and read back, like the configurations
    private fun buildChangeBlock(
        requests: List<ChangeRequest>,
        orders: List<ChangeOrder>,
        startId: Int,
        structure: List<Part21EntityInstance>,
        bridge: List<Part21EntityInstance>,
        formationIds: java.util.IdentityHashMap<ProductDefinitionFormation, Int>,
    ): List<Part21EntityInstance> {
        val block = Ap242ChangeManagement.build(requests, orders, startId) { formationIds.getValue(it) }
        val read = ChangeReader.read(structure + bridge + block)
        val summary = read.summary
        val complete =
            summary.status == ChangeReadStatus.READ &&
                summary.unrecognised == 0 &&
                summary.notEvaluated == 0 &&
                !summary.truncated &&
                summary.requests.size == requests.size &&
                summary.orders.size == orders.size &&
                requests.indices.all { index ->
                    val asked = requests[index]
                    val found = summary.requests[index]
                    found.id == asked.id &&
                        found.version == null &&
                        found.purpose == null &&
                        found.description == asked.description &&
                        read.requestFormations[index] == asked.revisions.map { formationIds.getValue(it.formation) } &&
                        readsBack(found, asked.requester)
                } &&
                ordersReadBack(read, requests, orders)
        if (!complete) {
            throw ShapeExportException(
                "the change request written does not read back as requested; nothing was exported",
            )
        }
        return block
    }

    // nothing may appear that was not asked for
    private fun readsBack(
        found: ImportedChangeRequest,
        asked: ChangeRequester?,
    ): Boolean {
        if (asked == null) return found.requesterState == ImportedApprovalDetailState.NONE
        val read = found.requester
        return found.requesterState == ImportedApprovalDetailState.READ &&
            read != null &&
            read.personId == asked.personId &&
            read.lastName == asked.lastName &&
            read.firstName == asked.firstName &&
            read.organization == asked.organization
    }

    private fun ordersReadBack(
        read: ChangeRead,
        requests: List<ChangeRequest>,
        orders: List<ChangeOrder>,
    ): Boolean {
        val instanceOf = java.util.IdentityHashMap<ChangeRequest, Int>()
        requests.forEachIndexed { index, request -> instanceOf[request] = read.requestInstances[index] }
        return orders.indices.all { index ->
            val asked = orders[index]
            val found = read.summary.orders[index]
            found.id == asked.id &&
                found.description == asked.description &&
                read.orderRequestInstances[index] == asked.requests.map { instanceOf.getValue(it) }
        }
    }

    // ADR-0235: approver and date must come back exactly, and nothing may appear that was not asked for. A text that
    // the reader would shorten or clean fails here, also for a direct caller of the API.
    private fun readsBack(
        revision: ImportedRevision,
        asked: RevisionStatusAssignment,
    ): Boolean {
        val approver = asked.approver
        val approverMatches =
            if (approver == null) {
                revision.approverState == ImportedApprovalDetailState.NONE
            } else {
                val read = revision.approver
                revision.approverState == ImportedApprovalDetailState.READ &&
                    read != null &&
                    // person.WR1: a name is required, whoever calls
                    (approver.lastName != null || approver.firstName != null) &&
                    read.personId == approver.personId &&
                    read.lastName == approver.lastName &&
                    read.firstName == approver.firstName &&
                    read.organization == approver.organization &&
                    read.role == approver.role
            }
        val dateMatches =
            if (asked.approvalDate == null) {
                revision.approvalDateState == ImportedApprovalDetailState.NONE
            } else {
                revision.approvalDateState == ImportedApprovalDetailState.READ &&
                    revision.approvalDate == asked.approvalDate
            }
        return approverMatches && dateMatches
    }

    private class PendingPmi(
        val pmi: PartPmi,
        val pdsId: Int,
        val representationId: Int,
        val faceIds: Map<Int, Int>,
        val partIds: Set<Int>,
    )

    // Every PartPmi must belong to one of the assignments (same product definition AND same shape object), at most one per part.
    private fun checkPmi(
        pmi: List<PartPmi>,
        assignments: List<ShapeAssignment>,
    ): Map<ShapeAssignment, PartPmi> {
        if (pmi.isEmpty()) return emptyMap()
        var total = 0
        val result = java.util.IdentityHashMap<ShapeAssignment, PartPmi>()
        for (p in pmi) {
            val assignment =
                assignments.firstOrNull { it.productDefinition === p.productDefinition }
                    ?: throw PmiException(
                        PmiErrorKind.TARGET,
                        "PMI for product definition '${p.productDefinition.id}', which has no shape",
                    )
            if (assignment.shape !== p.shape) {
                throw PmiException(
                    PmiErrorKind.TARGET,
                    "the PMI of product definition '${p.productDefinition.id}' belongs to a different shape " +
                        "than the one exported; declare pmi(...) after the final shape(...)",
                )
            }
            if (result.put(assignment, p) != null) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "more than one PMI block for product definition '${p.productDefinition.id}'",
                )
            }
            total =
                addExactCount(
                    total,
                    p.datums.size + p.distances.size + p.sizes.size + p.forms.size + p.datumTolerances.size,
                )
            if (total > MAX_PMI_ITEMS_TOTAL) {
                throw PmiException(PmiErrorKind.INVALID, "too many PMI items in total (limit $MAX_PMI_ITEMS_TOTAL)")
            }
        }
        return result
    }

    // ADR-0223: an assembly with a shape of its own is refused, because an importer does not compare assembly values.
    private fun measureForExport(assignment: ShapeAssignment): PartProperties =
        when (val measured = measuredProperties(assignment.shape)) {
            is MeasuredProperties.Known -> measured.properties
            is MeasuredProperties.Unusable -> refuseValidationProperties(assignment, measured.reason)
        }

    private fun refuseValidationProperties(
        assignment: ShapeAssignment,
        reason: String,
    ): Nothing {
        val name = assignment.shapeName.ifEmpty { assignment.productDefinition.id }
        val clean = name.map { if (it.isISOControl()) '?' else it }.joinToString("")
        val shown = if (clean.length <= MAX_ECHOED_NAME) clean else clean.take(MAX_ECHOED_NAME) + "..."
        throw ValidationPropertyException(
            KStepExchangeCodes.NOT_EXPORTABLE,
            "validation properties cannot be written for part '$shown': $reason. Nothing was written.",
        )
    }

    private fun buildValidationBlock(
        targets: List<ValidationPropertyTarget>,
        productDefinitionIds: List<Int>,
        assignments: List<ShapeAssignment>,
        structure: List<Part21EntityInstance>,
        geometry: List<Part21EntityInstance>,
        bridge: List<Part21EntityInstance>,
    ): List<Part21EntityInstance> {
        val relating =
            structure
                .filterIsInstance<Part21SimpleInstance>()
                .filter { it.entityName == "NEXT_ASSEMBLY_USAGE_OCCURRENCE" }
                .mapNotNullTo(HashSet()) { (it.args.getOrNull(3) as? Part21Value.Ref)?.id }
        for ((index, id) in productDefinitionIds.withIndex()) {
            if (id in relating) refuseValidationProperties(assignments[index], "it is an assembly with its own shape")
        }
        val byId = HashMap<Int, Part21EntityInstance>((structure.size + geometry.size + bridge.size) * 2)
        for (i in structure) byId[i.id] = i
        for (i in geometry) byId[i.id] = i
        for (i in bridge) byId[i.id] = i
        val block = Ap242ValidationProperties.build(targets, addExactId(byId.keys.max(), 1), byId)
        // Read back what was built, as for PMI: every value must come back bit for bit.
        val read = ValidationPropertyReader.read(structure + geometry + bridge + block)
        val complete =
            read.notEvaluated == 0 &&
                read.unrecognised == 0 &&
                !read.truncated &&
                read.byProductDefinition.size == targets.size &&
                targets.indices.all { index ->
                    val stated = read.byProductDefinition[productDefinitionIds[index]] ?: return@all false
                    val written = targets[index].properties
                    (stated.volume as? Stated.Value)?.value == written.volume &&
                        (stated.area as? Stated.Value)?.value == written.area &&
                        (stated.centroid as? Stated.Value)?.value == written.centroid
                }
        if (!complete) {
            throw ValidationPropertyException(
                KStepExchangeCodes.NOT_EXPORTABLE,
                "the validation properties written do not read back as requested; nothing was exported",
            )
        }
        return block
    }

    // ADR-0164: cross-checks every face number geometrically, builds the entities, and reads them back before returning.
    private fun buildPmiBlock(
        pending: List<PendingPmi>,
        structure: List<Part21EntityInstance>,
        geometry: List<Part21EntityInstance>,
        bridge: List<Part21EntityInstance>,
    ): List<Part21EntityInstance> {
        val byId = HashMap<Int, Part21EntityInstance>((structure.size + geometry.size + bridge.size) * 2)
        for (i in structure) byId[i.id] = i
        for (i in geometry) byId[i.id] = i
        for (i in bridge) byId[i.id] = i
        var next = addExactId(byId.keys.max(), 1)
        val block = mutableListOf<Part21EntityInstance>()
        val expected = mutableListOf<PmiRead>()
        for (part in pending) {
            val probes = HashMap<Int, dev.kstep.shape.pmi.FaceProbe>()
            part.pmi.datums.forEach { probes[it.faceIndex] = it.expected }
            part.pmi.distances.forEach {
                probes[it.fromFace] = it.from
                probes[it.toFace] = it.to
            }
            part.pmi.sizes.forEach { s -> s.faces.forEachIndexed { i, f -> probes[f] = s.probes[i] } }
            part.pmi.forms.forEach { probes[it.face] = it.probe }
            part.pmi.datumTolerances.forEach { probes[it.face] = it.probe }
            for (index in part.pmi.faceIndices()) {
                val id =
                    part.faceIds[index]
                        ?: throw PmiException(
                            PmiErrorKind.UNSUPPORTED_FACE,
                            "face $index has no STEP entity in the written file (ADR-0164)",
                        )
                Ap242Pmi.checkFaceMapping(byId, part.partIds, index, id, probes.getValue(index))
            }
            val contextId = sharedContextOf(byId, part.representationId)
            val context =
                PmiContext(
                    pdsId = part.pdsId,
                    shapeRepresentationId = part.representationId,
                    geometricContextId = contextId,
                    lengthUnitId = Ap242Pmi.millimetreUnitId(byId, contextId),
                    faceEntityIds = part.faceIds,
                )
            val built = Ap242Pmi.build(part.pmi, context, next)
            block += built
            next = addExactId(built.maxOf { it.id }, 1)
            part.pmi.datums.forEach { expected += PmiRead.Datum(it.label, part.faceIds.getValue(it.faceIndex)) }
            part.pmi.distances.forEach {
                expected +=
                    PmiRead.LinearDistance(
                        part.faceIds.getValue(it.fromFace),
                        part.faceIds.getValue(it.toFace),
                        it.nominalMm,
                        if (it.minusMm == 0.0) 0.0 else -it.minusMm, // never -0.0: equality is bitwise
                        it.plusMm,
                    )
            }
            part.pmi.sizes.forEach {
                expected +=
                    PmiRead.Size(
                        it.kind,
                        it.faces.map { f -> part.faceIds.getValue(f) }.sorted(),
                        it.nominalMm,
                        if (it.minusMm == 0.0) 0.0 else -it.minusMm,
                        it.plusMm,
                    )
            }
            part.pmi.forms.forEach {
                expected += PmiRead.FormTolerance(it.kind, part.faceIds.getValue(it.face), it.zoneMm)
            }
            part.pmi.datumTolerances.forEach {
                expected +=
                    PmiRead.DatumTolerance(it.kind, part.faceIds.getValue(it.face), it.zoneMm, it.datums)
            }
        }
        // Read back what was built, from the same in-memory instances (a text round trip is covered by the tests).
        val readBack = Ap242Pmi.readInstances(structure + geometry + bridge + block)
        if (readBack.size != expected.size || !readBack.containsAll(expected) || !expected.containsAll(readBack)) {
            throw PmiException(
                PmiErrorKind.UNSUPPORTED_FACE,
                "the PMI written does not read back as requested; nothing was exported",
            )
        }
        return block
    }

    // The checks of the sketches that need no structure, plus the clash with the shapes (ADR-0132).
    private fun checkSketchesBesideShapes(
        sketches: List<SketchAssignment>,
        assignments: List<ShapeAssignment>,
    ) {
        try {
            Ap242SketchExporter.checkSketches(sketches)
        } catch (e: SketchExportException) {
            throw ShapeExportException(e.message ?: "sketch export failed", e)
        }
        val shaped = java.util.IdentityHashMap<Any, Boolean>()
        for (a in assignments) shaped[a.productDefinition] = true
        for (sketch in sketches) {
            if (shaped.containsKey(sketch.productDefinition)) {
                throw ShapeExportException(
                    "product definition '${sketch.productDefinition.id}' is bound to both a shape and a sketch; " +
                        "a product definition carries exactly one representation",
                )
            }
        }
    }

    private fun addExactCount(
        a: Int,
        b: Int,
    ): Int =
        try {
            Math.addExact(a, b)
        } catch (e: ArithmeticException) {
            throw ShapeExportException(
                "combined geometry exceeds the instance limit of $MAX_TOTAL_GEOMETRY_INSTANCES",
                e,
            )
        }

    /**
     * Reads the OCCT text of one shape with [Part21ReadLimits.OWN_OCCT_OUTPUT] (ADR-0104). A tripped limit is rethrown
     * with the same type, naming the shape (shortened, control characters removed).
     */
    internal fun readShapeText(
        text: String,
        shapeName: String,
        limits: Part21ReadLimits = Part21ReadLimits.OWN_OCCT_OUTPUT,
    ): Part21RawDocument =
        try {
            Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT, limits)
        } catch (e: Part21LimitExceededException) {
            val clean = shapeName.map { if (it.isISOControl()) '?' else it }.joinToString("")
            val shown = if (clean.length <= MAX_ECHOED_NAME) clean else clean.take(MAX_ECHOED_NAME) + "..."
            throw Part21LimitExceededException(
                "geometry of shape '$shown' exceeds the Part 21 limits of ${limits.maxInstances} instances / " +
                    "${limits.maxSourceLength} characters (ADR-0104); split the part or simplify it: ${e.message}",
                e,
            )
        }

    private fun sharedContextOf(
        byId: Map<Int, Part21EntityInstance>,
        representationId: Int,
    ): Int =
        ((byId[representationId] as? Part21SimpleInstance)?.args?.getOrNull(2) as? Part21Value.Ref)?.id
            ?: throw ShapeExportException("cannot find the representation context of representation #$representationId")

    // The geometric representation context OCCT wrote for the first shape: reused for synthesized
    // representations of parts that have no geometry of their own (all OCCT contexts are millimetres).
    private fun sharedRepresentationContextId(
        geometryById: Map<Int, Part21EntityInstance>,
        representationId: Int,
    ): Int {
        val rep = geometryById[representationId] as? Part21SimpleInstance
        val context = rep?.args?.getOrNull(2) as? Part21Value.Ref
        return context?.id
            ?: throw ShapeExportException(
                "cannot find the representation context of representation #$representationId",
            )
    }

    // [Math.addExact]'s overflow check, surfaced as ShapeExportException: without it, an id near
    // Int.MAX_VALUE (only reachable from a pathological/adversarial OCCT geometry subgraph or an
    // already-huge kstep-core structure, but not provably unreachable) would silently wrap to a
    // negative bridge-entity id here, which Part21Renderer now rejects — but only much later, at
    // render time, with a message that looks like a renderer bug rather than an id-allocation bug
    // in this merge. See ADR-0009's "injection across the export boundary" / instance-id integrity.
    private fun addExactId(
        id: Int,
        delta: Int,
    ): Int =
        try {
            Math.addExact(id, delta)
        } catch (e: ArithmeticException) {
            throw ShapeExportException(
                "bridge-entity id allocation overflowed a 32-bit Int while adding $delta to geometry id #$id",
                e,
            )
        }

    private const val MAX_ECHOED_NAME = 80

    /** Upper bound on shapes per export (DoS guard, ADR-0027). */
    const val MAX_SHAPES: Int = 256

    /** Upper bound on PMI items (datums, distances, sizes and tolerances) over all parts of one export (DoS guard, ADR-0164). */
    const val MAX_PMI_ITEMS_TOTAL: Int = 4096

    /** Upper bound on the summed geometry instance count over all shapes (DoS guard, ADR-0027). */
    const val MAX_TOTAL_GEOMETRY_INSTANCES: Int = 5_000_000

    /** Multi-shape [exportToFile]; see the multi-root [export]. */
    fun exportToFile(
        header: Part21Header,
        roots: List<Any>,
        assignments: List<ShapeAssignment>,
        target: Path,
        placements: List<UsagePlacement> = emptyList(),
        usageStyles: List<UsageStyle> = emptyList(),
        sketches: List<SketchAssignment> = emptyList(),
        pmi: List<PartPmi> = emptyList(),
        mechanisms: List<Mechanism> = emptyList(),
        validationProperties: Boolean = false,
        revisionStatuses: List<RevisionStatusAssignment> = emptyList(),
        revisionSequences: List<RevisionSequence> = emptyList(),
        usageEffectivities: List<UsageEffectivity> = emptyList(),
        configurations: List<ConfigurationItem> = emptyList(),
        changeRequests: List<ChangeRequest> = emptyList(),
        changeOrders: List<ChangeOrder> = emptyList(),
    ): Path {
        val text =
            export(
                header,
                roots,
                assignments,
                placements,
                usageStyles,
                sketches,
                pmi,
                mechanisms,
                validationProperties,
                revisionStatuses,
                revisionSequences,
                usageEffectivities,
                configurations,
                changeRequests,
                changeOrders,
            )
        return AtomicFileWriter.writeString(target, text)
    }

    /** [export] plus writing the result to [target]. Returns the absolute, normalized path actually written. */
    fun exportToFile(
        header: Part21Header,
        assignment: ShapeAssignment,
        target: Path,
    ): Path {
        val text = export(header, assignment)
        return AtomicFileWriter.writeString(target, text)
    }

    private class WrittenStep(
        val text: String,
        /** face index -> entity number OCCT gave its ADVANCED_FACE (empty without PMI) */
        val faceNumbers: Map<Int, Int>,
    )

    // Owner-only-permissions, unpredictable-named temp directory (Files.createTempDirectory),
    // never a fixed shared-/tmp path — a fixed name would be a symlink/TOCTOU target for the
    // path OcctShape.writeStepFile is about to (over)write. Always removed in `finally`, whether
    // the native write succeeds or throws.
    private fun writeOcctStepText(
        assignment: ShapeAssignment,
        pmiFaces: List<Int>,
    ): WrittenStep {
        val tempDir = Files.createTempDirectory("kstep-shape-")
        try {
            val stepFile = tempDir.resolve("occt.step")
            val numbers =
                assignment.shape.writeStepFileWithFaceNumbers(
                    stepFile,
                    style = assignment.style,
                    faceIndices = pmiFaces,
                )
            return WrittenStep(Files.readString(stepFile), numbers)
        } finally {
            deleteRecursively(tempDir)
        }
    }

    /**
     * Removes line breaks that lie inside `'...'` string literals (a doubled apostrophe stays a literal apostrophe).
     * Linear, no allocation beyond the result.
     */
    internal fun unwrapStringLiterals(text: String): String {
        if (text.indexOf('\n') < 0 && text.indexOf('\r') < 0) return text
        val out = StringBuilder(text.length)
        var inString = false
        for (c in text) {
            if (c == '\'') inString = !inString
            if (inString && (c == '\n' || c == '\r')) continue
            out.append(c)
        }
        return out.toString()
    }

    private fun deleteRecursively(root: Path) {
        try {
            Files.walkFileTree(
                root,
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(
                        file: Path,
                        attrs: BasicFileAttributes,
                    ): java.nio.file.FileVisitResult {
                        Files.deleteIfExists(file)
                        return java.nio.file.FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(
                        dir: Path,
                        exc: IOException?,
                    ): java.nio.file.FileVisitResult {
                        Files.deleteIfExists(dir)
                        return java.nio.file.FileVisitResult.CONTINUE
                    }
                },
            )
        } catch (e: IOException) {
            // Best-effort cleanup only -- a leftover temp dir under the JVM's own temp root is
            // not a correctness issue for the export itself, so this never escalates to a
            // thrown exception that would mask the real export result/failure.
            logger.warn(e) { "Failed to fully delete temporary directory $root" }
        }
    }
}
