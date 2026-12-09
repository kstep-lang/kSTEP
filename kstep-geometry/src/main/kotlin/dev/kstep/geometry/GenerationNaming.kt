package dev.kstep.geometry

import dev.kstep.geometry.select.EdgeNamingException
import dev.kstep.geometry.select.FaceNamingException

/** Translates profile-level sources into coordinate queries; pure, validated before any native call. */
internal fun resolveProfileSources(
    profile: List<ProfilePoint>,
    sources: List<GenerationSource>,
): NamingQueries {
    val b = NamingQueryBuilder()
    val n = profile.size
    sources.forEach { source ->
        when (source) {
            is ProfileVertex -> {
                require(source.index in 0 until n) { "${source.describe()} is out of range 0..${n - 1}" }
                b.vertex(source, profile[source.index].x, profile[source.index].y)
            }
            is ProfileEdge -> {
                require(source.index in 0 until n) { "${source.describe()} is out of range 0..${n - 1}" }
                val a = profile[source.index]
                val e = profile[(source.index + 1) % n]
                b.segment(source, a.x, a.y, e.x, e.y, (a.x + e.x) / 2.0, (a.y + e.y) / 2.0)
            }
            is PointAt -> addPoint(b, source)
            is SegmentAt -> addSegmentAt(b, source)
            is RegionVertex, is RegionEdge ->
                throw IllegalArgumentException("${source.describe()} names a region; use a region sweep")
            is MultiRegionVertex, is MultiRegionEdge -> throw multiRegionNotSupported(source)
            is LoftVertex, is LoftEdge -> throw loftNotSupported(source)
            is ExternalGenerationSource -> throw externalNotSupported(source)
            is DerivedGenerationSource -> throw derivedNotSupported(source)
        }
    }
    return b.build()
}

/** Translates region-level sources into coordinate queries (relative to the region AS GIVEN). */
internal fun resolveRegionSources(
    region: ProfileRegion,
    sources: List<GenerationSource>,
): NamingQueries {
    val b = NamingQueryBuilder()
    val loops = listOf(region.outer) + region.holes

    fun segmentOf(
        source: GenerationSource,
        loop: Int,
        segment: Int,
    ): ProfileSegment {
        require(loop in loops.indices) { "${source.describe()}: loop is out of range 0..${loops.size - 1}" }
        val segments = loops[loop].segments
        require(segment in segments.indices) {
            "${source.describe()}: segment is out of range 0..${segments.size - 1}"
        }
        return segments[segment]
    }
    sources.forEach { source ->
        when (source) {
            is RegionVertex -> {
                val seg = segmentOf(source, source.loop, source.segment)
                require(seg !is ProfileSegment.Circle) { "${source.describe()}: a circle has no corner vertex" }
                val p = seg.startPoint()
                b.vertex(source, p.x, p.y)
            }
            is RegionEdge -> {
                val seg = segmentOf(source, source.loop, source.segment)
                val s = seg.startPoint()
                val e = seg.endPoint()
                when (seg) {
                    is ProfileSegment.Line ->
                        b.segment(
                            source,
                            s.x,
                            s.y,
                            e.x,
                            e.y,
                            (s.x + e.x) / 2.0,
                            (s.y + e.y) / 2.0,
                        )
                    is ProfileSegment.Arc -> b.segment(source, s.x, s.y, e.x, e.y, seg.mid.x, seg.mid.y)
                    is ProfileSegment.Circle ->
                        b.segment(source, s.x, s.y, e.x, e.y, seg.center.x - seg.radius, seg.center.y)
                }
            }
            is PointAt -> addPoint(b, source)
            is SegmentAt -> addSegmentAt(b, source)
            is ProfileVertex, is ProfileEdge ->
                throw IllegalArgumentException("${source.describe()} names a polygon profile; use a profile sweep")
            is MultiRegionVertex, is MultiRegionEdge -> throw multiRegionNotSupported(source)
            is LoftVertex, is LoftEdge -> throw loftNotSupported(source)
            is ExternalGenerationSource -> throw externalNotSupported(source)
            is DerivedGenerationSource -> throw derivedNotSupported(source)
        }
    }
    return b.build()
}

/**
 * Translates loft sources into coordinate queries (ADR-0129), pure and before any native call. The coordinates are those of
 * the section AS GIVEN; the native side matches them against the section wire, so orientation is harmless.
 *
 * @throws IllegalArgumentException for sources that do not name a loft section, an out-of-range index, a circle
 * corner, a [LoftEdge] on an inner section, or duplicates / too many sources.
 */
internal fun resolveLoftSources(
    sections: List<LoftSection>,
    sources: List<GenerationSource>,
): LoftNamingQueries {
    val b = NamingQueryBuilder()
    val sectionOfVertex = ArrayList<Int>()
    val sectionOfSegment = ArrayList<Int>()

    fun segmentOf(
        source: GenerationSource,
        section: Int,
        segment: Int,
    ): ProfileSegment {
        require(section in sections.indices) { "${source.describe()}: section is out of range 0..${sections.size - 1}" }
        val segments = sections[section].loop.segments
        require(segment in segments.indices) {
            "${source.describe()}: segment is out of range 0..${segments.size - 1}"
        }
        return segments[segment]
    }
    sources.forEach { source ->
        when (source) {
            is LoftVertex -> {
                val seg = segmentOf(source, source.section, source.segment)
                require(seg !is ProfileSegment.Circle) { "${source.describe()}: a circle has no corner vertex" }
                val p = seg.startPoint()
                b.vertex(source, p.x, p.y)
                sectionOfVertex.add(source.section)
            }
            is LoftEdge -> {
                val seg = segmentOf(source, source.section, source.segment)
                require(source.section == 0 || source.section == sections.size - 1) {
                    "${source.describe()}: only the first (0) and the last (${sections.size - 1}) section have " +
                        "START / END images"
                }
                val s = seg.startPoint()
                val e = seg.endPoint()
                when (seg) {
                    is ProfileSegment.Line ->
                        b.segment(
                            source,
                            s.x,
                            s.y,
                            e.x,
                            e.y,
                            (s.x + e.x) / 2.0,
                            (s.y + e.y) / 2.0,
                        )
                    is ProfileSegment.Arc -> b.segment(source, s.x, s.y, e.x, e.y, seg.mid.x, seg.mid.y)
                    is ProfileSegment.Circle ->
                        b.segment(source, s.x, s.y, e.x, e.y, seg.center.x - seg.radius, seg.center.y)
                }
                sectionOfSegment.add(source.section)
            }
            is RegionVertex, is RegionEdge, is MultiRegionVertex, is MultiRegionEdge, is ProfileVertex, is ProfileEdge,
            is PointAt, is SegmentAt,
            ->
                throw IllegalArgumentException(
                    "${source.describe()} does not name a loft section; use LoftVertex / LoftEdge",
                )
            is ExternalGenerationSource -> throw externalNotSupported(source)
            is DerivedGenerationSource -> throw derivedNotSupported(source)
        }
    }
    return LoftNamingQueries(b.build(), sectionOfVertex.toIntArray(), sectionOfSegment.toIntArray())
}

private fun loftNotSupported(source: GenerationSource) =
    IllegalArgumentException("${source.describe()} names a loft section; use loftNamed")

private fun multiRegionNotSupported(source: GenerationSource) =
    IllegalArgumentException(
        "${source.describe()} names one of several regions; this sweep has a single profile " +
            "(use extrudeRegionsNamed / revolveRegionsNamed with two or more regions)",
    )

/** How the sources of a multi-body sweep are distributed over its regions (ADR-0110). */
internal class RegionAssignment(
    /** Per region: the single-region sources to build it with. */
    val perRegion: List<List<GenerationSource>>,
    /** Per region: single-region source back to the source the caller gave. */
    val back: List<Map<GenerationSource, GenerationSource>>,
)

/** Tolerance of the coordinate assignment of [PointAt] / [SegmentAt] to a region (the sketch name tolerance). */
private const val REGION_MATCH_TOLERANCE = 1e-6

/**
 * Assigns every source to exactly one of [regions] (ADR-0110), pure and before any native call.
 * [MultiRegionVertex] / [MultiRegionEdge] name their region by position; [PointAt] / [SegmentAt] are matched by
 * coordinates against the corners / segment end points of all regions and must hit exactly one region.
 *
 * With a single region the multi-region sources are refused too: there is no silent "region 0".
 *
 * @throws IllegalArgumentException for foreign, duplicate, out-of-range, unmatched, ambiguous or too many sources.
 */
internal fun assignMultiRegionSources(
    regions: List<ProfileRegion>,
    sources: List<GenerationSource>,
): RegionAssignment {
    require(sources.isNotEmpty()) { "at least one generation source is required" }
    require(sources.size <= OcctKernel.MAX_NAMING_SOURCES) {
        "at most ${OcctKernel.MAX_NAMING_SOURCES} generation sources are allowed, got ${sources.size}"
    }
    val loops = regions.map { region -> listOf(region.outer) + region.holes }
    val perRegion = List(regions.size) { ArrayList<GenerationSource>() }
    val back = List(regions.size) { LinkedHashMap<GenerationSource, GenerationSource>() }
    val seen = HashSet<GenerationSource>()

    fun near(
        p: ProfilePoint,
        x: Double,
        y: Double,
    ) = kotlin.math.abs(p.x - x) <= REGION_MATCH_TOLERANCE && kotlin.math.abs(p.y - y) <= REGION_MATCH_TOLERANCE

    fun requireIndices(
        source: GenerationSource,
        region: Int,
        loop: Int,
        segment: Int,
    ) {
        require(regions.size > 1) { multiRegionNotSupported(source).message!! }
        require(region in regions.indices) { "${source.describe()}: region is out of range 0..${regions.size - 1}" }
        require(loop in loops[region].indices) {
            "${source.describe()}: loop is out of range 0..${loops[region].size - 1}"
        }
        val count = loops[region][loop].segments.size
        require(segment in 0 until count) { "${source.describe()}: segment is out of range 0..${count - 1}" }
    }

    fun only(
        source: GenerationSource,
        what: String,
        matches: (ProfileSegment) -> Boolean,
    ): Int {
        val hits = regions.indices.filter { r -> loops[r].any { loop -> loop.segments.any(matches) } }
        require(hits.isNotEmpty()) { "${source.describe()} matches no $what of any region" }
        require(hits.size == 1) { "${source.describe()} is ambiguous: it matches a $what of the regions $hits" }
        return hits.single()
    }
    sources.forEach { source ->
        require(seen.add(source)) { "duplicate generation source ${source.describe()}" }
        val region: Int
        val translated: GenerationSource
        when (source) {
            is MultiRegionVertex -> {
                requireIndices(source, source.region, source.loop, source.segment)
                require(loops[source.region][source.loop].segments[source.segment] !is ProfileSegment.Circle) {
                    "${source.describe()}: a circle has no corner vertex"
                }
                region = source.region
                translated = RegionVertex(source.loop, source.segment)
            }
            is MultiRegionEdge -> {
                requireIndices(source, source.region, source.loop, source.segment)
                region = source.region
                translated = RegionEdge(source.loop, source.segment)
            }
            is PointAt -> {
                require(source.x.isFinite() && source.y.isFinite()) { "${source.describe()} must be finite" }
                region =
                    only(source, "corner") {
                        it !is ProfileSegment.Circle && near(it.startPoint(), source.x, source.y)
                    }
                translated = source
            }
            is SegmentAt -> {
                require(listOf(source.startX, source.startY, source.endX, source.endY).all { it.isFinite() }) {
                    "${source.describe()} must be finite"
                }
                region =
                    only(source, "segment") {
                        val s = it.startPoint()
                        val e = it.endPoint()
                        (near(s, source.startX, source.startY) && near(e, source.endX, source.endY)) ||
                            (near(s, source.endX, source.endY) && near(e, source.startX, source.startY))
                    }
                translated = source
            }
            is RegionVertex, is RegionEdge ->
                throw IllegalArgumentException(
                    "${source.describe()}: several regions: say which one, MultiRegionVertex(region, loop, segment) " +
                        "or MultiRegionEdge(region, loop, segment)",
                )
            is ProfileVertex, is ProfileEdge ->
                throw IllegalArgumentException("${source.describe()} names a polygon profile; use a profile sweep")
            is LoftVertex, is LoftEdge -> throw loftNotSupported(source)
            is ExternalGenerationSource -> throw externalNotSupported(source)
            is DerivedGenerationSource -> throw derivedNotSupported(source)
        }
        perRegion[region].add(translated)
        back[region][translated] = source
    }
    return RegionAssignment(perRegion, back)
}

private fun derivedNotSupported(source: GenerationSource) =
    IllegalArgumentException(
        "${source.describe()} names a derived feature; use it on a fillet, chamfer, boolean or hole generator",
    )

private fun addPoint(
    b: NamingQueryBuilder,
    source: PointAt,
) {
    require(source.x.isFinite() && source.y.isFinite()) { "${source.describe()} must be finite" }
    b.vertex(source, source.x, source.y)
}

private fun addSegmentAt(
    b: NamingQueryBuilder,
    source: SegmentAt,
) {
    require(listOf(source.startX, source.startY, source.endX, source.endY).all { it.isFinite() }) {
        "${source.describe()} must be finite"
    }
    b.segment(source, source.startX, source.startY, source.endX, source.endY)
}

private fun externalNotSupported(source: ExternalGenerationSource) =
    IllegalArgumentException(
        "external generation source '${source.description}' cannot be used with the kernel directly: " +
            "the generating feature must translate it to PointAt / SegmentAt",
    )

/**
 * Looks up the images of [sources] with [role] in [generation] (the map of the generating shape
 * [generatorShape]) and returns them sorted and distinct. Strict: every source needs at least one image,
 * and [expected], if set, must match the count.
 */
internal fun resolveGeneratedImages(
    generation: GenerationMap,
    sources: List<GenerationSource>,
    role: GeneratedRole,
    expected: Int?,
    generatorShape: OcctShape,
    featureIndex: Int?,
): List<Int> {
    require(sources.isNotEmpty()) { "at least one generation source is required" }
    require(sources.size <= OcctKernel.MAX_NAMING_SOURCES) {
        "at most ${OcctKernel.MAX_NAMING_SOURCES} generation sources are allowed, got ${sources.size}"
    }
    val perSource = LinkedHashMap<String, List<Int>>()
    val unresolved = ArrayList<GenerationSource>()
    val result = java.util.TreeSet<Int>()
    sources.forEach { source ->
        val images = generation.images(source, role)
        perSource[source.describe()] = images
        if (images.isEmpty()) unresolved.add(source) else result.addAll(images)
    }
    val where = if (featureIndex == null) "" else " (consumer feature[$featureIndex])"
    if (unresolved.isNotEmpty()) {
        throw EdgeNamingException(
            "persistent edge naming$where failed: ${unresolved.size} of ${sources.size} source(s) have no $role " +
                "image in the generating shape: ${unresolved.joinToString { it.describe() }}\n" +
                EdgeNamingException.detail(perSource, generatorShape.edges),
            featureIndex,
            unresolved,
            result.toList(),
            perSource,
            generatorShape.edges,
        )
    }
    if (expected != null && result.size != expected) {
        throw EdgeNamingException(
            "persistent edge naming$where is ambiguous: expected $expected edge(s) but ${result.size} edge(s) " +
                "were generated: ${result.toList()}\n" + EdgeNamingException.detail(perSource, generatorShape.edges),
            featureIndex,
            sources,
            result.toList(),
            perSource,
            generatorShape.edges,
        )
    }
    return result.toList()
}

/**
 * Face counterpart of [resolveGeneratedImages] (ADR-0134): the FACES of the edge [sources] with [role] in
 * [generation], sorted and distinct. Strict: every source needs at least one face image, and [expected], if set,
 * must match the count.
 *
 * @throws FaceNamingException if a source has no face image or the count differs from [expected].
 * @throws IllegalArgumentException for a vertex / derived source, a role that does not name a face, a source that
 *   was not requested, or a generator that records no face names.
 */
internal fun resolveGeneratedFaceImages(
    generation: GenerationMap,
    sources: List<GenerationSource>,
    role: GeneratedRole,
    expected: Int?,
    generatorShape: OcctShape,
    featureIndex: Int?,
): List<Int> {
    require(sources.isNotEmpty()) { "at least one generation source is required" }
    require(sources.size <= OcctKernel.MAX_NAMING_SOURCES) {
        "at most ${OcctKernel.MAX_NAMING_SOURCES} generation sources are allowed, got ${sources.size}"
    }
    val perSource = LinkedHashMap<String, List<Int>>()
    val unresolved = ArrayList<GenerationSource>()
    val result = java.util.TreeSet<Int>()
    sources.forEach { source ->
        val images = generation.faceImages(source, role)
        perSource[source.describe()] = images
        if (images.isEmpty()) unresolved.add(source) else result.addAll(images)
    }
    val where = if (featureIndex == null) "" else " (consumer feature[$featureIndex])"
    if (unresolved.isNotEmpty()) {
        throw FaceNamingException(
            "persistent face naming$where failed: ${unresolved.size} of ${sources.size} source(s) have no $role " +
                "face in the generating shape: ${unresolved.joinToString { it.describe() }}\n" +
                FaceNamingException.detail(perSource, generatorShape.faces),
            featureIndex,
            unresolved,
            result.toList(),
            perSource,
            generatorShape.faces,
        )
    }
    if (expected != null && result.size != expected) {
        throw FaceNamingException(
            "persistent face naming$where is ambiguous: expected $expected face(s) but ${result.size} face(s) " +
                "were generated: ${result.toList()}\n" + FaceNamingException.detail(perSource, generatorShape.faces),
            featureIndex,
            sources,
            result.toList(),
            perSource,
            generatorShape.faces,
        )
    }
    return result.toList()
}
