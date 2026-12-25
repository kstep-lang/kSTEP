package dev.kstep.geometry

import dev.kstep.geometry.select.GeometrySelector

/**
 * What a generating (sweep) operation was built from -- the profile definition, not its geometry. A
 * [GenerationSource] stays the same when a parameter changes (width 40 to 60 moves the geometry but
 * keeps "corner 2 of the profile"), which is what makes an edge generated from it addressable across
 * rebuilds. Resolved natively by coordinate matching against the profile face the sweep started from
 * (ADR-0033), so the orientation normalisation of regions is harmless.
 */
sealed interface GenerationSource {
    /**
     * Every selector tree this source carries (empty for the index and coordinate sources). The tree bound
     * (`SelectorTree.validate`) runs over this list before anything hashes a source, so a hostile deep tree from stored
     * JSON is refused iteratively. No default: every source decides (ADR-0189 D5).
     */
    val selectors: List<GeometrySelector>
}

/** Point [index] of an extrude/revolve profile (`List<ProfilePoint>`); its image is a SIDE edge. */
data class ProfileVertex(
    val index: Int,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/** Profile edge from point [index] to point `(index + 1) % n`; its images are the START and END copies. */
data class ProfileEdge(
    val index: Int,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/**
 * Start point of segment [segment] of loop [loop] (0 = outer, 1.. = holes) of a [ProfileRegion], as GIVEN
 * (before orientation normalisation). A circle has no corner and is rejected. Image: a SIDE edge.
 */
data class RegionVertex(
    val loop: Int = 0,
    val segment: Int,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/** Segment [segment] of loop [loop] of a [ProfileRegion], as given. Images: the START and END copies. */
data class RegionEdge(
    val loop: Int = 0,
    val segment: Int,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/**
 * Start point of segment [segment] of loop [loop] of region [region] -- the position in the list given to
 * `extrudeRegions` / `revolveRegions` or an `ExtrudeRegionsFeature` / `RevolveRegionsFeature` -- as given
 * (ADR-0110). Only valid with several regions. Image: a SIDE edge.
 */
data class MultiRegionVertex(
    val region: Int,
    val loop: Int = 0,
    val segment: Int,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/** Segment [segment] of loop [loop] of region [region], as given (ADR-0110). Images: the START and END copies. */
data class MultiRegionEdge(
    val region: Int,
    val loop: Int = 0,
    val segment: Int,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/**
 * Start point of segment [segment] of section [section] of a loft (`List<LoftSection>`), as given (ADR-0129). A
 * circle has no corner and is rejected. Image: a SIDE edge (the lateral edge OCCT lofts from that vertex; for a
 * loft over several sections with ruled faces, the chain of edges from section 0 to the last section).
 */
data class LoftVertex(
    val section: Int,
    val segment: Int,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/**
 * Segment [segment] of section [section] of a loft, as given (ADR-0129). Only the first section (image: START) and
 * the last section (image: END) have images; the edge of a section may be split into several edges when the sections
 * have different segment counts.
 */
data class LoftEdge(
    val section: Int,
    val segment: Int,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/**
 * The profile vertex at ([x], [y]), matched with a tolerance of 1e-6 (or the vertex tolerance). For
 * resolvers such as sketches that know coordinates but no index. Image: a SIDE edge.
 */
data class PointAt(
    val x: Double,
    val y: Double,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/**
 * The profile edge whose end points are ([startX], [startY]) and ([endX], [endY]), in either direction.
 * Fails as ambiguous if several edges join the same two points. Images: the START and END copies.
 */
data class SegmentAt(
    val startX: Double,
    val startY: Double,
    val endX: Double,
    val endY: Double,
) : GenerationSource {
    override val selectors: List<GeometrySelector> get() = emptyList()
}

/**
 * Open extension point, like `ExternalRootFeature`: a generating feature outside this module (for example
 * a sketch, `dev.kstep.sketch.SketchCorner`) defines its own source and translates it to [PointAt] /
 * [SegmentAt] itself. The kernel never accepts one directly.
 */
interface ExternalGenerationSource : GenerationSource {
    /** Short name for diagnostics: at most 64 printable ASCII characters. */
    val description: String
}

/**
 * Which image of a source is meant. For the sweep sources of ADR-0033: A vertex source ([ProfileVertex], [RegionVertex], [PointAt]) has
 * [SIDE] images (the edge swept from the vertex); an edge source ([ProfileEdge], [RegionEdge], [SegmentAt])
 * has [START] and [END] images (its copies at the beginning and the end of the sweep; for an extrusion with
 * negative height START stays at z = 0).
 */
enum class GeneratedRole {
    /** Sweep, vertex source: the edge swept from the vertex. */
    SIDE,

    /** Sweep, edge source: the copy at the beginning of the sweep. */
    START,

    /** Sweep, edge source: the copy at the end of the sweep. */
    END,

    /** Derived (ADR-0034): the edges where a boolean or hole cut the faces named by the source. */
    SECTION,

    /** Derived: the edges of a blend (fillet / chamfer) face that border a face the operation did not create. */
    BOUNDARY,

    /** Derived: the ring at which a hole's drill enters, measured along the drill direction from its start. */
    RIM_ENTRY,

    /** Derived: the ring at which a hole's drill leaves; empty (a naming error) for a blind hole. */
    RIM_EXIT,

    /** Derived (ADR-0041): the inner copy, in the cavity of an INWARD shell, of the input edge or face a source names. */
    CAVITY,

    /** Derived (ADR-0109): the edge between a wall of a blind pocket and its floor. */
    FLOOR,

    /**
     * Derived (ADR-0110): the generated offset copy, made by a shell in either direction, of the input edge or face a
     * source names (INWARD: the cavity wall; OUTWARD: the new outer skin).
     */
    OFFSET,
}

/** Convenience builders for lists of [GenerationSource]s. */
object GenerationSources {
    /** [ProfileVertex] for every point of an `n`-point profile. */
    fun profileVertices(pointCount: Int): List<GenerationSource> {
        require(pointCount in 0..OcctKernel.MAX_NAMING_SOURCES) {
            "pointCount must be within 0..${OcctKernel.MAX_NAMING_SOURCES}, got $pointCount"
        }
        return List(pointCount) { ProfileVertex(it) }
    }

    /** [LoftVertex] for every corner of section [section] of [sections] (a circle section is rejected). */
    fun loftVertices(
        sections: List<LoftSection>,
        section: Int,
    ): List<GenerationSource> {
        require(section in sections.indices) { "section $section is out of range 0..${sections.size - 1}" }
        val segments = sections[section].loop.segments
        require(segments.none { it is ProfileSegment.Circle }) { "section $section is a circle and has no corner" }
        return segments.indices.map { LoftVertex(section, it) }
    }

    /** [RegionVertex] for every corner of loop [loop] of [region] (a circle loop has no corner and is rejected). */
    fun loopVertices(
        region: ProfileRegion,
        loop: Int = 0,
    ): List<GenerationSource> {
        val loops = listOf(region.outer) + region.holes
        require(loop in loops.indices) { "loop $loop is out of range 0..${loops.size - 1}" }
        val segments = loops[loop].segments
        require(segments.none { it is ProfileSegment.Circle }) { "loop $loop is a circle and has no corner" }
        return segments.indices.map { RegionVertex(loop, it) }
    }
}

internal fun GenerationSource.describe(): String =
    when (this) {
        is ProfileVertex -> "ProfileVertex($index)"
        is ProfileEdge -> "ProfileEdge($index)"
        is RegionVertex -> "RegionVertex(loop=$loop, segment=$segment)"
        is RegionEdge -> "RegionEdge(loop=$loop, segment=$segment)"
        is MultiRegionVertex -> "MultiRegionVertex(region=$region, loop=$loop, segment=$segment)"
        is MultiRegionEdge -> "MultiRegionEdge(region=$region, loop=$loop, segment=$segment)"
        is LoftVertex -> "LoftVertex(section=$section, segment=$segment)"
        is LoftEdge -> "LoftEdge(section=$section, segment=$segment)"
        is PointAt -> "PointAt($x, $y)"
        is SegmentAt -> "SegmentAt($startX, $startY -> $endX, $endY)"
        is ExternalGenerationSource -> description
        is OperandEdges ->
            "OperandEdges($operand, ${dev.kstep.geometry.select.EdgeSelection.describe(
                selector,
            )})".take(64)
        is OperandFaces ->
            "OperandFaces($operand, ${dev.kstep.geometry.select.EdgeSelection.describe(
                selector,
            )})".take(64)
        is ShellInnerEdges ->
            "ShellInnerEdges(${dev.kstep.geometry.select.EdgeSelection.describe(selector)})".take(64)
        is ShellInnerFaces ->
            "ShellInnerFaces(${dev.kstep.geometry.select.EdgeSelection.describe(selector)})".take(64)
        is ShellOffsetEdges ->
            "ShellOffsetEdges(${dev.kstep.geometry.select.EdgeSelection.describe(selector)})".take(64)
        is ShellOffsetFaces ->
            "ShellOffsetFaces(${dev.kstep.geometry.select.EdgeSelection.describe(selector)})".take(64)
        BlendedEdges -> "BlendedEdges"
        BooleanSection -> "BooleanSection"
        HoleWall -> "HoleWall"
        is PocketCorner -> "PocketCorner($index)"
        is PocketWall -> "PocketWall($index)"
    }
