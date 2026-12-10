package dev.kstep.geometry

import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.EdgeNamingException
import dev.kstep.geometry.select.EdgeSelection
import dev.kstep.geometry.select.FaceInfo
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.Point3
import kotlin.math.abs
import kotlin.math.sqrt

/** Operand kinds of the native derived query triples; hand-synchronized with `kDerivedKindEdge/Face`. */
internal const val DERIVED_KIND_EDGE = 0
internal const val DERIVED_KIND_FACE = 1

/** Which family of operation a derived naming request targets. */
internal enum class DerivedOperation { BLEND, BOOLEAN, HOLE, SHELL, POCKET }

/** Kinds of the pocket query triples; hand-synchronized with `kPocketKindCorner/Wall/Floor`. */
internal const val POCKET_KIND_CORNER = 0
internal const val POCKET_KIND_WALL = 1
internal const val POCKET_KIND_FLOOR = 2

/**
 * The `(slot, kind, index)` triples sent to the native side, and the position (in the source list) of the
 * source each one belongs to; [EXTRA_OWNER] marks the implicit queries that cover everything the operation acted on.
 */
internal class DerivedQueries(
    val triples: IntArray,
    val owner: IntArray,
) {
    val count: Int get() = owner.size

    companion object {
        const val EXTRA_OWNER: Int = -1
    }
}

internal class DerivedQueryBuilder {
    private val triples = ArrayList<Int>()
    private val owner = ArrayList<Int>()

    fun add(
        ownerIndex: Int,
        slot: Int,
        kind: Int,
        index: Int,
    ) {
        triples.add(slot)
        triples.add(kind)
        triples.add(index)
        owner.add(ownerIndex)
        require(owner.size <= OcctKernel.MAX_DERIVED_QUERIES) {
            "a derived naming request needs more than ${OcctKernel.MAX_DERIVED_QUERIES} queries"
        }
    }

    fun build(): DerivedQueries = DerivedQueries(triples.toIntArray(), owner.toIntArray())
}

/**
 * The edges of the blend faces [sourceFaces] that border a face which is NOT in [allBlendFaces] (everything the
 * operation generated), without seam and degenerated edges: the outline of the blend surface towards the rest of
 * the body. Pure Kotlin; indices are positions in [edges] / [faces] of the result.
 */
internal fun boundaryEdges(
    sourceFaces: Set<Int>,
    allBlendFaces: Set<Int>,
    faces: List<FaceInfo>,
    edges: List<EdgeInfo>,
): List<Int> {
    val out = java.util.TreeSet<Int>()
    for (face in sourceFaces) {
        require(face in faces.indices) { "blend face $face is outside the result" }
        for (edgeIndex in faces[face].edgeIndices) {
            val edge = edges[edgeIndex]
            if (edge.seam || edge.degenerated) continue
            if (edge.faceIndices.any { it !in allBlendFaces }) out.add(edgeIndex)
        }
    }
    return out.toList()
}

private const val MAX_RIM_EDGES = 4096

/** cos(45 degrees): a rim face must be at most this inclined to the drill. */
private const val MIN_RIM_FACE_COS = 0.7071

/**
 * Groups the hole-wall [section] edges into rings (connected components over end points that coincide within
 * [tol]) and orders them by their mean distance from [start] along [dir]. The first ring is the one the drill
 * enters through, the last (if there are at least two) the one it leaves through.
 *
 * A component whose extent along the drill exceeds [maxRingSpan] is no rim ring but an outline that joins entry,
 * side face and exit (the drill broke out sideways through a plane inclined to the drill or a curved face; the
 * section then holds ellipse or BSpline arcs and no straight edge). When [faces] is given, every component must in
 * addition lie on exactly one non-wall face (the hole wall is the cylinder of radius [wallRadius] along the drill), a plane face must have its
 * normal at most 45 degrees off the drill, and a curved face is accepted only if at least two rings lie on that same face (a
 * lone closed outline on a curved face cannot be told from a side breakout, even if other rings exist elsewhere). Everything else is rejected instead
 * of guessed; SECTION stays available.
 *
 * @return the rings, nearest first, as edge indices.
 * @throws EdgeNamingException if a component is no rim ring (side breakout) or two rings are closer than [tol] along the drill (ambiguous order).
 * @throws IllegalArgumentException if there are more than 4096 edges.
 */
internal fun classifyRims(
    section: List<EdgeInfo>,
    start: Point3,
    dir: Direction3,
    tol: Double,
    maxRingSpan: Double = Double.POSITIVE_INFINITY,
    faces: List<FaceInfo>? = null,
    wallRadius: Double = 0.0,
): List<List<Int>> {
    require(section.size <= MAX_RIM_EDGES) { "a hole wall with more than $MAX_RIM_EDGES edges cannot be classified" }
    if (section.isEmpty()) return emptyList()
    val parent = IntArray(section.size) { it }

    fun find(i: Int): Int {
        var r = i
        while (parent[r] != r) r = parent[r]
        var c = i
        while (parent[c] != r) {
            val n = parent[c]
            parent[c] = r
            c = n
        }
        return r
    }

    fun close(
        a: Point3,
        b: Point3,
    ) = abs(a.x - b.x) <= tol && abs(a.y - b.y) <= tol && abs(a.z - b.z) <= tol
    for (i in section.indices) {
        for (j in i + 1 until section.size) {
            val a = section[i]
            val b = section[j]
            if (close(a.start, b.start) || close(a.start, b.end) || close(a.end, b.start) || close(a.end, b.end)) {
                parent[find(i)] = find(j)
            }
        }
    }
    val u = dir.unit()

    fun along(p: Point3) = (p.x - start.x) * u.x + (p.y - start.y) * u.y + (p.z - start.z) * u.z
    val groups = LinkedHashMap<Int, MutableList<Int>>()
    section.indices.forEach { groups.getOrPut(find(it)) { ArrayList() }.add(it) }
    // A rim ring is a closed curve on a face the drill enters or leaves through. A straight edge in the component
    // is a section line on a side face: the drill broke out sideways and rim and wall outline merged. Never guess.
    val curvedFaceUse = HashMap<Int, Int>()
    if (faces != null) {
        for (members in groups.values) {
            val single =
                members
                    .flatMap { section[it].faceIndices }
                    .toSortedSet()
                    .filter { f ->
                        val fi = faces.firstOrNull { it.index == f }
                        !(
                            fi != null &&
                                fi.kind == FaceKind.CYLINDER &&
                                fi.radius != null &&
                                fi.axis != null &&
                                abs(fi.radius!! - wallRadius) <= 1e-6 * maxOf(1.0, wallRadius) &&
                                abs(fi.axis!!.unit().let { a -> a.x * u.x + a.y * u.y + a.z * u.z }) > 1.0 - 1e-6
                        )
                    }.singleOrNull()
            if (single != null) curvedFaceUse.merge(single, 1, Int::plus)
        }
    }
    for (members in groups.values) {
        val lines = members.filter { section[it].kind == EdgeKind.LINE }.map { section[it].index }
        val positions =
            members.flatMap { listOf(along(section[it].start), along(section[it].end), along(section[it].mid)) }
        val span = positions.max() - positions.min()
        var why: String? =
            when {
                lines.isNotEmpty() -> "straight section edges $lines"
                span > maxRingSpan -> "one outline spanning $span along the drill"
                else -> null
            }
        if (why == null && faces != null) {
            // A real rim ring lies on exactly one planar face the drill enters or leaves through, not too inclined
            // to the drill. Edge sampling cannot see the extent of a closed edge, so the faces decide.
            val isWall = { f: Int ->
                val fi = faces.firstOrNull { it.index == f }
                val axis = fi?.axis?.unit()
                val radius = fi?.radius
                if (fi == null || fi.kind != FaceKind.CYLINDER || axis == null || radius == null) {
                    false
                } else {
                    abs(radius - wallRadius) <= 1e-6 * maxOf(1.0, wallRadius) &&
                        abs(axis.x * u.x + axis.y * u.y + axis.z * u.z) > 1.0 - 1e-6
                }
            }
            val others = members.flatMap { section[it].faceIndices }.toSortedSet().filter { !isWall(it) }
            val face = others.singleOrNull()?.let { f -> faces.firstOrNull { it.index == f } }
            val normal = face?.normal?.takeIf { face.kind == FaceKind.PLANE }?.unit()
            val cos = normal?.let { abs(it.x * u.x + it.y * u.y + it.z * u.z) }
            why =
                when {
                    others.size != 1 -> "an outline on the faces $others"
                    face == null -> "an outline on an unknown face ${others.single()}"
                    cos == null && (curvedFaceUse[face.index] ?: 0) < 2 ->
                        "a single outline on the curved face ${face.index} (no second ring shares it)"
                    cos != null && cos < MIN_RIM_FACE_COS ->
                        "an outline on the face ${face.index}, inclined more than 45 degrees to the drill"
                    else -> null
                }
        }
        if (why != null) {
            throw EdgeNamingException(
                "hole rim classification is ambiguous: the hole wall breaks out through a side face, so its rims " +
                    "are joined by $why; RIM_ENTRY and RIM_EXIT cannot be told apart " +
                    "(use SECTION and select by geometry)",
                null,
                listOf(HoleWall),
                emptyList(),
                mapOf("HoleWall" to section.map { it.index }),
                section,
            )
        }
    }
    val rings =
        groups.values
            .map { members ->
                val position = members.sumOf { along(section[it].mid) } / members.size
                position to members.map { section[it].index }.sorted()
            }.sortedBy { it.first }
    for (k in 1 until rings.size) {
        if (rings[k].first - rings[k - 1].first < tol) {
            throw EdgeNamingException(
                "hole rim classification is ambiguous: two rings of the hole wall lie within $tol along the drill " +
                    "direction (edges ${rings[k - 1].second} and ${rings[k].second})",
                null,
                listOf(HoleWall),
                emptyList(),
                mapOf("HoleWall" to section.map { it.index }),
                section,
            )
        }
    }
    return rings.map { it.second }
}

/**
 * Splits the [section] edges of one pocket wall (ADR-0109) into (entry, exit) edge indices. Entry edges lie (start,
 * mid and end) within [tol] of the plane of the pocketed face through [planeOrigin] with the outward [normal]. All
 * other edges are the exit rim and must lie at one single depth along `-normal`.
 *
 * Sampling three points is enough because the section of a pocket wall consists of lines and of conic arcs of the
 * wall surface, and a wall is a plane or a cylinder along the pocket direction.
 *
 * @throws EdgeNamingException if the other edges are not in one plane parallel to the face (a stepped exit or a
 *   cavity in the way): nothing is guessed, SECTION stays usable.
 */
internal fun classifyPocketWall(
    section: List<EdgeInfo>,
    planeOrigin: Point3,
    normal: Direction3,
    tol: Double,
): Pair<List<Int>, List<Int>> {
    val n = normal.unit()

    fun depthOf(p: Point3) = -((p.x - planeOrigin.x) * n.x + (p.y - planeOrigin.y) * n.y + (p.z - planeOrigin.z) * n.z)

    fun depths(e: EdgeInfo) = listOf(depthOf(e.start), depthOf(e.mid), depthOf(e.end))
    val (entry, rest) = section.partition { e -> depths(e).all { abs(it) <= tol } }
    val others = rest.flatMap { depths(it) }
    if (others.isNotEmpty() && others.max() - others.min() > tol) {
        throw EdgeNamingException(
            "pocket exit is not one plane (stepped exit or a cavity); use SECTION",
            null,
            emptyList(),
            emptyList(),
            mapOf("section" to section.map { it.index }),
            section,
        )
    }
    return entry.map { it.index } to rest.map { it.index }
}

/**
 * The analytic surface of a pocket on a convex cylindrical, conical or spherical face (ADR-0135): [axisOrigin] is a
 * point of the cylinder axis, the cone apex or the sphere centre; [axis] the axis direction (unused for a sphere).
 */
internal class PocketSurface(
    val kind: PocketSurfaceKind,
    val axisOrigin: Point3,
    val axis: Direction3,
    val radius: Double,
    val semiAngle: Double,
) {
    /** Distance of [p] from the surface (for a cone: along the surface normal). */
    fun distance(p: Point3): Double {
        val rx = p.x - axisOrigin.x
        val ry = p.y - axisOrigin.y
        val rz = p.z - axisOrigin.z
        if (kind == PocketSurfaceKind.SPHERE) return abs(sqrt(rx * rx + ry * ry + rz * rz) - radius)
        val a = axis.unit()
        val h = rx * a.x + ry * a.y + rz * a.z
        val px = rx - a.x * h
        val py = ry - a.y * h
        val pz = rz - a.z * h
        val rho = sqrt(px * px + py * py + pz * pz)
        return when (kind) {
            PocketSurfaceKind.CYLINDER -> abs(rho - radius)
            PocketSurfaceKind.CONE -> abs(rho - abs(h) * abs(kotlin.math.tan(semiAngle))) * kotlin.math.cos(semiAngle)
            else -> error("a pocket surface is a cylinder, cone or sphere, not $kind")
        }
    }
}

/**
 * Splits the [section] edges of one pocket wall on a curved face (ADR-0135) into (entry, rest) edge indices. Entry edges
 * lie (start, mid and end) within [tol] of [surface]; the rest is the floor edge. Like [classifyPocketWall], three
 * sample points are enough: the entry curve of a wall plane with a quadric is exact to the tolerance of the Boolean
 * (measured 2e-7 at most, ADR-0135).
 */
internal fun classifyCurvedPocketWall(
    section: List<EdgeInfo>,
    surface: PocketSurface,
    tol: Double,
): Pair<List<Int>, List<Int>> {
    val (entry, rest) = section.partition { e -> listOf(e.start, e.mid, e.end).all { surface.distance(it) <= tol } }
    return entry.map { it.index } to rest.map { it.index }
}

/**
 * The edges of one wall of an OPEN pocket (ADR-0111): the indices of the [section] edges that lie (start, mid and end)
 * within [tol] of the plane of the pocketed face. The other edges (on the opened side faces, or the far rim) may vary
 * in depth.
 */
internal fun classifyOpenPocketWall(
    section: List<EdgeInfo>,
    planeOrigin: Point3,
    normal: Direction3,
    tol: Double,
): List<Int> {
    val n = normal.unit()

    fun depthOf(p: Point3) = -((p.x - planeOrigin.x) * n.x + (p.y - planeOrigin.y) * n.y + (p.z - planeOrigin.z) * n.z)
    return section.filter { e -> listOf(e.start, e.mid, e.end).all { abs(depthOf(it)) <= tol } }.map { it.index }
}

/** SIDE of a pocket corner and SECTION / RIM_ENTRY / RIM_EXIT / FLOOR of a pocket wall (ADR-0109), strictly. */
internal fun pocketRoles(
    owner: Int,
    source: GenerationSource,
    queries: DerivedQueries,
    images: List<DerivedImages>,
    edgeInfos: List<EdgeInfo>,
    planeOrigin: Point3,
    normal: Direction3,
    through: Boolean,
    open: Boolean,
    tol: Double,
    surface: PocketSurface? = null,
): Pair<Map<GeneratedRole, List<Int>>, Map<GeneratedRole, EdgeNamingException>> {
    val section = java.util.TreeSet<Int>()
    val floor = java.util.TreeSet<Int>()
    for (q in 0 until queries.count) {
        if (queries.owner[q] != owner) continue
        val usable = images[q].edges.filter { !edgeInfos[it].seam && !edgeInfos[it].degenerated }
        if (queries.triples[3 * q + 1] == POCKET_KIND_FLOOR) floor.addAll(usable) else section.addAll(usable)
    }

    fun problem(
        message: String,
        found: List<Int>,
    ) = EdgeNamingException(
        "${source.describe()}: $message",
        null,
        listOf(source),
        emptyList(),
        mapOf(source.describe() to found),
        found.take(EdgeSelection.MAX_LISTED_CANDIDATES).map { edgeInfos[it] },
    )

    val errors = LinkedHashMap<GeneratedRole, EdgeNamingException>()
    val all = section.toList()
    if (source is PocketCorner) {
        if (open && all.isEmpty()) {
            errors[GeneratedRole.SIDE] = problem("the corner lies outside the face of an open pocket", all)
        } else if (all.size != 1) {
            errors[GeneratedRole.SIDE] = problem("expected exactly one edge from this corner, got $all", all)
        }
        return mapOf(GeneratedRole.SIDE to all) to errors
    }
    if (open) {
        // RIM_EXIT does not exist for an open pocket (rejected structurally before).
        if (all.isEmpty()) {
            errors[GeneratedRole.SECTION] = problem("this wall does not meet the body of the open pocket", all)
        }
        val rim = classifyOpenPocketWall(all.map { edgeInfos[it] }, planeOrigin, normal, tol)
        if (rim.size != 1) {
            errors[GeneratedRole.RIM_ENTRY] =
                problem("expected exactly one edge in the plane of the pocketed face, got $rim", all)
        }
        val roles = linkedMapOf(GeneratedRole.SECTION to all, GeneratedRole.RIM_ENTRY to rim)
        if (!through) {
            val floorEdges = floor.toList()
            if (floorEdges.size != 1) {
                errors[GeneratedRole.FLOOR] = problem("expected exactly one floor edge, got $floorEdges", floorEdges)
            }
            roles[GeneratedRole.FLOOR] = floorEdges
        }
        return roles to errors
    }
    var entry = emptyList<Int>()
    var exit = emptyList<Int>()
    if (surface != null) {
        // A pocket on a curved face is always blind and inside (ADR-0135): the entry is the one wall edge on the face.
        entry = classifyCurvedPocketWall(all.map { edgeInfos[it] }, surface, tol).first
        if (entry.size != 1) {
            errors[GeneratedRole.RIM_ENTRY] =
                problem(
                    "expected exactly one edge on the pocketed ${surface.kind.name.lowercase()} face, got $entry " +
                        "(a wall across the seam or meeting other faces has several); use SECTION",
                    all,
                )
        }
        val floorEdges = floor.toList()
        if (floorEdges.size != 1) {
            errors[GeneratedRole.FLOOR] = problem("expected exactly one floor edge, got $floorEdges", floorEdges)
        }
        errors[GeneratedRole.RIM_EXIT] = problem("a blind pocket has no exit", all)
        return linkedMapOf(
            GeneratedRole.SECTION to all,
            GeneratedRole.RIM_ENTRY to entry,
            GeneratedRole.RIM_EXIT to emptyList<Int>(),
            GeneratedRole.FLOOR to floorEdges,
        ) to errors
    }
    try {
        val split = classifyPocketWall(all.map { edgeInfos[it] }, planeOrigin, normal, tol)
        entry = split.first
        exit = split.second
        if (entry.size != 1) {
            errors[GeneratedRole.RIM_ENTRY] =
                problem("expected exactly one edge in the plane of the pocketed face, got $entry", all)
        }
        if (through && exit.isEmpty()) {
            errors[GeneratedRole.RIM_EXIT] = problem("no exit edge", all)
        }
    } catch (e: EdgeNamingException) {
        // As for hole rims (ADR-0034): when the rims cannot be told apart both rim roles fail, SECTION stays.
        errors[GeneratedRole.RIM_ENTRY] = problem(e.message.orEmpty(), all)
        errors[GeneratedRole.RIM_EXIT] = problem(e.message.orEmpty(), all)
    }
    val floorEdges = floor.toList()
    if (!through && floorEdges.size != 1) {
        errors[GeneratedRole.FLOOR] = problem("expected exactly one floor edge, got $floorEdges", floorEdges)
    }
    val roles = LinkedHashMap<GeneratedRole, List<Int>>()
    roles[GeneratedRole.SECTION] = all
    roles[GeneratedRole.RIM_ENTRY] = entry
    if (through) {
        // A through pocket has no floor: the role does not exist (IllegalArgumentException when asked).
        roles[GeneratedRole.RIM_EXIT] = exit
    } else {
        // Like a blind hole: asking a blind pocket for its exit is a naming error, not an empty list.
        errors[GeneratedRole.RIM_EXIT] = problem("a blind pocket has no exit", all)
        roles[GeneratedRole.RIM_EXIT] = emptyList()
        roles[GeneratedRole.FLOOR] = floorEdges
    }
    return roles to errors
}

/** Unit-length check helper for hole directions. */
internal fun unitDirection(
    x: Double,
    y: Double,
    z: Double,
): Direction3 {
    val l = sqrt(x * x + y * y + z * z)
    return Direction3(x / l, y / l, z / l)
}

/** Lists up to [EdgeSelection.MAX_LISTED_CANDIDATES] faces for an error message. */
internal fun describeFaces(faces: List<FaceInfo>): String {
    val shown =
        faces.take(EdgeSelection.MAX_LISTED_CANDIDATES).joinToString("\n") {
            "  face ${it.index}: ${it.kind} area=${String.format(java.util.Locale.ROOT, "%.4g", it.area)}"
        }
    val more =
        if (faces.size > EdgeSelection.MAX_LISTED_CANDIDATES) {
            "\n  ... and ${faces.size - EdgeSelection.MAX_LISTED_CANDIDATES} more"
        } else {
            ""
        }
    return shown + more
}
