package dev.kstep.shape.importer

import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.LengthUnitState
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctExternalReferenceException
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctImportLimitException
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctStepDocument
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.OcctUnitException
import dev.kstep.geometry.Placement
import dev.kstep.geometry.RgbColor
import dev.kstep.geometry.StepImportLimits
import dev.kstep.geometry.XcafNode
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.geometry.XcafStyleTarget
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21ReadLimits
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Reads a STEP file back into a kSTEP model (ADR-0030, Welle K).
 *
 * OCCT's XCAF reader is the authority for structure, shape and placement; the typed Part 21 layer only
 * enriches the result with the product and usage identifiers (best effort, never fatal). Every failure
 * is a [StepImportResult.Failure] with a stable [StepImportErrorKind]; this object never throws for bad
 * input. A [StepImportResult.Success] owns native shapes -- close its model.
 */
object StepImporter {
    private const val LENGTH_UNIT = "mm"

    internal const val NON_RIGID_WARNING =
        "some placements carry scaling, a reflection or numeric noise; those occurrences are not placed"

    /** Upper bound of solids per part for which a per-body summary is computed (mirrors the native limit). */
    internal const val MAX_BODY_SUMMARIES = 1024

    /**
     * Per-solid summary of a multi-solid part, or `null` for a single-solid part. A part with more than
     * [limit] solids gets no summary and a warning instead of failing the whole import. Computing the
     * summary takes the native lock and one VolumeProperties pass per solid, so up to [limit] solids add
     * noticeable import time; this is accepted.
     */
    internal fun bodiesOf(
        shape: OcctShape,
        partName: String,
        warnings: MutableList<String>,
        limit: Int = MAX_BODY_SUMMARIES,
        colorsBySolid: Map<Int, RgbColor> = emptyMap(),
        layersBySolid: Map<Int, List<String>> = emptyMap(),
    ): List<ImportedBody>? {
        val solids = shape.topology.solids
        if (solids <= 1) return null
        if (solids > limit) {
            warnings.add("bodies omitted for part '$partName': $solids solids exceed $limit")
            return null
        }
        // solidSummaries enumerates solids in OCCT's MapShapes(SOLID) order, the same order as the style sub-indices.
        return OcctKernel.solidSummaries(shape).mapIndexed { i, summary ->
            ImportedBody(summary.volume, summary.faces, colorsBySolid[i], layersBySolid[i].orEmpty())
        }
    }

    /** A Kotlin-side structural limit (assembly depth, expanded occurrence count) was exceeded. */
    internal class LimitExceeded(
        message: String,
    ) : Exception(message)

    /** Result of [expand]: the flattened part occurrences and whether any of them has a non-rigid placement. */
    internal class Expansion(
        val occurrences: List<ImportedOccurrence>,
        val nonRigidSeen: Boolean,
    )

    /** Validates [rawPath] (see [StepInputValidation.readValidated]) and imports the file's bytes. */
    fun read(rawPath: String): StepImportResult =
        try {
            read(StepInputValidation.readValidated(rawPath))
        } catch (e: StepInputException) {
            StepImportResult.Failure(e.kind, e.message.orEmpty())
        }

    /** Imports STEP file [content] (the raw bytes). */
    fun read(content: ByteArray): StepImportResult =
        read(content, StepImportLimits.MAX_ASSEMBLY_DEPTH, StepImportLimits.MAX_EXPANDED_OCCURRENCES)

    /** As [read], with explicit Kotlin-side expansion limits (tests use this to hit [LimitExceeded] cheaply). */
    internal fun read(
        content: ByteArray,
        maxDepth: Int,
        maxOccurrences: Int,
    ): StepImportResult = readImpl(content, maxDepth, maxOccurrences, null, null)

    /** As [read] with a path, with opt-in limits (ADR-0120). Never throws for bad input. */
    fun read(
        rawPath: String,
        options: StepImportOptions,
    ): StepImportResult =
        try {
            read(StepInputValidation.readValidated(rawPath, options.maxBytes), options)
        } catch (e: StepInputException) {
            StepImportResult.Failure(e.kind, e.message.orEmpty())
        }

    /** As [read] with the raw bytes, with opt-in limits (ADR-0120). Never throws for bad input. */
    fun read(
        content: ByteArray,
        options: StepImportOptions,
    ): StepImportResult = read(content, options, System::nanoTime)

    /** Test seam: [read] with an injected clock (nanoseconds). */
    internal fun read(
        content: ByteArray,
        options: StepImportOptions,
        nanoTime: () -> Long,
    ): StepImportResult {
        if (content.size > options.maxBytes) {
            return StepImportResult.Failure(
                StepImportErrorKind.FILE_TOO_LARGE,
                "content is larger than ${options.maxBytes} bytes",
            )
        }
        return readImpl(
            content,
            StepImportLimits.MAX_ASSEMBLY_DEPTH,
            StepImportLimits.MAX_EXPANDED_OCCURRENCES,
            options,
            ImportDeadline.startOrNull(options.timeout, nanoTime),
        )
    }

    private fun readImpl(
        content: ByteArray,
        maxDepth: Int,
        maxOccurrences: Int,
        options: StepImportOptions?,
        deadline: ImportDeadline?,
    ): StepImportResult {
        val prescan =
            try {
                if (options == null) {
                    StepInputValidation.prescan(content)
                } else {
                    StepInputValidation.prescan(content, options.maxEntities, deadline)
                }
            } catch (e: StepInputException) {
                return StepImportResult.Failure(e.kind, e.message.orEmpty())
            } catch (e: LimitExceeded) {
                return StepImportResult.Failure(StepImportErrorKind.LIMIT_EXCEEDED, e.message.orEmpty())
            }
        val availability = OcctKernel.availability()
        if (availability !is OcctAvailability.Available) {
            val reason = (availability as OcctAvailability.Unavailable).reason
            return StepImportResult.Failure(
                StepImportErrorKind.GEOMETRY_UNAVAILABLE,
                "OCCT geometry kernel is not available: ${StepInputValidation.sanitize(reason)}",
            )
        }
        val owned = mutableListOf<OcctShape>()
        return try {
            deadline?.check()
            OcctKernel.readStep(content).use { doc ->
                deadline?.check()
                build(content, prescan, doc, owned, maxDepth, maxOccurrences, deadline)
            }
        } catch (e: LimitExceeded) {
            owned.forEach { it.close() }
            StepImportResult.Failure(StepImportErrorKind.LIMIT_EXCEEDED, e.message.orEmpty())
        } catch (e: OcctImportLimitException) {
            owned.forEach { it.close() }
            StepImportResult.Failure(
                StepImportErrorKind.LIMIT_EXCEEDED,
                StepInputValidation.sanitize(e.message.orEmpty()),
            )
        } catch (e: OcctExternalReferenceException) {
            owned.forEach { it.close() }
            StepImportResult.Failure(
                StepImportErrorKind.EXTERNAL_REFERENCE_REJECTED,
                "the file references external documents; external references are not followed",
            )
        } catch (e: OcctUnitException) {
            owned.forEach { it.close() }
            StepImportResult.Failure(
                StepImportErrorKind.UNIT_UNRESOLVED,
                StepInputValidation.sanitize(
                    e.message
                        .orEmpty()
                        .removePrefix("unit:")
                        .trim(),
                ),
            )
        } catch (e: OcctUnavailableException) {
            owned.forEach { it.close() }
            StepImportResult.Failure(
                StepImportErrorKind.GEOMETRY_UNAVAILABLE,
                StepInputValidation.sanitize(e.message.orEmpty()),
            )
        } catch (e: OcctGeometryException) {
            owned.forEach { it.close() }
            StepImportResult.Failure(StepImportErrorKind.READ_FAILED, "OCCT could not read the file")
        } catch (e: IllegalArgumentException) {
            owned.forEach { it.close() }
            StepImportResult.Failure(StepImportErrorKind.READ_FAILED, StepInputValidation.sanitize(e.message.orEmpty()))
        } catch (e: IllegalStateException) {
            owned.forEach { it.close() }
            StepImportResult.Failure(StepImportErrorKind.READ_FAILED, StepInputValidation.sanitize(e.message.orEmpty()))
        }
    }

    private class Frame(
        val nodeIndex: Int,
        val path: List<String>,
        val chain: List<ImportedPlacement>,
        val depth: Int,
        /**
         * Instance colours of the components on the way from the root, outermost first (ADR-0046); one entry per
         * component, `null` where the component has none. The last entry is the occurrence's own component.
         */
        val instanceColors: List<RgbColor?> = emptyList(),
    )

    private fun build(
        content: ByteArray,
        prescan: StepPrescan,
        doc: OcctStepDocument,
        owned: MutableList<OcctShape>,
        maxDepth: Int,
        maxOccurrences: Int,
        deadline: ImportDeadline? = null,
    ): StepImportResult {
        val nodes = doc.nodes
        val warnings = mutableListOf<String>()
        if (nodes.none { it.kind == XcafNodeKind.PART && it.hasShape }) {
            return StepImportResult.Failure(
                StepImportErrorKind.NO_CONTENT,
                "the file contains no geometry OCCT could read (structure-only import is not supported yet)",
            )
        }
        deadline?.check()
        val parsed = enrich(content, warnings)
        val enrichment = parsed.enrichment
        deadline?.check()
        val revisions =
            parsed.instances?.let { RevisionReader.examine(it, deadline) }
                ?: RevisionReader.notRead("the file could not be parsed for revisions (size limit or syntax)")
        warnings.addAll(revisionWarnings(revisions.summary))

        val componentNames = nodes.filter { it.kind == XcafNodeKind.COMPONENT }.map { it.name }
        val effectivity = parsed.instances?.let { EffectivityReader.examine(it, deadline).assign(componentNames) }
        val effectivityOfName = effectivity?.first.orEmpty()
        effectivity?.let { warnings.addAll(effectivityWarnings(it.second)) }

        val configurations = parsed.instances?.let { ConfigurationReader.examine(it, deadline).summary }
        configurations?.let { warnings.addAll(configurationWarnings(it)) }

        val changes = parsed.instances?.let { ChangeReader.examine(it, deadline).summary }
        changes?.let { warnings.addAll(changeWarnings(it)) }

        val denseIndex = denseIndices(nodes)
        val componentsByParent = nodes.filter { it.kind == XcafNodeKind.COMPONENT }.groupBy { it.parentIndex }

        val colorsByNode = doc.colors.groupBy { it.nodeIndex }
        val layersByNode = doc.layers.groupBy { it.nodeIndex }

        fun instanceColourOf(node: XcafNode): RgbColor? =
            colorsByNode[node.index]?.firstOrNull { it.target == XcafStyleTarget.INSTANCE }?.color
        val parts = mutableListOf<ImportedPart>()
        for (node in nodes.filter { it.kind == XcafNodeKind.PART }) {
            deadline?.check()
            var shape: OcctShape? = null
            if (node.hasShape) {
                shape = doc.partShape(node.index)
                owned.add(shape)
            }
            val colors = colorsByNode[node.index].orEmpty()
            val layers = layersByNode[node.index].orEmpty()
            val solidColors =
                colors.filter { it.target == XcafStyleTarget.SOLID }.associate { it.subIndex to it.color }
            val solidLayers =
                layers
                    .filter { it.target == XcafStyleTarget.SOLID }
                    .groupBy({ it.subIndex }, { it.layer })
                    .mapValues { e -> e.value.distinct().sorted() }
            val bodies = shape?.let { bodiesOf(it, node.name, warnings, MAX_BODY_SUMMARIES, solidColors, solidLayers) }
            val partColor =
                colors.firstOrNull { it.target == XcafStyleTarget.PART }?.color
                    ?: if (shape != null && shape.topology.solids == 1) solidColors[0] else null
            val partLayers =
                (
                    layers.filter { it.target == XcafStyleTarget.PART }.map { it.layer } +
                        if (shape != null && shape.topology.solids == 1) solidLayers[0].orEmpty() else emptyList()
                ).distinct().sorted()
            val faceColors = colors.filter { it.target == XcafStyleTarget.FACE }.associate { it.subIndex to it.color }
            val faceLayers =
                layers
                    .filter { it.target == XcafStyleTarget.FACE }
                    .groupBy({ it.subIndex }, { it.layer })
                    .mapValues { e -> e.value.distinct().sorted() }
            val faceStyles =
                (faceColors.keys + faceLayers.keys).sorted().map {
                    ImportedFaceStyle(it, faceColors[it], faceLayers[it].orEmpty())
                }
            val edgeStyles =
                colors
                    .filter { it.target == XcafStyleTarget.EDGE }
                    .associate { it.subIndex to it.color }
                    .toSortedMap()
                    .map { (index, c) -> ImportedEdgeStyle(index, c) }
            parts.add(
                ImportedPart(
                    index = parts.size,
                    name = node.name,
                    productId = enrichment.productId(node.name),
                    shape = shape,
                    volume = shape?.volume,
                    topology = shape?.topology,
                    boundingBox = shape?.boundingBox,
                    bodies = bodies,
                    color = partColor,
                    layers = partLayers,
                    faceStyles = faceStyles,
                    edgeStyles = edgeStyles,
                    surfaceTypes = shape?.let { OcctKernel.surfaceTypeCounts(it) },
                    revision = revisions.byProductName[node.name],
                ),
            )
        }

        val assemblies = mutableListOf<ImportedAssembly>()
        for (node in nodes.filter { it.kind == XcafNodeKind.ASSEMBLY }) {
            val components =
                componentsByParent[node.index].orEmpty().mapNotNull { comp ->
                    val referred = comp.referredIndex?.let { nodes[it] } ?: return@mapNotNull null
                    ImportedComponent(
                        name = comp.name,
                        usageId = enrichment.usageId(comp.name),
                        childKind = referred.kind,
                        childIndex = denseIndex[referred.index],
                        local = localPlacement(comp),
                        color = instanceColourOf(comp),
                        effectivity = effectivityOfName[comp.name],
                    )
                }
            assemblies.add(
                ImportedAssembly(
                    assemblies.size,
                    node.name,
                    enrichment.productId(node.name),
                    components,
                    revisions.byProductName[node.name],
                ),
            )
        }

        val rootNodes = nodes.filter { it.freeRoot && it.kind != XcafNodeKind.COMPONENT }
        val roots = rootNodes.map { ImportedRoot(it.kind, denseIndex[it.index]) }

        val expansion =
            expand(
                nodes,
                maxDepth,
                maxOccurrences,
                instanceColorOf = { instanceColourOf(it) },
                partColorOf = { parts[it].color },
                deadline = deadline,
            ) { partIndex, global -> globalBox(parts[partIndex].shape, global, owned) }
        val occurrences = expansion.occurrences
        if (expansion.nonRigidSeen) {
            warnings.add(NON_RIGID_WARNING)
        }

        val volume = totalVolume(occurrences, parts)
        val totalBox: BoundingBox? = occurrences.mapNotNull { it.boundingBox }.reduceOrNull { a, b -> a.union(b) }

        if (doc.stats.unknownEntityCount > 0) {
            warnings.add(
                "${doc.stats.unknownEntityCount} unknown entity instances of types " +
                    "${doc.stats.unknownEntityTypes.joinToString(", ")}, ignored",
            )
        }
        deadline?.check()
        val pmi =
            parsed.instances?.let { ImportedPmiReader.read(it, parts.size, deadline) }
                ?: ImportedPmiReader.notRead(parsed.skipReason ?: "the file could not be parsed for PMI")
        // Colours and layers are imported since ADR-0038, PMI of the kSTEP layout since ADR-0164 wave 6f; only categories
        // still ignored are named here.
        val readPmi = pmi.status == ImportedPmiStatus.READ
        // PMI the reader neither read nor counted as unrecognised (e.g. simple DIMENSIONAL_* subtypes the prescan counts but
        // the reader does not treat as roots) must still be reported, never dropped silently.
        val prescanPmi = prescan.ignoredCategories["pmi"] ?: 0
        val pmiSilentlyDropped = pmi.droppedSilently(prescanPmi)
        val notImported =
            prescan.ignoredCategories.filterKeys {
                it != "colours" && it != "layers" && !(readPmi && it == "pmi" && !pmiSilentlyDropped)
            }
        if (notImported.isNotEmpty()) {
            warnings.add(
                "ignored (not imported): " + notImported.entries.joinToString(", ") { "${it.key} (${it.value})" },
            )
        }
        if (!readPmi && prescanPmi > 0) warnings.add("PMI not read: ${pmi.reason}")
        if (pmi.unrecognised > 0) {
            warnings.add(
                "${pmi.unrecognised} PMI items not recognised " +
                    "(only the AP242 layout kSTEP writes, in millimetres, is read), ignored",
            )
        }
        if (pmi.truncated) warnings.add("PMI truncated after ${ImportedPmiReader.MAX_IMPORT_PMI_ITEMS} items")

        deadline?.check()
        val validationProperties =
            parsed.instances?.let { instances ->
                ValidationPropertyCheck.examine(
                    instances,
                    parts.filter { it.shape != null },
                    assemblies.mapTo(HashSet()) { it.name },
                    deadline,
                )
            } ?: ValidationPropertyCheck.unchecked("the file could not be parsed for validation properties")
        warnings.addAll(validationWarnings(validationProperties))

        deadline?.check()
        val kinematics =
            parsed.instances?.let { ImportedKinematicsReader.examine(it, deadline) }
                ?: ImportedKinematicsReader.notRead(KINEMATICS_NOT_PARSED)
        warnings.addAll(kinematicsWarnings(kinematics))

        val unit = doc.lengthUnitInfo
        when (unit.state) {
            LengthUnitState.MISSING -> warnings.add("the file declares no length unit; OCCT read it as millimetres")
            LengthUnitState.MIXED ->
                warnings.add(
                    "the file uses different length units in different contexts (${unit.names.joinToString(", ")}); " +
                        "each was converted to mm",
                )
            LengthUnitState.DECLARED -> Unit
        }
        val style = doc.styleStats
        if (style.unattached > 0) {
            warnings.add("${style.unattached} colour/layer assignments could not be attached to a part, body or face")
        }
        if (style.instanceStylesIgnored > 0) {
            warnings.add(
                "${style.instanceStylesIgnored} layer/curve-colour assignments on assembly instances are not reported",
            )
        }
        if (style.truncated > 0) warnings.add("presentation data truncated")
        val presentation =
            ImportPresentation(
                coloredTargets = doc.colors.size,
                layerAssignments = doc.layers.size,
                layerNames = doc.layerNames.sorted(),
                unattached = style.unattached,
                instanceStylesIgnored = style.instanceStylesIgnored,
                truncated = style.truncated,
            )

        val model =
            ImportedStepModel(
                prescan = prescan,
                stats = doc.stats,
                lengthUnit = LENGTH_UNIT,
                structureSource = StructureSource.XCAF,
                parts = parts,
                assemblies = assemblies,
                roots = roots,
                occurrences = occurrences,
                totals = ImportedTotals(occurrences.size, volume, totalBox),
                warnings = warnings,
                sourceLengthUnit = unit,
                presentation = presentation,
                pmi = pmi,
                validationProperties = validationProperties,
                kinematics = kinematics,
                revisions = revisions.summary,
                effectivities = effectivity?.second,
                configurations = configurations,
                changes = changes,
            )
        return StepImportResult.Success(model)
    }

    private const val KINEMATICS_NOT_PARSED = "the file could not be parsed for kinematics (size limit or syntax)"

    private const val MAX_WARNING_TYPES = 16

    // counts and entity names only, no other text of the file and no number of it
    internal fun kinematicsWarnings(kinematics: ImportedKinematics): List<String> =
        when (kinematics.status) {
            KinematicsReadStatus.READ, KinematicsReadStatus.NONE -> emptyList()
            KinematicsReadStatus.NOT_READ ->
                listOf(
                    "kinematics not read: ${kinematics.reason}; it is unknown whether the file contains a mechanism",
                )
            KinematicsReadStatus.UNSUPPORTED, KinematicsReadStatus.INVALID ->
                buildList {
                    add("kinematics: not fully read (${kinematics.status.name.lowercase(Locale.ROOT)})")
                    val joints =
                        kinematics.mechanisms.flatMap { it.joints }.filter { it.status != KinematicsReadStatus.READ }
                    if (joints.isNotEmpty()) {
                        val types = joints.mapNotNullTo(LinkedHashSet()) { it.pairEntity }
                        add("kinematics: ${joints.size} joint(s) not read" + typeList(types.toList(), false))
                    }
                    if (kinematics.unrecognised > 0) {
                        add(
                            "kinematics: ${kinematics.unrecognised} other kinematic instance(s) not read" +
                                typeList(kinematics.unrecognisedTypes, kinematics.unrecognisedTypesTruncated),
                        )
                    }
                }
        }

    private fun typeList(
        types: List<String>,
        truncated: Boolean,
    ): String {
        if (types.isEmpty()) return ""
        val more = if (truncated || types.size > MAX_WARNING_TYPES) " and more" else ""
        return " (types: ${types.take(MAX_WARNING_TYPES).joinToString(", ")}$more)"
    }

    // counts only, no text of the file
    internal fun revisionWarnings(revisions: ImportedRevisions): List<String> =
        buildList {
            if (revisions.unrecognised > 0) {
                add("revisions: ${revisions.unrecognised} approval assignment(s) or item(s) not recognised")
            }
            if (revisions.truncated) {
                add(
                    "revisions truncated: not all approval assignments were read (limits: " +
                        "${RevisionReader.MAX_ASSIGNMENTS} assignments, " +
                        "${RevisionReader.MAX_ITEMS_PER_ASSIGNMENT} items each)",
                )
            }
            if (revisions.relationshipsUnrecognised > 0) {
                add("revisions: ${revisions.relationshipsUnrecognised} sequence relationship(s) not recognised")
            }
            if (revisions.sequenceTruncated) {
                add("revision sequences not read: more than ${RevisionReader.MAX_RELATIONSHIPS} relationships")
            }
            if (revisions.detailsTruncated) {
                add(
                    "revision approvers and dates not read: more than " +
                        "${RevisionReader.MAX_APPROVAL_DETAILS} approver and date records",
                )
            }
        }

    // counts only, no text of the file
    internal fun effectivityWarnings(effectivities: ImportedEffectivities): List<String> =
        buildList {
            if (effectivities.status == EffectivityReadStatus.NOT_READ) {
                add("effectivities not read: ${effectivities.reason}")
            }
            if (effectivities.unrecognised > 0) {
                add("effectivities: ${effectivities.unrecognised} effectivity instance(s) not recognised")
            }
            if (effectivities.notEvaluated > 0) {
                add("effectivities: ${effectivities.notEvaluated} effectivity instance(s) not evaluated")
            }
            if (effectivities.truncated) {
                add("effectivities truncated: more than ${EffectivityReader.MAX_EFFECTIVITIES} effectivity instances")
            }
        }

    // counts only, no text of the file
    internal fun configurationWarnings(configurations: ImportedConfigurations): List<String> =
        buildList {
            if (configurations.status == ConfigurationReadStatus.NOT_READ) {
                add("configurations not read: ${configurations.reason}")
            }
            if (configurations.unrecognised > 0) {
                add("configurations: ${configurations.unrecognised} instance(s) or reference(s) not recognised")
            }
            if (configurations.notEvaluated > 0) {
                add("configurations: ${configurations.notEvaluated} complex instance(s) not evaluated")
            }
            if (configurations.truncated) {
                add(
                    "configurations truncated: more than ${ConfigurationReader.MAX_ITEMS} items, " +
                        "${ConfigurationReader.MAX_DESIGNS_TOTAL} designs or the instance limit",
                )
            }
        }

    // counts only, no text of the file
    internal fun changeWarnings(changes: ImportedChanges): List<String> =
        buildList {
            if (changes.status == ChangeReadStatus.NOT_READ) {
                add("change requests not read: ${changes.reason}")
            }
            if (changes.unrecognised > 0) {
                add("change requests: ${changes.unrecognised} instance(s) or reference(s) not recognised")
            }
            if (changes.notEvaluated > 0) {
                add("change requests: ${changes.notEvaluated} instance(s) or reference(s) not evaluated")
            }
            if (changes.truncated) {
                add(
                    "change requests truncated: more than ${ChangeReader.MAX_REQUESTS} requests, " +
                        "${ChangeReader.MAX_ORDERS} orders, ${ChangeReader.MAX_REVISIONS_TOTAL} revisions or " +
                        "the instance limit",
                )
            }
        }

    // counts only, no text of the file
    private fun validationWarnings(checked: ImportedValidationProperties): List<String> =
        buildList {
            if (checked.status == ValidationStatus.DEVIATION) {
                val deviating = checked.parts.count { it.status == ValidationStatus.DEVIATION }
                add("validation properties: $deviating part(s) deviate from the geometry")
            }
            if (checked.truncated) {
                add("validation properties truncated after ${ValidationPropertyReader.MAX_PROPERTIES}")
            }
            if (checked.unassigned > 0) {
                add("validation properties: ${checked.unassigned} could not be assigned to a part, not compared")
            }
        }

    /**
     * Sum of the part volumes over all occurrences, or `null` if there is no occurrence, an occurrence is
     * not rigidly placed, or a part has no volume (a total over unplaced or shapeless parts would mislead).
     */
    internal fun totalVolume(
        occurrences: List<ImportedOccurrence>,
        parts: List<ImportedPart>,
    ): Double? =
        occurrences
            .takeIf { occ -> occ.isNotEmpty() && occ.all { it.global.rigid && parts[it.partIndex].volume != null } }
            ?.sumOf { parts[it.partIndex].volume!! }

    /** Dense per-kind index of every PART / ASSEMBLY node (-1 for components). */
    private fun denseIndices(nodes: List<XcafNode>): IntArray {
        val denseIndex = IntArray(nodes.size) { -1 }
        var partCount = 0
        var assemblyCount = 0
        for (node in nodes) {
            when (node.kind) {
                XcafNodeKind.PART -> denseIndex[node.index] = partCount++
                XcafNodeKind.ASSEMBLY -> denseIndex[node.index] = assemblyCount++
                XcafNodeKind.COMPONENT -> Unit
            }
        }
        return denseIndex
    }

    /**
     * Iterative DFS expansion of the assembly DAG from the free roots into part occurrences, bounded in
     * depth and size. Independent of OCCT: [boxOf] supplies the global bounding box of a part occurrence.
     *
     * @throws LimitExceeded if the nesting exceeds [maxDepth] (a cycle shows up this way) or more than
     *   [maxOccurrences] part occurrences result.
     */
    internal fun expand(
        nodes: List<XcafNode>,
        maxDepth: Int = StepImportLimits.MAX_ASSEMBLY_DEPTH,
        maxOccurrences: Int = StepImportLimits.MAX_EXPANDED_OCCURRENCES,
        instanceColorOf: (XcafNode) -> RgbColor? = { null },
        partColorOf: (partIndex: Int) -> RgbColor? = { null },
        deadline: ImportDeadline? = null,
        boxOf: (partIndex: Int, global: ImportedPlacement) -> BoundingBox?,
    ): Expansion {
        val denseIndex = denseIndices(nodes)
        val componentsByParent = nodes.filter { it.kind == XcafNodeKind.COMPONENT }.groupBy { it.parentIndex }
        val rootNodes = nodes.filter { it.freeRoot && it.kind != XcafNodeKind.COMPONENT }
        val occurrences = mutableListOf<ImportedOccurrence>()
        val stack = ArrayDeque<Frame>()
        for (root in rootNodes.asReversed()) stack.addFirst(Frame(root.index, emptyList(), emptyList(), 0))
        var nonRigidSeen = false
        var frames = 0
        while (stack.isNotEmpty()) {
            if (deadline != null && (++frames and 0xFF) == 0) deadline.check()
            val frame = stack.removeFirst()
            if (frame.depth > maxDepth) {
                throw LimitExceeded("assembly nesting deeper than $maxDepth levels (cycle or deep nesting)")
            }
            val node = nodes[frame.nodeIndex]
            when (node.kind) {
                XcafNodeKind.PART -> {
                    if (occurrences.size >= maxOccurrences) {
                        throw LimitExceeded("more than $maxOccurrences part occurrences after expansion")
                    }
                    val global = composeGlobal(frame.chain)
                    if (!global.rigid) nonRigidSeen = true
                    val partIndex = denseIndex[node.index]
                    occurrences.add(
                        ImportedOccurrence(
                            path = frame.path,
                            partIndex = partIndex,
                            global = global,
                            boundingBox = boxOf(partIndex, global),
                            // own component colour > part colour > colours of outer sub-assembly components, innermost
                            // first (ADR-0046 D5; the order OCCT's own presentation logic measures)
                            color =
                                frame.instanceColors.lastOrNull()
                                    ?: partColorOf(partIndex)
                                    ?: frame.instanceColors.dropLast(1).lastOrNull { it != null },
                        ),
                    )
                }
                XcafNodeKind.ASSEMBLY -> {
                    val comps = componentsByParent[node.index].orEmpty()
                    for (comp in comps.asReversed()) {
                        val referred = comp.referredIndex ?: continue
                        stack.addFirst(
                            Frame(
                                referred,
                                frame.path + comp.name,
                                frame.chain + localPlacement(comp),
                                frame.depth + 1,
                                frame.instanceColors + instanceColorOf(comp),
                            ),
                        )
                    }
                }
                XcafNodeKind.COMPONENT -> Unit
            }
        }
        return Expansion(occurrences, nonRigidSeen)
    }

    private fun localPlacement(node: XcafNode): ImportedPlacement {
        val placement =
            if (node.rigid) {
                try {
                    Placement.fromRowMajor3x4(node.localMatrix)
                } catch (e: IllegalArgumentException) {
                    null
                }
            } else {
                null
            }
        return ImportedPlacement(placement, node.localMatrix, placement != null)
    }

    /**
     * Global placement of a part reached through components `L1` (outermost) ... `Ln` (innermost):
     * a point is moved by `Ln` first, then outwards, i.e. `Ln.then(L(n-1))...then(L1)`.
     */
    private fun composeGlobal(chain: List<ImportedPlacement>): ImportedPlacement {
        if (chain.isEmpty()) return IDENTITY_PLACEMENT
        if (chain.any { it.placement == null }) return ImportedPlacement(null, IDENTITY_PLACEMENT.matrix, false)
        var result = chain.last().placement!!
        for (i in chain.size - 2 downTo 0) result = result.then(chain[i].placement!!)
        return ImportedPlacement(result, result.rowMajor3x4(), true)
    }

    private val IDENTITY_PLACEMENT =
        ImportedPlacement(
            Placement.IDENTITY,
            doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0),
            true,
        )

    private fun globalBox(
        shape: OcctShape?,
        global: ImportedPlacement,
        owned: MutableList<OcctShape>,
    ): BoundingBox? {
        if (shape == null || global.placement == null) return null
        val moved = OcctKernel.transformed(shape, global.placement)
        return try {
            moved.boundingBox
        } finally {
            moved.close()
        }
    }

    /** The Part 21 text parsed once: identifier enrichment plus the instances for the PMI reader (ADR-0164 wave 6f). */
    private class ParsedText(
        val enrichment: Enrichment,
        val instances: List<Part21EntityInstance>?,
        val skipReason: String?,
    )

    private class Enrichment(
        private val productIds: Map<String, String>,
        private val usageIds: Map<String, String>,
    ) {
        fun productId(name: String): String? = productIds[name]

        fun usageId(name: String): String? = usageIds[name]
    }

    /**
     * Best-effort identifier enrichment from the typed Part 21 layer: a product/usage id is attached only when
     * the XCAF name matches exactly one PRODUCT / NEXT_ASSEMBLY_USAGE_OCCURRENCE name. Large or foreign files
     * (beyond [Part21ReadLimits.DEFAULT], ADR-0104) simply skip it, with a warning.
     */
    private fun enrich(
        content: ByteArray,
        warnings: MutableList<String>,
    ): ParsedText {
        // ISO-8859-1 decoding: one byte is one character, so the reader's length limit is a byte limit here.
        if (content.size > Part21ReadLimits.DEFAULT.maxSourceLength) {
            warnings.add("product identifiers not read: file exceeds the Part 21 reader size limit")
            return ParsedText(
                Enrichment(emptyMap(), emptyMap()),
                null,
                "file exceeds the Part 21 reader size limit",
            )
        }
        return try {
            val doc =
                Part21Reader.readRawDocument(
                    String(content, StandardCharsets.ISO_8859_1),
                    Part21ReadMode.TOLERANT,
                )
            val products = mutableMapOf<String, MutableList<String>>()
            val usages = mutableMapOf<String, MutableList<String>>()
            for (instance in doc.instances) {
                if (instance !is Part21SimpleInstance) continue
                val target =
                    when {
                        instance.entityName.equals("PRODUCT", ignoreCase = true) -> products
                        instance.entityName.equals("NEXT_ASSEMBLY_USAGE_OCCURRENCE", ignoreCase = true) -> usages
                        else -> continue
                    }
                val id = (instance.args.getOrNull(0) as? Part21Value.Str)?.text
                val name = (instance.args.getOrNull(1) as? Part21Value.Str)?.text
                if (id != null && name != null) target.getOrPut(name) { mutableListOf() }.add(id)
            }
            ParsedText(
                Enrichment(
                    products.filterValues { it.size == 1 }.mapValues { StepInputValidation.sanitize(it.value[0]) },
                    usages.filterValues { it.size == 1 }.mapValues { StepInputValidation.sanitize(it.value[0]) },
                ),
                doc.instances,
                null,
            )
        } catch (e: LimitExceeded) {
            throw e
        } catch (e: Exception) {
            warnings.add("product identifiers not read: ${e.javaClass.simpleName}")
            ParsedText(Enrichment(emptyMap(), emptyMap()), null, "the file could not be parsed for PMI")
        }
    }
}
