package dev.kstep.geometry.feature

import dev.kstep.geometry.BlendedEdges
import dev.kstep.geometry.BooleanSection
import dev.kstep.geometry.DerivedGenerationSource
import dev.kstep.geometry.ExternalGenerationSource
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.HoleWall
import dev.kstep.geometry.LoftEdge
import dev.kstep.geometry.LoftVertex
import dev.kstep.geometry.MultiRegionEdge
import dev.kstep.geometry.MultiRegionVertex
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OperandEdges
import dev.kstep.geometry.OperandFaces
import dev.kstep.geometry.PointAt
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.RegionEdge
import dev.kstep.geometry.RegionValidation
import dev.kstep.geometry.RegionVertex
import dev.kstep.geometry.SegmentAt
import dev.kstep.geometry.ShellDirection
import dev.kstep.geometry.ShellInnerEdges
import dev.kstep.geometry.ShellInnerFaces
import dev.kstep.geometry.ShellOffsetEdges
import dev.kstep.geometry.ShellOffsetFaces
import dev.kstep.geometry.describe
import dev.kstep.geometry.select.SelectorTree

/** One operation on the path from a tracked edge's source feature to its consumer: feature [nodeIndex], reading the path through its operand [operandSlot]. */
internal class TrackStep(
    val nodeIndex: Int,
    val operandSlot: Int,
)

/**
 * Result of [TrackingPlanner.plan]: for every consuming feature with a [TrackedEdges] reference,
 * the unique operation path from the source feature; and the set of features that must be built
 * with their edge history (so nothing pays for history unless something tracks).
 */
internal class TrackingPlan(
    val stepsByConsumer: Map<Int, List<TrackStep>>,
    val needsHistory: Set<Int>,
    /** Generator feature -> union of the sources its consumers name; those features are built with a generation map. */
    val namingByGenerator: Map<Int, Set<GenerationSource>> = emptyMap(),
)

/** Pure-Kotlin structural planning for [TrackedEdges] and [GeneratedEdges]; runs before any native call. */
internal object TrackingPlanner {
    /** Most final-shape face references (PMI targets, ADR-0164 wave 6b) one rebuild may resolve. */
    const val MAX_FINAL_FACES = 8

    fun plan(
        features: List<Feature>,
        finalFaces: List<FaceReference> = emptyList(),
    ): TrackingPlan {
        require(finalFaces.size <= MAX_FINAL_FACES) {
            "at most $MAX_FINAL_FACES face references may be resolved against the final shape, got ${finalFaces.size}"
        }
        val steps = HashMap<Int, List<TrackStep>>()
        val needsHistory = HashSet<Int>()
        val naming = HashMap<Int, MutableSet<GenerationSource>>()
        features.forEachIndexed { index, feature ->
            val faceReference =
                when (feature) {
                    is ShellFeature -> feature.openFaces
                    is PocketFeature -> feature.face
                    is DraftFeature -> feature.faces
                    is ThickenFeature -> feature.faces
                    is RecessFeature -> feature.faces
                    else -> null
                }
            if (faceReference is GeneratedFaces) {
                planGeneratedFaces(
                    features,
                    index,
                    faceReference,
                    (feature as DerivedFeature).baseIndices[0],
                    steps,
                    needsHistory,
                    naming,
                )
                return@forEachIndexed
            }
            val (reference, base) =
                when (feature) {
                    is SelectedFilletFeature -> feature.edges to feature.baseIndex
                    is SelectedChamferFeature -> feature.edges to feature.baseIndex
                    else -> return@forEachIndexed
                }
            if (reference is TrackedEdges) {
                val path = findPath(features, index, reference.sourceIndex, base, "TrackedEdges.sourceIndex")
                steps[index] = path
                path.forEach { needsHistory.add(it.nodeIndex) }
            } else if (reference is GeneratedEdges) {
                planGenerated(features, index, reference, base, steps, needsHistory, naming)
            }
        }
        // Wave 6b: each GeneratedFaces target of the final shape is a virtual consumer after the last feature.
        if (features.isNotEmpty()) {
            finalFaces.forEachIndexed { k, ref ->
                if (ref is GeneratedFaces) {
                    val consumer = features.size + k
                    try {
                        planGeneratedFaces(features, consumer, ref, features.lastIndex, steps, needsHistory, naming)
                    } catch (e: IllegalArgumentException) {
                        // The virtual consumer is no real feature: name it for what it is.
                        throw IllegalArgumentException(
                            (e.message ?: "invalid face reference").replace(
                                "feature[$consumer]",
                                "PMI target #${k + 1}",
                            ),
                            e,
                        )
                    }
                }
            }
        }
        return TrackingPlan(steps, needsHistory, naming)
    }

    private fun planGenerated(
        features: List<Feature>,
        consumer: Int,
        reference: GeneratedEdges,
        base: Int,
        steps: MutableMap<Int, List<TrackStep>>,
        needsHistory: MutableSet<Int>,
        naming: MutableMap<Int, MutableSet<GenerationSource>>,
    ) {
        val generator = reference.featureIndex
        require(generator in 0..base) {
            "feature[$consumer] GeneratedEdges.featureIndex $generator must refer to a position within 0..$base " +
                "(the baseIndex or an earlier feature)"
        }
        require(reference.sources.isNotEmpty()) { "feature[$consumer] GeneratedEdges needs at least one source" }
        require(reference.sources.size <= OcctKernel.MAX_NAMING_SOURCES) {
            "feature[$consumer] GeneratedEdges may name at most ${OcctKernel.MAX_NAMING_SOURCES} sources, " +
                "got ${reference.sources.size}"
        }
        // Selector trees first and iteratively: hashing, comparing or describing a hostile deep tree recurses.
        reference.sources.forEach {
            when (it) {
                is OperandEdges -> SelectorTree.validate(it.selector)
                is OperandFaces -> SelectorTree.validate(it.selector)
                is ShellInnerEdges -> SelectorTree.validate(it.selector)
                is ShellInnerFaces -> SelectorTree.validate(it.selector)
                is ShellOffsetEdges -> SelectorTree.validate(it.selector)
                is ShellOffsetFaces -> SelectorTree.validate(it.selector)
                else -> Unit
            }
        }
        require(reference.sources.toSet().size == reference.sources.size) {
            "feature[$consumer] GeneratedEdges contains duplicate sources"
        }
        val source = features[generator]
        val kind = generatorKind(source)
        require(kind != GeneratorKind.NONE) {
            val name = source::class.simpleName
            val why =
                if (source is RecessFeature) {
                    "recess modifies edges one-to-one but generates none (ADR-0112); name the edge at its generator " +
                        "before the step -- it is followed through"
                } else if (source is DraftFeature || source is ThickenFeature) {
                    "draft/thicken modify edges one-to-one but generate none (ADR-0109); name the edge at its " +
                        "generator before the step -- it is followed through"
                } else if (source is MirrorFeature || source is ScaleFeature) {
                    "mirror/scale copy edges but generate none; name the edge at its generator before the step -- " +
                        "GeneratedEdges(featureIndex = <generator>) is followed through the mirror/scale step"
                } else {
                    "it generates no named edges (only extrude/revolve of a profile or region, sweep, loft, " +
                        "external features that support naming, pocket, fillet, chamfer, boolean, hole and shell can be generators)"
                }
            "feature[$consumer] GeneratedEdges.featureIndex $generator ($name) cannot be a generator: $why"
        }
        requireSourcesFit(consumer, generator, source, kind, reference)
        naming.getOrPut(generator) { LinkedHashSet() }.addAll(reference.sources)
        if (generator < base) {
            val path = findPath(features, consumer, generator, base, "GeneratedEdges.featureIndex")
            steps[consumer] = path
            path.forEach { needsHistory.add(it.nodeIndex) }
        } else {
            steps[consumer] = emptyList()
        }
    }

    /**
     * Plans a [GeneratedFaces] reference (ADR-0134) with the SAME maps as [GeneratedEdges]: the sources join the
     * generator's naming set, the operation path joins [steps] / [needsHistory]. All structural refusals happen here,
     * before any native call.
     */
    private fun planGeneratedFaces(
        features: List<Feature>,
        consumer: Int,
        reference: GeneratedFaces,
        base: Int,
        steps: MutableMap<Int, List<TrackStep>>,
        needsHistory: MutableSet<Int>,
        naming: MutableMap<Int, MutableSet<GenerationSource>>,
    ) {
        val generator = reference.featureIndex
        val where = "feature[$consumer] GeneratedFaces.featureIndex $generator"
        require(generator in 0..base) {
            "feature[$consumer] GeneratedFaces.featureIndex $generator must refer to a position within 0..$base " +
                "(the baseIndex or an earlier feature)"
        }
        require(reference.sources.isNotEmpty()) { "feature[$consumer] GeneratedFaces needs at least one source" }
        require(reference.sources.size <= OcctKernel.MAX_NAMING_SOURCES) {
            "feature[$consumer] GeneratedFaces may name at most ${OcctKernel.MAX_NAMING_SOURCES} sources, " +
                "got ${reference.sources.size}"
        }
        // Selector trees first and iteratively: hashing, comparing or describing a hostile deep tree recurses.
        reference.within?.let { SelectorTree.validate(it) }
        require(reference.sources.toSet().size == reference.sources.size) {
            "feature[$consumer] GeneratedFaces contains duplicate sources"
        }
        val role = reference.role
        require(role == GeneratedRole.SIDE || role == GeneratedRole.START || role == GeneratedRole.END) {
            "$where: role $role does not name a face; use SIDE (lateral face), START or END (cap face) (ADR-0134)"
        }
        reference.sources.forEach { source ->
            require(source !is DerivedGenerationSource) {
                "$where: ${source.describe()} names a derived feature; face names of derived generators are not " +
                    "covered (ADR-0134, open)"
            }
            require(
                source is ProfileEdge ||
                    source is SegmentAt ||
                    source is RegionEdge ||
                    source is LoftEdge ||
                    source is MultiRegionEdge ||
                    source is ExternalGenerationSource,
            ) {
                "$where: ${source.describe()} is a vertex source: a vertex generates an edge, not a face (ADR-0134)"
            }
        }
        val generatorFeature = features[generator]
        val kind = generatorKind(generatorFeature)
        require(kind == GeneratorKind.SWEEP || kind == GeneratorKind.PATH_SWEEP) {
            val name = generatorFeature::class.simpleName
            val why =
                when (kind) {
                    GeneratorKind.LOFT -> "loft face names are not covered (ADR-0134, open)"
                    GeneratorKind.NONE ->
                        "it generates no named edges or faces (only extrude/revolve of a profile, region or sketch, " +
                            "a path sweep and an external root that supports naming can be face generators)"
                    else ->
                        "face names of derived generators (fillet, chamfer, boolean, hole, shell, pocket) are " +
                            "not covered (ADR-0134, open)"
                }
            "$where ($name) cannot be a face generator: $why"
        }
        require(generatorFeature !is ExtrudeRegionsFeature && generatorFeature !is RevolveRegionsFeature) {
            "$where (${generatorFeature::class.simpleName}) is a multi-body sweep: face names of multi-body sweeps " +
                "are not covered (ADR-0134, open)"
        }
        reference.sources.forEach {
            require(it !is MultiRegionEdge) {
                "$where: ${it.describe()} names one of several regions; multi-body face names are not covered (ADR-0134)"
            }
        }
        val edgeLike =
            GeneratedEdges(
                featureIndex = generator,
                sources = reference.sources,
                // Sweep sources are checked as the edge sources of START / END: the same source kinds name a face.
                role = if (role == GeneratedRole.SIDE) GeneratedRole.START else role,
            )
        if (kind == GeneratorKind.PATH_SWEEP) {
            requirePathSweepSourcesFit(
                "$where (${generatorFeature::class.simpleName})",
                generatorFeature as SweepRegionFeature,
                edgeLike,
            )
        } else {
            requireRegionSourcesFit(
                "$where (${generatorFeature::class.simpleName})",
                generatorFeature,
                reference.sources,
            )
        }
        naming.getOrPut(generator) { LinkedHashSet() }.addAll(reference.sources)
        if (generator < base) {
            val path = findPath(features, consumer, generator, base, "GeneratedFaces.featureIndex", faces = true)
            steps[consumer] = path
            path.forEach { needsHistory.add(it.nodeIndex) }
        } else {
            steps[consumer] = emptyList()
        }
    }

    /** What a generator feature produces names for (ADR-0033 sweeps, ADR-0034 derived features). */
    private enum class GeneratorKind { SWEEP, PATH_SWEEP, LOFT, BLEND, BOOLEAN, HOLE, SHELL, POCKET, NONE }

    private fun generatorKind(feature: Feature): GeneratorKind =
        when (feature) {
            is ExtrudeFeature, is RevolveFeature, is ExtrudeRegionFeature, is RevolveRegionFeature,
            // Multi-body sweeps name their edges per region (ADR-0110).
            is ExtrudeRegionsFeature, is RevolveRegionsFeature,
            ->
                GeneratorKind.SWEEP
            // A path sweep and a loft name their lateral and cap edges (ADR-0129).
            is SweepRegionFeature -> GeneratorKind.PATH_SWEEP
            is LoftFeature -> GeneratorKind.LOFT
            is ExternalRootFeature ->
                if (feature.supportsGeneratedNaming) GeneratorKind.SWEEP else GeneratorKind.NONE
            is FilletFeature, is ChamferFeature, is SelectedFilletFeature, is SelectedChamferFeature ->
                GeneratorKind.BLEND
            is BooleanFeature -> GeneratorKind.BOOLEAN
            is HoleFeature -> GeneratorKind.HOLE
            // A shell names its offset copy (ADR-0041, ADR-0110); which sources fit which direction is checked in
            // requireSourcesFit. Tracking THROUGH an OUTWARD shell stays refused (supportsHistory).
            is ShellFeature -> GeneratorKind.SHELL
            // A pocket names its walls and corners from its profile (ADR-0109).
            is PocketFeature -> GeneratorKind.POCKET
            // Mirror/scale copy every edge one-to-one and generate none (ADR-0036); draft/thicken/recess likewise (ADR-0109, ADR-0112).
            is MirrorFeature, is ScaleFeature, is DraftFeature, is ThickenFeature, is RecessFeature ->
                GeneratorKind.NONE
            is BoxFeature,
            is CylinderFeature,
            is ConeFeature,
            is SphereFeature,
            is TorusFeature,
            is HelixFeature,
            is BsplineSurfaceFeature,
            is TranslateFeature,
            -> GeneratorKind.NONE
        }

    /**
     * Structural check of the source/role/generator matrix of ADR-0034, before any native call:
     * SIDE/START/END only on sweeps with profile sources; BOUNDARY on fillet/chamfer with [BlendedEdges] /
     * [OperandEdges]; SECTION on booleans and holes with [OperandFaces] / [BooleanSection] / [HoleWall] (the
     * latter on holes only); RIM_ENTRY / RIM_EXIT on holes with exactly [HoleWall].
     */
    private fun requireSourcesFit(
        consumer: Int,
        generator: Int,
        generatorFeature: Feature,
        kind: GeneratorKind,
        reference: GeneratedEdges,
    ) {
        val where = "feature[$consumer] GeneratedEdges.featureIndex $generator (${generatorFeature::class.simpleName})"
        val role = reference.role
        if (kind == GeneratorKind.SWEEP) {
            require(reference.sources.none { it is DerivedGenerationSource }) {
                "$where generates profile edges; its sources must be profile sources, not derived ones"
            }
            require(role == GeneratedRole.SIDE || role == GeneratedRole.START || role == GeneratedRole.END) {
                "$where is a sweep: role $role only fits derived features (sweeps have SIDE, START and END images)"
            }
            requireRegionSourcesFit(where, generatorFeature, reference.sources)
            return
        }
        if (kind == GeneratorKind.PATH_SWEEP) {
            requirePathSweepSourcesFit(where, generatorFeature as SweepRegionFeature, reference)
            return
        }
        if (kind == GeneratorKind.LOFT) {
            requireLoftSourcesFit(where, generatorFeature as LoftFeature, reference)
            return
        }
        require(reference.sources.all { it is DerivedGenerationSource }) {
            "$where is a derived feature: its sources must be BlendedEdges, OperandEdges, OperandFaces, " +
                "BooleanSection, HoleWall, ShellInnerEdges, ShellInnerFaces, ShellOffsetEdges, ShellOffsetFaces, " +
                "PocketCorner or PocketWall, " +
                "not profile sources"
        }
        if (kind == GeneratorKind.POCKET) {
            val pocket = generatorFeature as PocketFeature
            try {
                OcctKernel.requirePocketSourcesFit(
                    pocket.profile,
                    pocket.depth,
                    reference.sources,
                    role,
                    pocket.boundary,
                )
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("$where: ${e.message}", e)
            }
            return
        }
        if (kind == GeneratorKind.SHELL) {
            requireShellSourcesFit(where, generatorFeature as ShellFeature, reference)
            return
        }
        reference.sources.forEach { source ->
            val fits =
                when (kind) {
                    GeneratorKind.BLEND -> source == BlendedEdges || (source is OperandEdges && source.operand == 0)
                    GeneratorKind.BOOLEAN ->
                        source == BooleanSection ||
                            (source is OperandFaces && source.operand in 0..1)
                    GeneratorKind.HOLE ->
                        source == BooleanSection ||
                            source == HoleWall ||
                            (source is OperandFaces && source.operand in 0..1)
                    GeneratorKind.SWEEP,
                    GeneratorKind.PATH_SWEEP,
                    GeneratorKind.LOFT,
                    GeneratorKind.SHELL,
                    GeneratorKind.POCKET,
                    GeneratorKind.NONE,
                    -> false
                }
            require(fits) { "$where cannot be named by ${source.describe()}" }
        }
        val roleFits =
            when (kind) {
                GeneratorKind.BLEND -> role == GeneratedRole.BOUNDARY
                GeneratorKind.BOOLEAN -> role == GeneratedRole.SECTION
                GeneratorKind.HOLE ->
                    role == GeneratedRole.SECTION ||
                        (
                            (role == GeneratedRole.RIM_ENTRY || role == GeneratedRole.RIM_EXIT) &&
                                reference.sources == listOf<GenerationSource>(HoleWall)
                        )
                else -> false
            }
        require(roleFits) {
            val expected =
                when (kind) {
                    GeneratorKind.BLEND -> "BOUNDARY"
                    GeneratorKind.BOOLEAN -> "SECTION"
                    else -> "SECTION, or RIM_ENTRY / RIM_EXIT with exactly the source HoleWall"
                }
            "$where does not support role $role; expected $expected"
        }
    }

    /**
     * The region rows of the matrix (ADR-0110): a multi-body sweep takes [MultiRegionVertex] / [MultiRegionEdge]
     * (indices checked against the feature's regions) or [PointAt] / [SegmentAt]; every other sweep refuses the
     * multi-region sources.
     */
    private fun requireRegionSourcesFit(
        where: String,
        generator: Feature,
        sources: List<GenerationSource>,
    ) {
        val regions =
            when (generator) {
                is ExtrudeRegionsFeature -> generator.regions
                is RevolveRegionsFeature -> generator.regions
                else -> null
            }
        if (regions == null || regions.size == 1) {
            sources.firstOrNull { it is MultiRegionVertex || it is MultiRegionEdge }?.let {
                throw IllegalArgumentException(
                    "$where has a single profile and cannot be named by ${it.describe()}",
                )
            }
            if (regions == null) return
        }
        require(regions.size <= RegionValidation.MAX_REGIONS) {
            "$where has more than ${RegionValidation.MAX_REGIONS} regions"
        }

        fun fits(
            source: GenerationSource,
            region: Int,
            loop: Int,
            segment: Int,
        ) {
            require(region in regions.indices) {
                "$where: ${source.describe()}: region is out of range 0..${regions.size - 1}"
            }
            val loops = listOf(regions[region].outer) + regions[region].holes
            require(loop in loops.indices && segment in loops[loop].segments.indices) {
                "$where: ${source.describe()}: loop or segment is out of range"
            }
        }
        sources.forEach { source ->
            when (source) {
                is MultiRegionVertex -> fits(source, source.region, source.loop, source.segment)
                is MultiRegionEdge -> fits(source, source.region, source.loop, source.segment)
                is PointAt, is SegmentAt -> Unit
                else ->
                    require(regions.size == 1) {
                        "$where has several regions: say which one, MultiRegionVertex(region, loop, segment) or " +
                            "MultiRegionEdge; ${source.describe()} does not"
                    }
            }
        }
    }

    /**
     * The path-sweep rows (ADR-0129): [RegionVertex] / [PointAt] with SIDE, [RegionEdge] / [SegmentAt] with START or END.
     * The old profile and multi-region sources and the loft sources are refused structurally.
     */
    private fun requirePathSweepSourcesFit(
        where: String,
        sweep: SweepRegionFeature,
        reference: GeneratedEdges,
    ) {
        require(reference.sources.none { it is DerivedGenerationSource }) {
            "$where generates profile edges; its sources must be profile sources, not derived ones"
        }
        val role = reference.role
        require(role == GeneratedRole.SIDE || role == GeneratedRole.START || role == GeneratedRole.END) {
            "$where is a sweep: role $role only fits derived features (sweeps have SIDE, START and END images)"
        }
        val loops = listOf(sweep.region.outer) + sweep.region.holes
        reference.sources.forEach { source ->
            val vertexSource =
                when (source) {
                    is RegionVertex, is PointAt -> true
                    is RegionEdge, is SegmentAt -> false
                    else ->
                        throw IllegalArgumentException(
                            "$where (a path sweep of one region) cannot be named by ${source.describe()}; use " +
                                "RegionVertex / RegionEdge or PointAt / SegmentAt (ADR-0129)",
                        )
                }
            val loop = (source as? RegionVertex)?.loop ?: (source as? RegionEdge)?.loop
            val segment = (source as? RegionVertex)?.segment ?: (source as? RegionEdge)?.segment
            if (loop != null && segment != null) {
                require(loop in loops.indices && segment in loops[loop].segments.indices) {
                    "$where: ${source.describe()}: loop or segment is out of range"
                }
                require(source !is RegionVertex || loops[loop].segments[segment] !is ProfileSegment.Circle) {
                    "$where: ${source.describe()}: a circle has no corner vertex"
                }
            }
            require(vertexSource == (role == GeneratedRole.SIDE)) {
                "$where: role $role does not fit ${source.describe()} (SIDE names vertices, START / END name edges)"
            }
        }
    }

    /**
     * The loft rows (ADR-0129): [LoftVertex] with SIDE, [LoftEdge] of the first section with START, [LoftEdge] of the
     * last section with END; indices are checked against the sections.
     */
    private fun requireLoftSourcesFit(
        where: String,
        loft: LoftFeature,
        reference: GeneratedEdges,
    ) {
        val role = reference.role
        require(role == GeneratedRole.SIDE || role == GeneratedRole.START || role == GeneratedRole.END) {
            "$where is a loft: role $role only fits derived features (lofts have SIDE, START and END images)"
        }
        val last = loft.sections.size - 1
        reference.sources.forEach { source ->
            val section: Int
            val segment: Int
            when (source) {
                is LoftVertex -> {
                    require(role == GeneratedRole.SIDE) {
                        "$where: role $role does not fit ${source.describe()} (LoftVertex has SIDE images)"
                    }
                    section = source.section
                    segment = source.segment
                }
                is LoftEdge -> {
                    require(role == GeneratedRole.START || role == GeneratedRole.END) {
                        "$where: role $role does not fit ${source.describe()} (LoftEdge has START / END images)"
                    }
                    section = source.section
                    segment = source.segment
                    require(section == if (role == GeneratedRole.START) 0 else last) {
                        "$where: ${source.describe()} has no $role image: START belongs to section 0, END to " +
                            "section $last"
                    }
                }
                else ->
                    throw IllegalArgumentException(
                        "$where (a loft) cannot be named by ${source.describe()}; use LoftVertex / LoftEdge (ADR-0129)",
                    )
            }
            require(section in loft.sections.indices) {
                "$where: ${source.describe()}: section is out of range 0..$last"
            }
            val segments = loft.sections[section].loop.segments
            require(segment in segments.indices) {
                "$where: ${source.describe()}: segment is out of range 0..${segments.size - 1}"
            }
            require(source !is LoftVertex || segments[segment] !is ProfileSegment.Circle) {
                "$where: ${source.describe()}: a circle has no corner vertex"
            }
        }
    }

    /**
     * The shell rows of the matrix (ADR-0041, ADR-0110): [ShellInnerEdges] / [ShellInnerFaces] with CAVITY on an
     * INWARD shell, or [ShellOffsetEdges] / [ShellOffsetFaces] with OFFSET on a shell of either direction; one
     * reference uses one family only.
     */
    private fun requireShellSourcesFit(
        where: String,
        shell: ShellFeature,
        reference: GeneratedEdges,
    ) {
        reference.sources.forEach { source ->
            val inner = source is ShellInnerEdges || source is ShellInnerFaces
            require(inner || source is ShellOffsetEdges || source is ShellOffsetFaces) {
                "$where cannot be named by ${source.describe()}"
            }
            require(!inner || shell.direction == ShellDirection.INWARD) {
                "$where: only an INWARD shell can name its inner wall (ADR-0041): an OUTWARD shell's generated " +
                    "copies are the new outer skin and the cavity keeps the original edges; name the outer skin " +
                    "with ShellOffsetEdges/ShellOffsetFaces and role OFFSET (ADR-0110)"
            }
        }
        val innerCount = reference.sources.count { it is ShellInnerEdges || it is ShellInnerFaces }
        require(innerCount == 0 || innerCount == reference.sources.size) {
            "$where: ShellInner* and ShellOffset* sources cannot be mixed in one reference (they have different roles)"
        }
        val expected = if (innerCount == 0) GeneratedRole.OFFSET else GeneratedRole.CAVITY
        require(reference.role == expected) {
            "$where does not support role ${reference.role}; expected CAVITY (ShellInner*) or OFFSET (ShellOffset*), " +
                "here $expected"
        }
    }

    private fun findPath(
        features: List<Feature>,
        consumer: Int,
        source: Int,
        base: Int,
        what: String,
        faces: Boolean = false,
    ): List<TrackStep> {
        require(source in 0 until base) {
            "feature[$consumer] $what $source must refer to a position before baseIndex $base"
        }
        // Number of distinct operation paths from `source` to each later feature, capped at 2.
        val paths = IntArray(features.size)
        paths[source] = 1
        for (i in source + 1..base) {
            val derived = features[i] as? DerivedFeature ?: continue
            var sum = 0
            derived.baseIndices.forEach { b -> if (b in source until i) sum = minOf(2, sum + paths[b]) }
            paths[i] = sum
        }
        require(paths[base] >= 1) {
            "feature[$consumer] $what $source is not an ancestor of baseIndex $base"
        }
        require(paths[base] == 1) {
            "feature[$consumer] ${what.substringBefore('.')} is ambiguous: more than one operation path leads from " +
                "feature[$source] to feature[$base]"
        }
        val steps = ArrayList<TrackStep>()
        var node = base
        while (node != source) {
            val derived = features[node] as DerivedFeature
            val slot = derived.baseIndices.indexOfFirst { b -> b in source until node && paths[b] >= 1 }
            steps.add(TrackStep(node, slot))
            node = derived.baseIndices[slot]
        }
        steps.reverse()
        // Only the operations on the actual path matter: a sibling branch (draft, outward shell ...) is irrelevant.
        steps.forEach { step ->
            val derived = features[step.nodeIndex] as DerivedFeature
            require(supportsHistory(derived)) {
                "feature[${step.nodeIndex}] (${derived::class.simpleName}) cannot be tracked through" +
                    if (derived is ShellFeature) {
                        ": an OUTWARD shell keeps the original edges as the inner edges of the cavity (ADR-0037)"
                    } else {
                        ""
                    }
            }
        }
        if (faces) {
            steps.forEach { step ->
                val derived = features[step.nodeIndex] as DerivedFeature
                require(supportsFaceHistory(derived)) {
                    "feature[${step.nodeIndex}] (${derived::class.simpleName}) cannot be tracked through for " +
                        "FACE names: " + faceHistoryRefusal(derived) + " (ADR-0134, open)"
                }
            }
        }
        return steps
    }

    // Exhaustive over the sealed DerivedFeature hierarchy: adding a new derived feature forces a decision here.
    private fun supportsHistory(feature: DerivedFeature): Boolean =
        when (feature) {
            is FilletFeature,
            is ChamferFeature,
            is SelectedFilletFeature,
            is SelectedChamferFeature,
            is TranslateFeature,
            is MirrorFeature,
            is ScaleFeature,
            is BooleanFeature,
            is HoleFeature,
            // The standard cut history: a pocket inside a face keeps every edge by identity (ADR-0040); an open
            // pocket splits or shortens the boundary edges it crosses (ADR-0111). Nothing is guessed.
            is PocketFeature,
            // Measured (ADR-0109): DraftAngle::ModifiedShape and BRepOffset_MakeOffset::Generated map edges one-to-one.
            is DraftFeature,
            is ThickenFeature,
            // Recess (ADR-0112) is one-to-one; a pocket the depth consumes completely is DELETED (ADR-0148);
            // walls of a sub-pocket that crosses the depth are MODIFIED (shortened, one image each), ADR-0150.
            is RecessFeature,
            -> true
            // MakeThickSolid keeps every original edge by identity (ADR-0037). INWARD that is the outer skin; OUTWARD it
            // would silently follow the INNER cavity edges, so it is refused rather than guessed.
            is ShellFeature -> feature.direction == ShellDirection.INWARD
        }

    // Exhaustive and without `else`: a new derived feature forces a decision about its FACE history (ADR-0134).
    private fun supportsFaceHistory(feature: DerivedFeature): Boolean =
        when (feature) {
            // Measured (spike_face_naming.cpp, H1-H5): Modified / identity / IsDeleted give a deterministic fate and
            // geometrically plausible images, no face is claimed twice. Mirror flips the normal, which is expected.
            is FilletFeature,
            is ChamferFeature,
            is SelectedFilletFeature,
            is SelectedChamferFeature,
            is TranslateFeature,
            is MirrorFeature,
            is ScaleFeature,
            is BooleanFeature,
            is HoleFeature,
            is PocketFeature,
            // ADR-0138 (spike H2-H4): DraftAngle::ModifiedShape(face) is one-to-one, the native draft appends the face section.
            is DraftFeature,
            -> true
            // INWARD keeps the outer faces by identity and turns an opened face into the rim (H5). OUTWARD is refused.
            is ShellFeature -> feature.direction == ShellDirection.INWARD
            // ADR-0139: the native offset appends a face section (identity / Modified / Generated, one-to-one or LOST).
            is ThickenFeature,
            is RecessFeature,
            -> true
        }

    private fun faceHistoryRefusal(feature: DerivedFeature): String =
        when (feature) {
            is ShellFeature -> "an OUTWARD shell re-points every face to the inner cavity"
            else -> "the operation records no face history"
        }
}
