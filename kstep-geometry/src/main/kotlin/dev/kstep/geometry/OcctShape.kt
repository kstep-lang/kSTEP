package dev.kstep.geometry

import dev.kstep.geometry.drawing.DrawingLimits
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.geometry.drawing.decodeHiddenLineViews
import dev.kstep.geometry.occt.OcctBridge
import dev.kstep.geometry.select.DistanceOracle
import dev.kstep.geometry.select.EdgeInfo
import dev.kstep.geometry.select.FaceInfo
import dev.kstep.geometry.select.SelectionContext
import dev.kstep.geometry.select.VertexInfo
import dev.kstep.geometry.select.decodeEdgeInfo
import dev.kstep.geometry.select.decodeFaceInfo
import dev.kstep.geometry.select.decodeVertexInfo
import dev.kstep.geometry.style.ShapeStyle
import dev.kstep.geometry.style.StyleErrorKind
import dev.kstep.geometry.style.StyleException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.lang.ref.Cleaner
import java.lang.ref.Reference
import java.nio.file.Files
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

private val CLEANER: Cleaner = Cleaner.create()

/**
 * A live, native OCCT `TopoDS_Shape`, referenced from the JVM side only by an opaque [Long]
 * handle into the native bridge's own shape registry (see
 * `src/main/cpp/kstep_occt_bridge.cpp`). Only [OcctKernel] constructs one, via
 * [OcctKernel.makeBox].
 *
 * [AutoCloseable]: native shapes are not garbage-collected JVM memory, so they must be released
 * explicitly -- `use { }` is the intended call pattern (see every usage site in this module's own
 * `OcctBridgeSmokeTest`/`OcctBoxValidationExportTest`). A [Cleaner] registered in the constructor
 * is a *safety net* for a caller that forgets to close, not the primary release path -- it
 * captures **only the raw [Long] handle**, deliberately never `this`: a cleaner action that
 * captured the [OcctShape] instance itself would keep that instance permanently reachable through
 * the cleaner's own internal bookkeeping, so the instance would never become eligible for
 * collection and the cleaner action would never run. [close] unregisters the cleaner action once
 * it has run, so a caller who does use `use { }` correctly never actually depends on the cleaner
 * firing at all.
 */
class OcctShape internal constructor(
    private val handle: Long,
) : AutoCloseable {
    @Volatile
    private var closed = false

    private val cleanable: Cleaner.Cleanable = CLEANER.register(this, ReleaseAction(handle))

    /**
     * Unique B-Rep element counts, computed on first access and cached thereafter.
     *
     * [checkOpen] runs on *every* access, not just the first: caching the computed
     * [ShapeTopology] must never cache away the documented closed-shape check too, or a
     * `topology` access after [close] would silently return a stale value instead of throwing --
     * see [topologyValue]/[volumeValue] below, which hold the actual `by lazy` caching.
     *
     * @throws IllegalStateException if this shape is already [close]d.
     */
    val topology: ShapeTopology
        get() {
            checkOpen()
            return topologyValue
        }

    private val topologyValue: ShapeTopology by lazy {
        val counts =
            try {
                OcctBridge.nativeShapeCounts(handle)
            } finally {
                // Keeps `this` (and therefore the native handle the Cleaner will eventually
                // release) strongly reachable across the native call -- without this, the JIT is
                // free to treat `this` as dead the moment `handle` has been read out as a plain
                // Long, since nothing in the rest of this block dereferences `this` again. A GC
                // during the native call could then let the Cleaner's daemon thread free the
                // native shape (kstep_occt_bridge.cpp's nativeReleaseShape -> `delete`) while
                // this call is still using it -- a use-after-free, not a catchable exception. See
                // the class KDoc above and docs/adr/ADR-0005-occt-jni-bridge.adoc.
                Reference.reachabilityFence(this)
            }
        ShapeTopology(
            solids = counts[0],
            shells = counts[1],
            faces = counts[2],
            edges = counts[3],
            vertices = counts[4],
        )
    }

    /**
     * Volume, via OCCT's `BRepGProp` mass properties, computed on first access and cached
     * thereafter.
     *
     * [checkOpen] runs on *every* access -- see [topology]'s KDoc for why caching must not skip it.
     *
     * @throws IllegalStateException if this shape is already [close]d.
     */
    val volume: Double
        get() {
            checkOpen()
            return volumeValue
        }

    private val volumeValue: Double by lazy {
        try {
            OcctBridge.nativeShapeVolume(handle)
        } finally {
            // See topologyValue's KDoc above -- same use-after-free hazard, same fix.
            Reference.reachabilityFence(this)
        }
    }

    /**
     * Geometry of every edge, in the same order [OcctKernel.fillet]/[OcctKernel.chamfer] index
     * edges (computed on first access and cached). Welle L, ADR-0031.
     *
     * @throws IllegalStateException if this shape is already [close]d.
     * @throws IllegalArgumentException if the shape exceeds [OcctKernel.MAX_QUERY_EDGES] /
     *   [OcctKernel.MAX_QUERY_FACES].
     */
    val edges: List<EdgeInfo>
        get() {
            checkOpen()
            return geometryValue.first
        }

    /**
     * Geometry of every face (computed on first access and cached). Welle L, ADR-0031.
     *
     * @throws IllegalStateException if this shape is already [close]d.
     * @throws IllegalArgumentException if the shape exceeds the query limits.
     */
    val faces: List<FaceInfo>
        get() {
            checkOpen()
            return geometryValue.second
        }

    private val geometryValue: Pair<List<EdgeInfo>, List<FaceInfo>> by lazy {
        try {
            val edgeRaw = OcctBridge.nativeShapeEdgeInfo(handle)
            val faceRaw = OcctBridge.nativeShapeFaceInfo(handle)
            val adjacency = OcctBridge.nativeShapeFaceEdges(handle)
            val edgeInfos = decodeEdgeInfo(edgeRaw, adjacency)
            Pair(edgeInfos, decodeFaceInfo(faceRaw, adjacency, edgeInfos.size))
        } finally {
            // See topologyValue's KDoc above -- same use-after-free hazard, same fix.
            Reference.reachabilityFence(this)
        }
    }

    /**
     * Every vertex with the edges that end in it, in `TopExp::MapShapes(TopAbs_VERTEX)` order (computed on first
     * access, cached; kept separate from [edges]/[faces] so those do not pay for it). Welle Q, ADR-0037.
     *
     * @throws IllegalStateException if this shape is already [close]d.
     * @throws IllegalArgumentException if the shape exceeds the query limits.
     */
    val vertices: List<VertexInfo>
        get() {
            checkOpen()
            return verticesValue
        }

    private val verticesValue: List<VertexInfo> by lazy {
        try {
            val raw = OcctBridge.nativeShapeVertexInfo(handle)
            val adjacency = OcctBridge.nativeShapeVertexEdges(handle)
            decodeVertexInfo(raw, adjacency, topologyValue.edges)
        } finally {
            // See topologyValue's KDoc above -- same use-after-free hazard, same fix.
            Reference.reachabilityFence(this)
        }
    }

    /**
     * What a selector needs to be evaluated against this shape: edges, faces, lazily the vertices, and the native
     * distance query behind `nearest(...)`. `internal`: only [OcctKernel] resolves selectors.
     */
    internal fun selectionContext(): SelectionContext {
        checkOpen()
        return SelectionContext(
            edges = edges,
            faces = faces,
            vertices = { vertices },
            oracle =
                DistanceOracle { kind, point ->
                    withHandle { h -> OcctBridge.nativeShapeDistances(h, kind.nativeCode, point.x, point.y, point.z) }
                },
        )
    }

    /**
     * Exact axis-aligned bounding box (`BRepBndLib::AddOptimal`, no tolerance inflation), computed
     * on first access and cached; `null` if the shape has no extent.
     *
     * [checkOpen] runs on every access, like [volume].
     *
     * @throws IllegalStateException if this shape is already [close]d.
     */
    val boundingBox: BoundingBox?
        get() {
            checkOpen()
            return boundingBoxValue
        }

    private val boundingBoxValue: BoundingBox? by lazy {
        val raw =
            try {
                OcctBridge.nativeShapeBoundingBox(handle)
            } finally {
                Reference.reachabilityFence(this)
            }
        if (raw.size == 6) BoundingBox(raw[0], raw[1], raw[2], raw[3], raw[4], raw[5]) else null
    }

    /**
     * Writes this shape to a real STEP (ISO 10303-21) file via OCCT's own `STEPControl_Writer`.
     *
     * Calling this from multiple threads concurrently (on this or any other [OcctShape]) is
     * safe but fully serialized on the native side, because OCCT's STEP-schema selection is
     * process-global state -- see `kstep_occt_bridge.cpp`'s `nativeWriteStep`. This includes
     * safety against a concurrent [close] on the *same* [OcctShape] (from another thread, or via
     * the [Cleaner] safety net): the native side holds its shape registry's lock across the
     * entire handle-lookup-through-`Write()` critical section, so a concurrent release can only
     * ever run strictly before or strictly after this call, never interleaved with it -- see the
     * use-after-free note on `g_mutex`'s declaration in `kstep_occt_bridge.cpp`. If the release
     * wins the race, this call fails with [OcctGeometryException] (wrapping the native side's
     * "unknown handle" `IllegalStateException`) rather than reading freed memory. [topology] and
     * [volume] below get the same native-side protection, but surface it as a plain
     * `IllegalStateException` (they don't wrap native failures the way this method does).
     *
     * @param target destination path; resolved to an absolute, normalized path before writing.
     *   Its parent directory must already exist.
     * @param schema which STEP AP schema OCCT should tag the file with. Defaults to
     *   [StepSchema.AP242DIS], matching the rest of kSTEP's AP242 focus.
     * @param style colours and layers (ADR-0039). An empty style takes the unchanged `STEPControl_Writer` path
     *   (byte-identical to earlier versions); a non-empty one writes through `STEPCAFControl_Writer`. Face indices
     *   refer to [faces]; edge indices to [edges]. Colours may carry an opacity (ADR-0042; an opaque colour takes the
     *   unchanged pre-ADR-0042 path), edge colours must be opaque.
     * @return `target`, resolved to the same absolute/normalized path actually written.
     * @throws StyleException if a face or edge index of [style] does not exist.
     * @throws IllegalStateException if this shape is already [close]d.
     * @throws IllegalArgumentException if `target`'s parent directory does not exist or is not a
     *   directory.
     * @throws OcctGeometryException if OCCT's writer reports a non-success `IFSelect_ReturnStatus`.
     */
    fun writeStepFile(
        target: Path,
        schema: StepSchema = StepSchema.AP242DIS,
        style: ShapeStyle = ShapeStyle.NONE,
    ): Path {
        writeStepFileWithFaceNumbers(target, schema, style, emptyList())
        return target.toAbsolutePath().normalize()
    }

    /**
     * [writeStepFile] plus, for every index of [faceIndices] (indices into [faces]), the STEP entity number
     * (`#n`) OCCT gave the `ADVANCED_FACE` of that face in the written file (ADR-0164). With an empty list this is
     * exactly [writeStepFile]'s unchanged path and returns an empty map. A face OCCT recorded no entity for is absent
     * from the result; callers must verify the numbers geometrically before using them.
     *
     * @throws StyleException if a face index of [style] or [faceIndices] does not exist.
     * @throws IllegalArgumentException if [faceIndices] has duplicates or more than [MAX_FACE_NUMBERS] entries.
     */
    fun writeStepFileWithFaceNumbers(
        target: Path,
        schema: StepSchema = StepSchema.AP242DIS,
        style: ShapeStyle = ShapeStyle.NONE,
        faceIndices: List<Int>,
    ): Map<Int, Int> {
        checkOpen()
        require(faceIndices.size <= MAX_FACE_NUMBERS) {
            "too many faces requested: ${faceIndices.size} (limit $MAX_FACE_NUMBERS)"
        }
        require(faceIndices.toSet().size == faceIndices.size) { "duplicate face index requested" }
        val absolute = target.toAbsolutePath().normalize()
        val parent = absolute.parent
        require(parent != null && Files.isDirectory(parent)) {
            "Parent directory of $absolute does not exist or is not a directory: $parent"
        }
        if (faceIndices.isNotEmpty()) {
            val faceCount = faces.size
            faceIndices.firstOrNull { it < 0 || it >= faceCount }?.let {
                throw StyleException(StyleErrorKind.TARGET, "face index $it is outside 0..${faceCount - 1}")
            }
        }
        if (!style.isEmpty) {
            val faceCount = faces.size
            style.faces.firstOrNull { it.faceIndex >= faceCount }?.let {
                throw StyleException(
                    StyleErrorKind.TARGET,
                    "face index ${it.faceIndex} is outside 0..${faceCount - 1}",
                )
            }
            val edgeCount = edges.size
            style.edges.firstOrNull { it.edgeIndex >= edgeCount }?.let {
                throw StyleException(
                    StyleErrorKind.TARGET,
                    "edge index ${it.edgeIndex} is outside 0..${edgeCount - 1}",
                )
            }
        }
        val pmiFaces = faceIndices.toIntArray()
        var numbers: IntArray? = null
        val status =
            try {
                if (style.isEmpty) {
                    if (pmiFaces.isEmpty()) {
                        OcctBridge.nativeWriteStep(handle, absolute.toString(), schema.occtValue)
                    } else {
                        val raw =
                            OcctBridge.nativeWriteStepFaceNumbers(
                                handle,
                                absolute.toString(),
                                schema.occtValue,
                                pmiFaces,
                            )
                        numbers = raw
                        raw[0]
                    }
                } else {
                    val styled = style.faces.filter { it.colour != null || it.layer != null }
                    val partColour = style.colour?.toRgbaArray()
                    val faceIdx = IntArray(styled.size) { styled[it].faceIndex }
                    val faceCol =
                        DoubleArray(styled.size * 4) { i ->
                            styled[i / 4].colour?.toRgbaArray()?.get(i % 4) ?: Double.NaN
                        }
                    val faceLayers = Array(styled.size) { styled[it].layer }
                    val edgeIdx = IntArray(style.edges.size) { style.edges[it].edgeIndex }
                    val edgeCol = DoubleArray(style.edges.size * 3) { i -> style.edges[i / 3].colour.toArray()[i % 3] }
                    if (pmiFaces.isEmpty()) {
                        OcctBridge.nativeWriteStepStyled(
                            handle,
                            absolute.toString(),
                            schema.occtValue,
                            partColour,
                            style.layer,
                            faceIdx,
                            faceCol,
                            faceLayers,
                            edgeIdx,
                            edgeCol,
                        )
                    } else {
                        val raw =
                            OcctBridge.nativeWriteStepStyledFaceNumbers(
                                handle,
                                absolute.toString(),
                                schema.occtValue,
                                partColour,
                                style.layer,
                                faceIdx,
                                faceCol,
                                faceLayers,
                                edgeIdx,
                                edgeCol,
                                pmiFaces,
                            )
                        numbers = raw
                        raw[0]
                    }
                }
            } catch (e: RuntimeException) {
                throw OcctGeometryException("OCCT STEP export failed for $absolute", e)
            } finally {
                // See topologyValue's KDoc above -- same use-after-free hazard, same fix.
                Reference.reachabilityFence(this)
            }
        // IFSelect_ReturnStatus: IFSelect_RetVoid=0, IFSelect_RetDone=1 (success), RetError=2,
        // RetFail=3, RetStop=4 -- see OCCT's IFSelect_ReturnStatus.hxx.
        if (status != 1) {
            throw OcctGeometryException(
                "OCCT STEP export to $absolute returned IFSelect_ReturnStatus=$status (expected 1/RetDone)",
            )
        }
        val raw = numbers ?: return emptyMap()
        if (raw.size != pmiFaces.size + 1) {
            throw OcctGeometryException("OCCT face-number result has an unexpected length ${raw.size}")
        }
        val result = LinkedHashMap<Int, Int>()
        for ((i, face) in pmiFaces.withIndex()) {
            val n = raw[i + 1]
            if (n > 0) result[face] = n
        }
        return result
    }

    /**
     * Triangulates this shape's surface and returns the result as a [TriangleMesh].
     *
     * DELIBERATELY NOT cached (unlike [topology]/[volume]): the native triangulation is
     * discarded again right after extraction (`BRepTools::Clean`, see
     * [dev.kstep.geometry.occt.OcctBridge.nativeShapeTriangles]'s KDoc) -- a JVM-side cache would
     * just rebuild, for this [OcctShape]'s entire remaining lifetime, the memory `Clean` was
     * meant to give back.
     *
     * @param toleranceMm optional absolute chordal deviation in mm (Welle AB, ADR-0049); `null` keeps the automatic
     *   default. Clamped natively, see [dev.kstep.geometry.occt.OcctBridge.nativeShapeTrianglesWithTolerance].
     * @throws IllegalStateException if this shape is already [close]d.
     * @throws IllegalArgumentException if [toleranceMm] is not finite and > 0, or the shape exceeds the native triangle-count guard
     *   ([OcctKernel.MAX_TRIANGLES]).
     * @throws OcctGeometryException if OCCT itself fails to triangulate the shape.
     */
    fun triangulate(toleranceMm: Double? = null): TriangleMesh {
        require(toleranceMm == null || (toleranceMm.isFinite() && toleranceMm > 0.0)) {
            "toleranceMm must be finite and > 0, got $toleranceMm"
        }
        return withHandle { h ->
            val raw =
                try {
                    if (toleranceMm == null) {
                        OcctBridge.nativeShapeTriangles(h)
                    } else {
                        OcctBridge.nativeShapeTrianglesWithTolerance(h, toleranceMm)
                    }
                } catch (e: IllegalArgumentException) {
                    // Native DoS-/range-check failure must surface as-is, not be reinterpreted as
                    // a geometry failure -- same rule as OcctKernel.fillet's identical ordering.
                    // IllegalArgumentException IS a RuntimeException, so this catch MUST come
                    // before the general RuntimeException catch below.
                    throw e
                } catch (e: RuntimeException) {
                    throw OcctGeometryException("OCCT failed to triangulate shape (handle=$handle)", e)
                }
            decodeTriangles(raw)
        }
    }

    /**
     * Like [triangulate], but also reports how many triangles each face contributed, from the same meshing run
     * (Welle G11, ADR-0119). `faceTriangleCounts[i]` belongs to face index `i` ([faces] `[i].index`); the triangles of
     * face `i` are contiguous in the mesh and the faces appear in index order. Not cached, like [triangulate].
     *
     * @param toleranceMm optional absolute chordal deviation in mm; `null` keeps the automatic default.
     * @throws IllegalStateException if this shape is already [close]d.
     * @throws IllegalArgumentException if [toleranceMm] is not finite and > 0, or the shape exceeds the triangle guard.
     * @throws OcctGeometryException if OCCT fails to triangulate the shape or returns an inconsistent payload.
     */
    fun triangulateWithFaceTriangleCounts(toleranceMm: Double? = null): TriangulatedWithFaces {
        require(toleranceMm == null || (toleranceMm.isFinite() && toleranceMm > 0.0)) {
            "toleranceMm must be finite and > 0, got $toleranceMm"
        }
        return withHandle { h ->
            val raw =
                try {
                    OcctBridge.nativeShapeTrianglesWithFaceCounts(h, toleranceMm ?: 0.0)
                } catch (e: IllegalArgumentException) {
                    throw e
                } catch (e: RuntimeException) {
                    throw OcctGeometryException("OCCT failed to triangulate shape (handle=$handle)", e)
                }
            try {
                decodeTrianglesWithFaceCounts(raw)
            } catch (e: IllegalStateException) {
                throw OcctGeometryException("OCCT returned a malformed face-count payload (handle=$handle)", e)
            }
        }
    }

    /**
     * Triangulates this shape with the finer angular deflection of the 2D preview (SVG/PNG, ADR-0165). Same contract as
     * [triangulate]; the registered shape keeps no triangulation afterwards, so [triangulate] output is unaffected by
     * calling this. Prefer [triangulateForPreviewOrCoarse] in render paths: it falls back to the export mesh when the
     * fine mesh would be too large for an SVG.
     */
    fun triangulateForPreview(toleranceMm: Double? = null): TriangleMesh {
        require(toleranceMm == null || (toleranceMm.isFinite() && toleranceMm > 0.0)) {
            "toleranceMm must be finite and > 0, got $toleranceMm"
        }
        return withHandle { h ->
            val raw =
                try {
                    OcctBridge.nativeShapeTrianglesPreview(h, toleranceMm ?: 0.0)
                } catch (e: IllegalArgumentException) {
                    throw e
                } catch (e: RuntimeException) {
                    throw OcctGeometryException("OCCT failed to triangulate shape (handle=$handle)", e)
                }
            decodeTriangles(raw)
        }
    }

    /** The face-count variant of [triangulateForPreview] (same layout contract as [triangulateWithFaceTriangleCounts]). */
    fun triangulateForPreviewWithFaceTriangleCounts(toleranceMm: Double? = null): TriangulatedWithFaces {
        require(toleranceMm == null || (toleranceMm.isFinite() && toleranceMm > 0.0)) {
            "toleranceMm must be finite and > 0, got $toleranceMm"
        }
        return withHandle { h ->
            val raw =
                try {
                    OcctBridge.nativeShapeTrianglesPreviewWithFaceCounts(h, toleranceMm ?: 0.0)
                } catch (e: IllegalArgumentException) {
                    throw e
                } catch (e: RuntimeException) {
                    throw OcctGeometryException("OCCT failed to triangulate shape (handle=$handle)", e)
                }
            try {
                decodeTrianglesWithFaceCounts(raw)
            } catch (e: IllegalStateException) {
                throw OcctGeometryException("OCCT returned a malformed face-count payload (handle=$handle)", e)
            }
        }
    }

    /**
     * Preview mesh with a budget: meshes with the fine preview parameters; if the result exceeds [maxTriangles] or the
     * native triangle guard trips, re-meshes with the export parameters ([triangulate]) and logs both counts once.
     * A user-supplied [toleranceMm] that is invalid still throws.
     */
    fun triangulateForPreviewOrCoarse(
        toleranceMm: Double? = null,
        maxTriangles: Int = PreviewMeshing.MAX_PREVIEW_TRIANGLES,
    ): TriangleMesh {
        val fine =
            try {
                triangulateForPreview(toleranceMm)
            } catch (e: IllegalArgumentException) {
                if (toleranceMm != null && !(toleranceMm.isFinite() && toleranceMm > 0.0)) throw e
                logger.info { "Preview mesh exceeded the native triangle guard; falling back to the export mesh." }
                return triangulate(toleranceMm)
            }
        if (fine.triangleCount <= maxTriangles) return fine
        val coarse = triangulate(toleranceMm)
        logger.info {
            "Preview mesh has ${fine.triangleCount} triangles (> $maxTriangles); " +
                "falling back to the export mesh with ${coarse.triangleCount} triangles."
        }
        return coarse
    }

    /** Face-count variant of [triangulateForPreviewOrCoarse]; the fallback keeps the counts of the same (coarse) run. */
    fun triangulateForPreviewWithFaceTriangleCountsOrCoarse(
        toleranceMm: Double? = null,
        maxTriangles: Int = PreviewMeshing.MAX_PREVIEW_TRIANGLES,
    ): TriangulatedWithFaces {
        val fine =
            try {
                triangulateForPreviewWithFaceTriangleCounts(toleranceMm)
            } catch (e: IllegalArgumentException) {
                if (toleranceMm != null && !(toleranceMm.isFinite() && toleranceMm > 0.0)) throw e
                logger.info { "Preview mesh exceeded the native triangle guard; falling back to the export mesh." }
                return triangulateWithFaceTriangleCounts(toleranceMm)
            }
        if (fine.mesh.triangleCount <= maxTriangles) return fine
        val coarse = triangulateWithFaceTriangleCounts(toleranceMm)
        logger.info {
            "Preview mesh has ${fine.mesh.triangleCount} triangles (> $maxTriangles); " +
                "falling back to the export mesh with ${coarse.mesh.triangleCount} triangles."
        }
        return coarse
    }

    /**
     * Projects this shape into the given [views] with exact hidden-line removal (ADR-0166): sharp edges and outlines,
     * visible and hidden; tangent edges and iso lines are omitted. Coordinates are view-local mm.
     *
     * @param toleranceMm sampling chord for curved edges; `null` = diagonal / 2000, clamped to `[0.001, 1.0]`.
     * @throws IllegalArgumentException if [views] is empty, has duplicates or more than
     *   [dev.kstep.geometry.drawing.DrawingLimits.MAX_DRAWING_VIEWS] entries, [toleranceMm] is not finite and > 0, or
     *   the face/point caps are exceeded.
     * @throws IllegalStateException if this shape is closed.
     * @throws OcctGeometryException if OCCT fails.
     */
    fun projectHiddenLines(
        views: List<ViewDirection>,
        toleranceMm: Double? = null,
    ): List<ProjectedView> =
        projectHiddenLines(views, toleranceMm, DrawingLimits.MAX_DRAWING_INPUT_FACES, DrawingLimits.MAX_DRAWING_POINTS)

    /**
     * Like the overload above with caller caps; the native constants in [DrawingLimits] remain the upper bound, so a
     * caller can only lower them.
     */
    fun projectHiddenLines(
        views: List<ViewDirection>,
        toleranceMm: Double?,
        maxInputFaces: Int,
        maxPoints: Int,
    ): List<ProjectedView> {
        require(views.isNotEmpty() && views.size <= DrawingLimits.MAX_DRAWING_VIEWS) {
            "views must hold 1..${DrawingLimits.MAX_DRAWING_VIEWS} entries, got ${views.size}"
        }
        require(views.toSet().size == views.size) { "views must be distinct" }
        require(toleranceMm == null || (toleranceMm.isFinite() && toleranceMm > 0.0)) {
            "toleranceMm must be finite and > 0, got $toleranceMm"
        }
        val chord =
            toleranceMm ?: boundingBox?.let {
                val dx = it.maxX - it.minX
                val dy = it.maxY - it.minY
                val dz = it.maxZ - it.minZ
                Math.sqrt(dx * dx + dy * dy + dz * dz) / 2000.0
            } ?: 0.1
        val axes = DoubleArray(views.size * 6)
        views.forEachIndexed { i, v ->
            v.normal.copyInto(axes, i * 6)
            v.xAxis.copyInto(axes, i * 6 + 3)
        }
        return withHandle { h ->
            val raw =
                try {
                    OcctBridge.nativeHiddenLineViews(
                        longArrayOf(h),
                        axes,
                        chord.coerceIn(1e-3, 1.0),
                        maxInputFaces,
                        maxPoints,
                    )
                } catch (e: IllegalArgumentException) {
                    throw e
                } catch (e: RuntimeException) {
                    throw OcctGeometryException("OCCT failed to compute hidden-line views (handle=$handle)", e)
                }
            try {
                decodeHiddenLineViews(raw, views)
            } catch (e: IllegalStateException) {
                throw OcctGeometryException("OCCT returned an inconsistent hidden-line payload", e)
            }
        }
    }

    /**
     * Runs [block] with this shape's native handle, with the two invariants every existing native
     * call site in this class already upholds applied centrally: [checkOpen] first, and a
     * [Reference.reachabilityFence] around the call so the [Cleaner] cannot free the native shape
     * mid-call (see [topologyValue]'s KDoc for the full use-after-free rationale).
     *
     * `internal`: only [OcctKernel] (same module) uses this, for operations that consume an
     * existing shape and produce a new one ([OcctKernel.fillet]). It deliberately does NOT expose
     * the raw handle as a property -- a bare `internal val handle` would let a caller read it once
     * and use it later, outside both guarantees above.
     *
     * Note the close() race is still resolved on the native side, not here: a concurrent close()
     * between [checkOpen] and the native call leaves the native lookup to reject an unknown handle
     * with `IllegalStateException` -- never a dereference of freed memory. See
     * `kstep_occt_bridge.cpp`'s `g_mutex` note.
     */
    internal fun <T> withHandle(block: (Long) -> T): T {
        checkOpen()
        return try {
            block(handle)
        } finally {
            Reference.reachabilityFence(this)
        }
    }

    /** Idempotent: a second/later call is a silent no-op, matching [AutoCloseable]'s contract. */
    override fun close() {
        if (closed) return
        closed = true
        cleanable.clean()
    }

    private fun checkOpen() {
        check(!closed) { "OcctShape (handle=$handle) is already closed" }
    }

    /**
     * Captures ONLY [handle] -- never the enclosing [OcctShape] instance -- so the [Cleaner] can
     * actually detect the shape becoming unreachable. See the class KDoc above.
     */
    private class ReleaseAction(
        private val handle: Long,
    ) : Runnable {
        override fun run() {
            try {
                OcctBridge.nativeReleaseShape(handle)
            } catch (e: Throwable) {
                // A Cleaner action must never throw -- the Cleaner thread would otherwise
                // silently stop processing further cleanup actions for every other shape too.
                logger.warn(e) { "Failed to release native OCCT shape handle=$handle" }
            }
        }
    }
}

/**
 * Decodes [OcctBridge.nativeShapeTriangles]'s header-prefixed return layout (see that function's
 * KDoc) into a [TriangleMesh]. `internal`, not `private` to [OcctShape.triangulate]: a dedicated
 * set of unit tests exercises this decoding logic directly against hand-built `DoubleArray`s,
 * without needing OCCT itself -- see the `decodeTriangles: ...` tests in `MeshCompositionTest`.
 *
 * The triangle-count header ([raw]'s first element) is validated BEFORE it is used in any
 * multiplication or array-slicing arithmetic ([OcctKernel.MAX_TRIANGLES] bound, non-negative,
 * exactly integral) -- this is the actual security boundary against a corrupted/hostile header
 * value forcing an oversized allocation or an integer overflow in `1 + 18*n`; see
 * docs/adr/ADR-0018-smooth-vertex-normals.adoc's Security section. The native side already
 * enforces the same [OcctKernel.MAX_TRIANGLES] bound on its own triangle count before it ever
 * writes this header, so a legitimate caller never trips this -- it exists for a caller that
 * bypasses [OcctShape] entirely and calls [OcctBridge.nativeShapeTriangles] (or a hand-rolled
 * `DoubleArray`) directly.
 *
 * @throws IllegalStateException if [raw] is empty (every real result -- including "zero
 *   triangles" -- carries at least the one header element), if the header value is not a
 *   non-negative integer within `[0, OcctKernel.MAX_TRIANGLES]`, or if [raw]'s total length
 *   matches neither the no-normals layout (`1 + 9*N`) nor the with-normals layout (`1 + 18*N`)
 *   for the decoded `N`.
 */
internal fun decodeTriangles(raw: DoubleArray): TriangleMesh {
    check(
        raw.isNotEmpty(),
    ) { "native triangle payload must carry a header element (triangle count), got an empty array" }
    val headerValue = raw[0]
    val n = headerValue.toInt()
    check(headerValue.isFinite() && n.toDouble() == headerValue && n in 0..OcctKernel.MAX_TRIANGLES) {
        "malformed or out-of-range triangle count header: $headerValue (must be an integer in [0, ${OcctKernel.MAX_TRIANGLES}])"
    }
    // Length validated BEFORE any copyOfRange call below -- copyOfRange itself throws
    // IndexOutOfBoundsException (not this function's own IllegalStateException) for an
    // out-of-range slice, which would leak an implementation-detail exception type for a
    // malformed payload instead of this function's own documented contract.
    val noNormalsLength = 1 + 9 * n
    val withNormalsLength = 1 + 18 * n
    val hasNormals =
        when (raw.size) {
            noNormalsLength -> false
            withNormalsLength -> true
            else ->
                error(
                    "malformed native triangle payload: size=${raw.size} matches neither the no-normals " +
                        "layout ($noNormalsLength) nor the with-normals layout ($withNormalsLength) for " +
                        "triangleCount=$n",
                )
        }
    val positions = raw.copyOfRange(1, noNormalsLength)
    val normals = if (hasNormals) raw.copyOfRange(noNormalsLength, withNormalsLength) else null
    return TriangleMesh(positions, normals)
}

/**
 * A triangulated shape together with the per-face triangle counts of the same meshing run (Welle G11, ADR-0119).
 * `faceTriangleCounts[i]` is the number of triangles of face index `i`; they sum to `mesh.triangleCount`.
 */
class TriangulatedWithFaces(
    val mesh: TriangleMesh,
    faceTriangleCounts: IntArray,
) {
    /** Defensive copy; the array never changes after construction. */
    val faceTriangleCounts: IntArray = faceTriangleCounts.copyOf()
        get() = field.copyOf()
}

/**
 * Decodes [OcctBridge.nativeShapeTrianglesWithFaceCounts]'s layout `[N, F, 9N positions, (9N normals), F counts]`.
 * N and F are validated (finite, integral, `N in 0..MAX_TRIANGLES`, `F in 0..MAX_FACES`) before any size arithmetic;
 * the length must match exactly one of `2 + 9N + F` / `2 + 18N + F` (long arithmetic, no overflow), every count must be
 * a non-negative integer and the counts must sum to N.
 *
 * @throws IllegalStateException on any malformed payload.
 */
internal fun decodeTrianglesWithFaceCounts(raw: DoubleArray): TriangulatedWithFaces {
    check(raw.size >= 2) { "native face-count payload must carry two header elements, got size=${raw.size}" }
    val nValue = raw[0]
    val fValue = raw[1]
    val n = nValue.toInt()
    val f = fValue.toInt()
    check(nValue.isFinite() && n.toDouble() == nValue && n in 0..OcctKernel.MAX_TRIANGLES) {
        "malformed or out-of-range triangle count header: $nValue (must be an integer in [0, ${OcctKernel.MAX_TRIANGLES}])"
    }
    check(fValue.isFinite() && f.toDouble() == fValue && f in 0..MAX_FACE_COUNT_FACES) {
        "malformed or out-of-range face count header: $fValue (must be an integer in [0, $MAX_FACE_COUNT_FACES])"
    }
    val noNormalsLength = 2L + 9L * n + f
    val withNormalsLength = 2L + 18L * n + f
    val hasNormals =
        when (raw.size.toLong()) {
            noNormalsLength -> false
            withNormalsLength -> true
            else ->
                error(
                    "malformed native face-count payload: size=${raw.size} matches neither the no-normals layout " +
                        "($noNormalsLength) nor the with-normals layout ($withNormalsLength) for N=$n, F=$f",
                )
        }
    val positionsEnd = 2 + 9 * n
    val normalsEnd = if (hasNormals) positionsEnd + 9 * n else positionsEnd
    val counts = IntArray(f)
    var sum = 0L
    for (i in 0 until f) {
        val v = raw[normalsEnd + i]
        val c = v.toInt()
        check(v.isFinite() && c.toDouble() == v && c >= 0) { "malformed face triangle count at face $i: $v" }
        counts[i] = c
        sum += c
    }
    check(sum == n.toLong()) { "face triangle counts sum to $sum but the triangle count is $n" }
    val positions = raw.copyOfRange(2, positionsEnd)
    val normals = if (hasNormals) raw.copyOfRange(positionsEnd, normalsEnd) else null
    return TriangulatedWithFaces(TriangleMesh(positions, normals), counts)
}

/** Upper bound on faces whose STEP entity numbers one write may request (ADR-0164). */
internal const val MAX_FACE_NUMBERS = 1024

/** Upper bound for the face-count header (decoder sanity bound; the native face count is limited by the shape). */
private const val MAX_FACE_COUNT_FACES = 10_000_000
