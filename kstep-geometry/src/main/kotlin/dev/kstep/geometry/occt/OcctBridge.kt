package dev.kstep.geometry.occt

/**
 * Raw JNI declarations for the `kstep_occt_bridge` native library (see
 * `src/main/cpp/kstep_occt_bridge.cpp`).
 *
 * A plain Kotlin `object`, not `@JvmStatic` and not a `companion object` -- the Kotlin compiler
 * emits this as JVM *instance* methods on the object's singleton instance, so every native symbol
 * below carries a `jobject` second parameter
 * (`Java_dev_kstep_geometry_occt_OcctBridge_<name>(JNIEnv*, jobject, ...)`), NOT
 * `..._OcctBridge_00024Companion_...`, which a `companion object` would produce instead. Verify
 * with `nm -D --defined-only <library>.so` after any signature change here.
 *
 * Public (not `internal`) so that [dev.kstep.tests.OcctBridgeSmokeTest] can exercise the raw
 * bridge directly for a scenario [dev.kstep.geometry.OcctKernel]'s own public API can never
 * reach on its own -- an unknown/garbage native handle (`OcctKernel`/[dev.kstep.geometry.OcctShape]
 * only ever hand out handles the native side actually registered). This is still an
 * implementation-detail package by convention, not a stable public API: nothing outside
 * `dev.kstep.geometry` itself (and its own test suite) should depend on it.
 */
object OcctBridge {
    external fun nativeOcctVersion(): String

    external fun nativeMakeBox(
        dx: Double,
        dy: Double,
        dz: Double,
    ): Long

    external fun nativeShapeCounts(handle: Long): IntArray

    external fun nativeShapeVolume(handle: Long): Double

    /**
     * Mass properties (ADR-0188), exactly 9 doubles: volume, area, centroid x/y/z (NaN when none),
     * centroid kind (0 none, 1 volume, 2 surface), valid (1/0), solid count, reserved (0).
     */
    external fun nativeShapeMeasure(handle: Long): DoubleArray

    external fun nativeWriteStep(
        handle: Long,
        absolutePath: String,
        schema: String,
    ): Int

    /**
     * Writes the shape through `STEPCAFControl_Writer` with colours and layers (ADR-0039, ADR-0042): [partColour] is
     * null or `[r, g, b, a]` (sRGB 0..1, a = opacity), [partLayer] the layer of the whole part. Per styled face,
     * [faceIndices] holds the index (`TopExp::MapShapes(FACE)` order), [faceColours] four values `r, g, b, a` (NaN in
     * the first = no colour) and [faceLayers] the layer or null. Per coloured edge, [edgeIndices] holds the index
     * (`TopExp::MapShapes(EDGE)` order) and [edgeColours] three values `r, g, b` (edge colours are opaque). Returns
     * the `IFSelect_ReturnStatus` (1 = done); invalid arguments throw `IllegalArgumentException`.
     */
    external fun nativeWriteStepStyled(
        handle: Long,
        absolutePath: String,
        schema: String,
        partColour: DoubleArray?,
        partLayer: String?,
        faceIndices: IntArray,
        faceColours: DoubleArray,
        faceLayers: Array<String?>,
        edgeIndices: IntArray,
        edgeColours: DoubleArray,
    ): Int

    /**
     * ADR-0164: like [nativeWriteStep], plus the STEP entity number OCCT gave the `ADVANCED_FACE` of each face in
     * [faceIndices] (`TopExp::MapShapes(FACE)` order). Returns `[status, n_0, .., n_k-1]`; a number is 0 when OCCT recorded
     * no entity for that face. Callers must cross-check every number geometrically before relying on it.
     */
    external fun nativeWriteStepFaceNumbers(
        handle: Long,
        absolutePath: String,
        schema: String,
        faceIndices: IntArray,
    ): IntArray

    /** ADR-0164: the [nativeWriteStepStyled] variant of [nativeWriteStepFaceNumbers]; same result layout. */
    external fun nativeWriteStepStyledFaceNumbers(
        handle: Long,
        absolutePath: String,
        schema: String,
        partColour: DoubleArray?,
        partLayer: String?,
        faceIndices: IntArray,
        faceColours: DoubleArray,
        faceLayers: Array<String?>,
        edgeIndices: IntArray,
        edgeColours: DoubleArray,
        pmiFaceIndices: IntArray,
    ): IntArray

    /** Number of XCAF documents currently open in the process (test-only: leak detection). */
    external fun nativeXcafDocumentCount(): Int

    external fun nativeReleaseShape(handle: Long)

    /**
     * Extrudes a closed planar polygon (XY plane, z = 0) into a solid via
     * `BRepBuilderAPI_MakePolygon` -> `BRepBuilderAPI_MakeFace` -> `BRepPrimAPI_MakePrism`.
     *
     * @param profileXy flat x,y pairs: `[x0, y0, x1, y1, ...]`. Length must be even and in
     *   `[2*OcctKernel.MIN_PROFILE_POINTS, 2*OcctKernel.MAX_PROFILE_POINTS]`. The polygon is
     *   closed by the native side -- the caller must NOT repeat the first point at the end.
     * @param height signed extrusion distance along +Z. Negative is allowed and yields a positive
     *   volume (verified against OCCT 7.9.2).
     * @return a fresh native shape handle.
     */
    external fun nativeExtrudeProfile(
        profileXy: DoubleArray,
        height: Double,
    ): Long

    /**
     * Fillets one or more edges of an existing shape via `BRepFilletAPI_MakeFillet`, returning a
     * NEW shape handle; the input shape is left untouched and still owned by its caller.
     *
     * @param edgeIndices 0-based indices into the same `TopExp::MapShapes(TopAbs_EDGE)` ordering
     *   that backs [dev.kstep.geometry.ShapeTopology.edges]. Converted to OCCT's 1-based map
     *   indexing natively.
     * @param radius fillet radius, same units as the shape.
     */
    external fun nativeFilletEdges(
        handle: Long,
        edgeIndices: IntArray,
        radius: Double,
    ): Long

    /**
     * Returns a rigidly transformed COPY of the shape (`BRepBuilderAPI_Transform`, copy=true).
     *
     * @param matrix row-major 3x4 `[r00 r01 r02 tx, r10 r11 r12 ty, r20 r21 r22 tz]`; the rotation
     *   block must be orthonormal with determinant > 0 (no scaling, shear or reflection; use [nativeMirrorShape] /
     *   [nativeScaleShape] for those).
     * @throws NullPointerException if `matrix` is null.
     * @throws IllegalArgumentException if `matrix` does not have 12 finite entries, the translation
     *   exceeds [dev.kstep.geometry.OcctKernel.MAX_ABS_COORDINATE], or the rotation block is not a
     *   proper rotation.
     * @throws IllegalStateException if `handle` is unknown.
     */
    external fun nativeTransformShape(
        handle: Long,
        matrix: DoubleArray,
    ): Long

    /**
     * Builds a cylinder (`BRepPrimAPI_MakeCylinder`) whose base circle is centred at `(ox, oy, oz)`
     * with axis direction `(dx, dy, dz)` (need not be normalized, must not be null).
     *
     * @throws IllegalArgumentException if radius/height are not finite and within
     *   `[MIN_DIMENSION, MAX_DIMENSION]`, the origin is not finite/within range, or the direction
     *   is not finite or shorter than [dev.kstep.geometry.OcctKernel.MIN_DIRECTION_LENGTH].
     */
    external fun nativeMakeCylinder(
        radius: Double,
        height: Double,
        ox: Double,
        oy: Double,
        oz: Double,
        dx: Double,
        dy: Double,
        dz: Double,
    ): Long

    /**
     * Boolean operation `left <op> right` (`op`: 0 = fuse, 1 = cut, 2 = common) producing a single
     * solid.
     *
     * @throws IllegalArgumentException if `op` is unknown, an operand exceeds
     *   [dev.kstep.geometry.OcctKernel.MAX_BOOLEAN_INPUT_FACES] faces or contains no solid.
     * @throws IllegalStateException if a handle is unknown, OCCT reports an error, or the result has
     *   more than one disjoint solid.
     * @throws dev.kstep.geometry.OcctEmptyResultException if the result contains no volume.
     */
    external fun nativeBooleanOp(
        op: Int,
        left: Long,
        right: Long,
    ): Long

    /**
     * Revolves a closed planar XY profile about a coordinate axis through the origin
     * (`BRepPrimAPI_MakeRevol`; `axis`: 0 = X, 1 = Y).
     *
     * @throws IllegalArgumentException for an invalid profile, angle outside
     *   `[MIN_REVOLVE_ANGLE_DEGREES, 360]`, unknown axis, a profile crossing the axis, or a
     *   degenerate result.
     */
    external fun nativeRevolveProfile(
        profileXy: DoubleArray,
        angleDegrees: Double,
        axis: Int,
    ): Long

    /** Cone or truncated cone, radius1 at the base centre, radius2 at height along the direction (ADR-0107). */
    external fun nativeMakeCone(
        radius1: Double,
        radius2: Double,
        height: Double,
        ox: Double,
        oy: Double,
        oz: Double,
        dx: Double,
        dy: Double,
        dz: Double,
    ): Long

    /** Full sphere around `(ox, oy, oz)` (ADR-0107). */
    external fun nativeMakeSphere(
        radius: Double,
        ox: Double,
        oy: Double,
        oz: Double,
    ): Long

    /** Full ring torus, major and minor radius around the axis through `(ox, oy, oz)` (ADR-0174). */
    external fun nativeMakeTorus(
        majorRadius: Double,
        minorRadius: Double,
        ox: Double,
        oy: Double,
        oz: Double,
        dx: Double,
        dy: Double,
        dz: Double,
    ): Long

    /** Cylindrical helix as one edge in a wire, around the axis through `(ox, oy, oz)` (ADR-0183). */
    external fun nativeMakeHelix(
        radius: Double,
        pitch: Double,
        height: Double,
        ox: Double,
        oy: Double,
        oz: Double,
        dx: Double,
        dy: Double,
        dz: Double,
        leftHanded: Boolean,
    ): Long

    /**
     * Single clamped B-spline/NURBS patch as one face (ADR-0182). Poles row-major (U rows, V cols), 3 doubles each;
     * [weights] is null or row-major with one entry per pole; knots are compact (distinct values + multiplicities).
     */
    external fun nativeMakeBsplineSurface(
        rows: Int,
        cols: Int,
        poles: DoubleArray?,
        weights: DoubleArray?,
        degreeU: Int,
        degreeV: Int,
        uKnots: DoubleArray?,
        uMults: IntArray?,
        vKnots: DoubleArray?,
        vMults: IntArray?,
    ): Long

    /** [nativeRevolveProfile] about an arbitrary line in the XY plane (ADR-0107). */
    external fun nativeRevolveProfileLine(
        profileXy: DoubleArray,
        angleDegrees: Double,
        originX: Double,
        originY: Double,
        dirX: Double,
        dirY: Double,
    ): Long

    /** [nativeRevolveProfileLine] plus the generation map in `outMap[0]`. */
    external fun nativeRevolveProfileLineNamed(
        profileXy: DoubleArray,
        angleDegrees: Double,
        originX: Double,
        originY: Double,
        dirX: Double,
        dirY: Double,
        vertexXy: DoubleArray,
        segQuery: DoubleArray,
        outMap: Array<IntArray?>,
    ): Long

    /** [nativeRevolveRegion] about an arbitrary line in the XY plane (ADR-0107). */
    external fun nativeRevolveRegionLine(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        angleDegrees: Double,
        originX: Double,
        originY: Double,
        dirX: Double,
        dirY: Double,
    ): Long

    /** [nativeRevolveRegionLine] plus the generation map in `outMap[0]`. */
    external fun nativeRevolveRegionLineNamed(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        angleDegrees: Double,
        originX: Double,
        originY: Double,
        dirX: Double,
        dirY: Double,
        vertexXy: DoubleArray,
        segQuery: DoubleArray,
        outMap: Array<IntArray?>,
    ): Long

    /**
     * Chamfers (symmetric distance) the given edges, 0-based into the same
     * `TopExp::MapShapes(TopAbs_EDGE)` ordering [nativeFilletEdges] uses.
     */
    external fun nativeChamferEdges(
        handle: Long,
        edgeIndices: IntArray,
        distance: Double,
    ): Long

    /**
     * Triangulates the surface of the shape (`BRepMesh_IncrementalMesh`) and returns a
     * header-prefixed, index-free triangle soup with an OPTIONAL per-vertex-normal block: winding
     * normalized to point outward, vertices in world coordinates.
     *
     * DELIBERATELY WITHOUT a quality parameter: the linear deflection is derived natively from
     * the shape's bounding-box diagonale (x 0.005, clamped to `[1e-5, 1e3]`). The only input is
     * therefore the already-hardened handle -- a caller cannot force a `deflection=1e-9` DoS. A
     * quality knob is Folge-Welle V-8's job, once something actually needs it.
     *
     * The triangulation is discarded again natively via `BRepTools::Clean` (RAII) right after
     * extraction, so the shape does not grow with every call -- this makes the call repeatable
     * and idempotent, but not free (re-meshed every time).
     *
     * Per-vertex normals were added in a later wave (see
     * docs/adr/ADR-0018-smooth-vertex-normals.adoc): the native side runs
     * `BRepLib_ToolTriangulatedShape::ComputeNormals` per face (only where OCCT's own mesher did
     * not already attach normals) and, if and ONLY if *every* face in the shape ends up with
     * normals, extracts a per-vertex normal for each triangle corner alongside its position --
     * all-or-nothing, exactly like [dev.kstep.geometry.TriangleMesh.vertexNormals]'s own KDoc
     * documents. `ComputeNormals` itself does NOT respect `TopAbs_REVERSED` (empirically
     * verified against OCCT 7.9.2 -- a REVERSED and a FORWARD face of the same box produce
     * IDENTICAL raw normals), so a REVERSED face's normals are negated natively, the same way its
     * triangle winding already is.
     *
     * @return a `DoubleArray` laid out as: `result[0]` = triangle count `N` (exact, as a
     *   `Double`); `result[1 .. 9N]` = positions, 9 doubles per triangle (unchanged content and
     *   order from before this header element existed); `result[9N+1 .. 18N]` = per-vertex
     *   normals, 9 doubles per triangle, present ONLY if the shape's normals were fully computed.
     *   `result.size == 1` means zero triangles (still a valid, non-exceptional result). This
     *   header element exists because, without it, `9*N` doubles (no normals) and `18*N` doubles
     *   (normals) collide for any even `N` -- see [dev.kstep.geometry.OcctShape]'s
     *   `decodeTriangles` for the decoder and docs/adr/ADR-0018-smooth-vertex-normals.adoc's
     *   Stolperfallen for the ambiguity this closes.
     * @throws IllegalArgumentException if the shape would triangulate to more than
     *   [dev.kstep.geometry.OcctKernel.MAX_TRIANGLES] triangles.
     * @throws IllegalStateException if `handle` is unknown, or if `BRepMesh_IncrementalMesh`
     *   did not fully triangulate the shape (its own `IsDone()` is `false`, or at least one face
     *   ends up with no triangulation) -- checked explicitly so a partially-meshed shape fails
     *   loudly instead of silently returning an incomplete triangle soup. Both cases are wrapped
     *   by [dev.kstep.geometry.OcctShape.triangulate] into [dev.kstep.geometry.OcctGeometryException].
     */
    external fun nativeShapeTriangles(handle: Long): DoubleArray

    /**
     * Like [nativeShapeTriangles] (same return layout, same exceptions) but with a caller-chosen
     * chordal deflection in millimetres (Welle AB, ADR-0049). The effective deflection is clamped
     * natively to `[max(diagonal * 0.0005, 1e-5), 1e3]`, so a caller can never request a finer mesh
     * than the part's bounding-box diagonal / 2000; the angular deflection stays 0.5 rad and the
     * [dev.kstep.geometry.OcctKernel.MAX_TRIANGLES] guard still applies.
     *
     * @throws IllegalArgumentException if [toleranceMm] is not finite and > 0.
     */
    external fun nativeShapeTrianglesWithTolerance(
        handle: Long,
        toleranceMm: Double,
    ): DoubleArray

    /**
     * Like [nativeShapeTrianglesWithTolerance] but additionally reports how many triangles each face contributed, taken
     * from the SAME meshing run (Welle G11, docs/adr/ADR-0119-face-colours-in-the-preview.adoc). Face `i` is the `i`-th
     * entry of `TopExp::MapShapes(FACE)`, i.e. `OcctShape.faces[i].index`; its triangles are contiguous, in face order.
     *
     * Return layout (own header, NOT the layout of [nativeShapeTriangles]):
     * `[N, F, 9N positions, (9N normals), F counts]` where `N` = triangle count, `F` = face count. Total length is
     * `2 + 9N + F` without or `2 + 18N + F` with normals; the sum of the `F` counts equals `N`.
     *
     * @param toleranceMm `0.0` = automatic deflection; otherwise finite and > 0 (clamped natively like
     *   [nativeShapeTrianglesWithTolerance]).
     * @throws IllegalArgumentException if [toleranceMm] is negative, NaN or infinite, or the triangle guard trips.
     */
    external fun nativeShapeTrianglesWithFaceCounts(
        handle: Long,
        toleranceMm: Double,
    ): DoubleArray

    /**
     * Like [nativeShapeTriangles] / [nativeShapeTrianglesWithTolerance] (same return layout and exceptions) but meshed
     * with the finer fixed angular deflection of the 2D preview (0.2 rad instead of 0.5, ADR-0165). Same mutex region,
     * same triangulation clean-up guard and same triangle-count guard; the shape keeps no triangulation afterwards, so
     * a later export mesh is unaffected. There is no caller-controlled angular parameter.
     *
     * @param toleranceMm `0.0` = automatic chordal deflection; otherwise finite and > 0 (clamped natively).
     * @throws IllegalArgumentException if [toleranceMm] is negative, NaN or infinite, or the triangle guard trips.
     */
    external fun nativeShapeTrianglesPreview(
        handle: Long,
        toleranceMm: Double,
    ): DoubleArray

    /**
     * The face-count variant of [nativeShapeTrianglesPreview]: same layout as [nativeShapeTrianglesWithFaceCounts]
     * (`[N, F, 9N positions, (9N normals), F counts]`).
     */
    external fun nativeShapeTrianglesPreviewWithFaceCounts(
        handle: Long,
        toleranceMm: Double,
    ): DoubleArray

    // ---------------------------------------------------------------------------------------
    // Welle K: STEP import via XCAF (docs/adr/ADR-0030-read-geometry.adoc)
    // ---------------------------------------------------------------------------------------

    /**
     * Reads a STEP file (as BYTES -- OCCT never opens a path itself) into an XCAF document and
     * returns a session handle describing its product structure. Release with [nativeReleaseImport].
     *
     * @param limits `[maxEntities, maxNodes, maxComponents, maxParts, maxFacesTotal, maxNameChars]`,
     *   all positive; hand-synchronized with [dev.kstep.geometry.StepImportLimits].
     * @throws NullPointerException if an argument is null.
     * @throws IllegalArgumentException if `limits` is malformed, the bytes are not a readable STEP
     *   file, or a limit is exceeded (message starts with `limit:`).
     * @throws IllegalStateException if OCCT's transfer into the document fails.
     */
    external fun nativeReadStepXcaf(
        content: ByteArray,
        limits: IntArray,
    ): Long

    /** 6 ints per node: kind (0 part, 1 assembly, 2 component), parent, referred, freeRoot, rigid, shapeSlot. */
    external fun nativeImportNodeInts(session: Long): IntArray

    /** 12 doubles per node: row-major 3x4 local matrix (identity for non-components). */
    external fun nativeImportNodeMatrices(session: Long): DoubleArray

    external fun nativeImportNodeName(
        session: Long,
        index: Int,
    ): String

    /** `[entityCount, unknownEntityCount, freeRootCount, nodeCount]`. */
    external fun nativeImportStats(session: Long): IntArray

    /** Distinct unknown entity type names, `\n`-joined, ASCII `[A-Z0-9_]` only. */
    external fun nativeImportUnknownTypes(session: Long): String

    /**
     * 7 doubles per record: node, target (0 part, 1 solid, 2 face, 3 edge), sub-index (0-based), r, g, b in sRGB 0..1,
     * alpha (opacity, 1.0 = opaque; ADR-0042).
     */
    external fun nativeImportColors(session: Long): DoubleArray

    /** 4 ints per record: node, target (0 part, 1 solid, 2 face), sub-index (0-based), index into the layer names. */
    external fun nativeImportLayerRefs(session: Long): IntArray

    /** Distinct layer names, `\n`-joined (names never contain control characters). */
    external fun nativeImportLayerNames(session: Long): String

    /** `[unattached, instanceIgnored, truncated]` style counters. */
    external fun nativeImportStyleStats(session: Long): IntArray

    /** `[state (0 declared, 1 missing, 2 mixed), factorToMm (NaN if missing)]`. */
    external fun nativeImportUnitInfo(session: Long): DoubleArray

    /** Distinct length-unit names of the file, `\n`-joined, printable ASCII only. */
    external fun nativeImportUnitNames(session: Long): String

    /** Registers a COPY of the part's shape as a normal shape handle (caller releases it). */
    external fun nativeImportPartShape(
        session: Long,
        nodeIndex: Int,
    ): Long

    external fun nativeReleaseImport(session: Long)

    /** Number of live import sessions; diagnostic, used by the leak-probe test. */
    external fun nativeImportSessionCount(): Int

    /** `[minX, minY, minZ, maxX, maxY, maxZ]`, or an empty array if the shape has no extent. */
    external fun nativeShapeBoundingBox(handle: Long): DoubleArray

    /** Like [nativeShapeBoundingBox], but enlarged by the shape tolerances: never too small (ADR-0216). */
    external fun nativeShapeOuterBox(handle: Long): DoubleArray

    /** `[state, volume, distance, reason]` of two bodies (ADR-0216), see `dev.kstep.geometry.decodeBodyRelation`. */
    external fun nativeBodyRelation(
        left: Long,
        right: Long,
        maxFaces: Int,
        maxSolidPairs: Int,
        contactTolerance: Double,
    ): DoubleArray

    // ---------------------------------------------------------------------------------------
    // Welle L: edge/face queries, edge-history-tracking variants, sketch regions
    // (docs/adr/ADR-0031-sketch-dsl-and-edge-selection.adoc)
    // ---------------------------------------------------------------------------------------

    /**
     * One record of `EDGE_RECORD = 20` doubles per edge, in `TopExp::MapShapes(TopAbs_EDGE)` order:
     * `kind` (0 line, 1 circle, 2 other), `length`, start xyz, end xyz, midpoint xyz, direction xyz
     * (line: unit direction; circle: axis), circle centre xyz, radius, `seam`, `degenerated`.
     * Throws `IllegalArgumentException` above 20 000 edges / 10 000 faces.
     */
    external fun nativeShapeEdgeInfo(handle: Long): DoubleArray

    /**
     * One record of `FACE_RECORD = 12` doubles per face (`MapShapes(TopAbs_FACE)` order): `kind`
     * (0 plane, 1 cylinder, 2 other), area, centroid xyz, normal xyz (plane: outward; cylinder:
     * axis), axis origin xyz, radius.
     */
    external fun nativeShapeFaceInfo(handle: Long): DoubleArray

    /** CSR face-to-edge adjacency: `[faceCount, offsets (faceCount + 1)..., edge indices...]`. */
    external fun nativeShapeFaceEdges(handle: Long): IntArray

    /**
     * Same as [nativeFilletEdges]; additionally stores the encoded edge history (see
     * `dev.kstep.geometry.decodeEdgeHistory`) in `outHistory[0]`.
     */
    external fun nativeFilletEdgesTracked(
        handle: Long,
        edgeIndices: IntArray,
        radius: Double,
        outHistory: Array<IntArray?>,
    ): Long

    /** Same as [nativeChamferEdges] plus the encoded edge history in `outHistory[0]`. */
    external fun nativeChamferEdgesTracked(
        handle: Long,
        edgeIndices: IntArray,
        distance: Double,
        outHistory: Array<IntArray?>,
    ): Long

    /** Same as [nativeBooleanOp] plus the encoded edge history (two operands) in `outHistory[0]`. */
    external fun nativeBooleanOpTracked(
        op: Int,
        left: Long,
        right: Long,
        outHistory: Array<IntArray?>,
    ): Long

    /**
     * Same as [nativeFilletEdgesTracked]; additionally stores the derived generation map (ADR-0034) in `outMap[0]`:
     * for every `(slot, kind, index)` triple of [queries] (slot 0 = the filleted shape, kind 0 = edge / 1 = face), the
     * edges and faces of the result that `Generated()` reports, `[queryCount, (nEdges, idx..., nFaces, idx...)*]`.
     * History and map come from the same maker.
     */
    external fun nativeFilletEdgesNamed(
        handle: Long,
        edgeIndices: IntArray,
        radius: Double,
        queries: IntArray,
        outHistory: Array<IntArray?>,
        outMap: Array<IntArray?>,
    ): Long

    /** Same as [nativeFilletEdgesNamed] for a chamfer. */
    external fun nativeChamferEdgesNamed(
        handle: Long,
        edgeIndices: IntArray,
        distance: Double,
        queries: IntArray,
        outHistory: Array<IntArray?>,
        outMap: Array<IntArray?>,
    ): Long

    /** Same as [nativeBooleanOpTracked] plus the derived generation map; slot 0 = left, slot 1 = right. */
    external fun nativeBooleanOpNamed(
        op: Int,
        left: Long,
        right: Long,
        queries: IntArray,
        outHistory: Array<IntArray?>,
        outMap: Array<IntArray?>,
    ): Long

    /**
     * Returns a COPY of the shape reflected in the plane through `(px, py, pz)` with normal `(nx, ny, nz)`
     * (Welle P, ADR-0036). A shape operation, never a placement: [nativeTransformShape] still rejects reflections.
     *
     * @throws IllegalArgumentException if a value is not finite, the origin is beyond
     *   [dev.kstep.geometry.OcctKernel.MAX_ABS_COORDINATE], the normal is (near) zero, the shape has more than
     *   [dev.kstep.geometry.OcctKernel.MAX_SHAPE_OPERATION_INPUT_FACES] faces or the result leaves the coordinate bound.
     * @throws IllegalStateException if `handle` is unknown, the shape holds no solid or the result is invalid.
     */
    external fun nativeMirrorShape(
        handle: Long,
        px: Double,
        py: Double,
        pz: Double,
        nx: Double,
        ny: Double,
        nz: Double,
    ): Long

    /** Same as [nativeMirrorShape] plus the encoded edge history in `outHistory[0]`. */
    external fun nativeMirrorShapeTracked(
        handle: Long,
        px: Double,
        py: Double,
        pz: Double,
        nx: Double,
        ny: Double,
        nz: Double,
        outHistory: Array<IntArray?>,
    ): Long

    /**
     * Returns a COPY of the shape uniformly scaled by `factor` about `(ax, ay, az)` (Welle P, ADR-0036).
     *
     * @throws IllegalArgumentException if `factor` is not finite or outside
     *   `[MIN_SCALE_FACTOR, MAX_SCALE_FACTOR]`, the centre is invalid, or the result leaves the coordinate bound.
     * @throws IllegalStateException if `handle` is unknown, the shape holds no solid or the result is invalid.
     */
    external fun nativeScaleShape(
        handle: Long,
        ax: Double,
        ay: Double,
        az: Double,
        factor: Double,
    ): Long

    /** Same as [nativeScaleShape] plus the encoded edge history in `outHistory[0]`. */
    external fun nativeScaleShapeTracked(
        handle: Long,
        ax: Double,
        ay: Double,
        az: Double,
        factor: Double,
        outHistory: Array<IntArray?>,
    ): Long

    /** Same as [nativeTransformShape] plus the encoded edge history in `outHistory[0]`. */
    external fun nativeTransformShapeTracked(
        handle: Long,
        matrix: DoubleArray,
        outHistory: Array<IntArray?>,
    ): Long

    /**
     * Extrudes a planar region (outer loop + holes) along +Z. `loopSizes[l]` is the segment count
     * of loop `l` (loop 0 is the outer contour); `segKinds[s]` is 0 line, 1 arc, 2 circle;
     * `segData` holds 6 doubles per segment (line `x1 y1 x2 y2`, arc `x1 y1 xm ym x2 y2`, circle
     * `cx cy r`).
     */
    external fun nativeExtrudeRegion(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        height: Double,
    ): Long

    /** Revolves a planar region about the X (0) or Y (1) axis; same region encoding as [nativeExtrudeRegion]. */
    external fun nativeRevolveRegion(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        angleDegrees: Double,
        axis: Int,
    ): Long

    /**
     * Combines 1..32 registered single-solid shapes into one compound of independent copies; touching or
     * overlapping parts are rejected with `IllegalArgumentException` (ADR-0032).
     */
    external fun nativeMakeCompound(handles: LongArray): Long

    /**
     * [nativeMakeCompound] (one shared native implementation) that also publishes into `outMap[0]`
     * `[partCount, (edgeCount, compoundEdgeIndex...)*]`: where each part edge ended up in the compound, read from
     * the Copy history (ADR-0110).
     */
    external fun nativeMakeCompoundMapped(
        handles: LongArray,
        outMap: Array<IntArray?>,
    ): Long

    /** Face counts per `GeomAbs_SurfaceType` ordinal 0..10 (Plane .. OtherSurface), ADR-0038. */
    external fun nativeShapeSurfaceTypeCounts(handle: Long): IntArray

    /**
     * The axis of every analytic surface of revolution (cylinder, cone, sphere, torus), at most 256 faces, 12 doubles
     * each: `[type, px, py, pz, dx, dy, dz, rMin, rMax, uSpan, axMin, axMax]`, ADR-0180.
     */
    external fun nativeShapeRevolutionAxes(handle: Long): DoubleArray

    /** `[volume, faceCount]` for every solid of the shape (at most 1024 solids), ADR-0032. */
    external fun nativeSolidSummaries(handle: Long): DoubleArray

    /**
     * Same as [nativeExtrudeProfile] (one shared construction path, so the edge indices are identical) and
     * additionally stores the encoded generation map in `outMap[0]`; see `dev.kstep.geometry.decodeGenerationMap`.
     * `vertexXy` holds x,y pairs, `segQuery` six values per segment (start, end, midpoint or NaN NaN).
     */
    external fun nativeExtrudeProfileNamed(
        profileXy: DoubleArray,
        height: Double,
        vertexXy: DoubleArray,
        segQuery: DoubleArray,
        outMap: Array<IntArray?>,
    ): Long

    /** Same as [nativeRevolveProfile] plus the encoded generation map in `outMap[0]`. */
    external fun nativeRevolveProfileNamed(
        profileXy: DoubleArray,
        angleDegrees: Double,
        axis: Int,
        vertexXy: DoubleArray,
        segQuery: DoubleArray,
        outMap: Array<IntArray?>,
    ): Long

    /** Same as [nativeExtrudeRegion] plus the encoded generation map in `outMap[0]`. */
    external fun nativeExtrudeRegionNamed(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        height: Double,
        vertexXy: DoubleArray,
        segQuery: DoubleArray,
        outMap: Array<IntArray?>,
    ): Long

    /** Same as [nativeRevolveRegion] plus the encoded generation map in `outMap[0]`. */
    external fun nativeRevolveRegionNamed(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        angleDegrees: Double,
        axis: Int,
        vertexXy: DoubleArray,
        segQuery: DoubleArray,
        outMap: Array<IntArray?>,
    ): Long

    // ---------------------------------------------------------------------------------------
    // Welle Q (ADR-0037): vertex / distance queries and the shell operation
    // ---------------------------------------------------------------------------------------

    /** One record of 3 doubles (x, y, z) per vertex, in `TopExp::MapShapes(TopAbs_VERTEX)` order. */
    external fun nativeShapeVertexInfo(handle: Long): DoubleArray

    /**
     * CSR vertex-to-edge adjacency: `[vertexCount, offsets (vertexCount + 1)..., edge indices...]`, edge indices into
     * the `MapShapes(TopAbs_EDGE)` order; vertex `i` is the `i`-th vertex of [nativeShapeVertexInfo].
     */
    external fun nativeShapeVertexEdges(handle: Long): IntArray

    /**
     * The geometric distance (`BRepExtrema_DistShapeShape`) from the point `(x, y, z)` to every edge (`kind` 1) or
     * every face (`kind` 2) of the shape, in index order. Seam and degenerated edges are measured like any other.
     *
     * @throws IllegalArgumentException for a bad `kind`, a non-finite point or one beyond
     *   [dev.kstep.geometry.OcctKernel.MAX_ABS_COORDINATE], or more than
     *   [dev.kstep.geometry.OcctKernel.MAX_NEAREST_CANDIDATES] sub-shapes.
     * @throws IllegalStateException if `handle` is unknown or OCCT could not measure one of the sub-shapes.
     */
    external fun nativeShapeDistances(
        handle: Long,
        kind: Int,
        x: Double,
        y: Double,
        z: Double,
    ): DoubleArray

    /**
     * Hollows a single solid (`BRepOffsetAPI_MakeThickSolid`): the faces `openFaces` (0-based, `MapShapes(FACE)`
     * order) are removed and the wall grows `thickness` (> 0) inward (`direction` 0) or outward (`direction` 1).
     *
     * @throws IllegalArgumentException for invalid arguments, or a shape beyond
     *   [dev.kstep.geometry.OcctKernel.MAX_SHELL_INPUT_FACES], or a thickness of half the smallest extent or more.
     * @throws IllegalStateException if `handle` is unknown, OCCT fails, or the result is invalid or does not match
     *   the requested direction.
     */
    external fun nativeShellShape(
        handle: Long,
        openFaces: IntArray,
        thickness: Double,
        direction: Int,
    ): Long

    /** Same as [nativeShellShape] plus the encoded edge history in `outHistory[0]`. */
    external fun nativeShellShapeTracked(
        handle: Long,
        openFaces: IntArray,
        thickness: Double,
        direction: Int,
        outHistory: Array<IntArray?>,
    ): Long

    /**
     * Same as [nativeShellShapeTracked] plus the derived generation map in `outMap[0]` for the
     * `(slot, kind, index)` triples `queries` (slot always 0; kind 0 = edge, 1 = face; ADR-0041), read from the same
     * maker. Layout as the other `*Named` entry points: `[queryCount, (edgeCount, edgeIdx..., faceCount, faceIdx...)*]`.
     *
     * @throws IllegalArgumentException additionally for malformed queries or one that lies outside the shape.
     */
    external fun nativeShellShapeNamed(
        handle: Long,
        openFaces: IntArray,
        thickness: Double,
        direction: Int,
        queries: IntArray,
        outHistory: Array<IntArray?>,
        outMap: Array<IntArray?>,
    ): Long

    // ---------------------------------------------------------------------------------------
    // Welle Q2 (ADR-0040): pocket / hole from a face, draft, thicken
    // ---------------------------------------------------------------------------------------

    /**
     * Cuts a pocket into the PLANAR face `faceIndex` (0-based, `MapShapes(FACE)` order). The profile is a polygon
     * `profileUv` (u0, v0, u1, v1, ...) or, when `profileUv` is empty, the circle `circleDiameter` at (`circleU`,
     * `circleV`), in the local frame of the face (ADR-0040). `mode` bit 0 = through (else blind,
     * `depth` > 0), bit 1 = open pocket over the face boundary (ADR-0111).
     *
     * @throws IllegalArgumentException for invalid arguments, a face that is not planar, a profile that does not lie
     *   completely inside the face, a blind depth not less than the extent of the body, or a shape beyond
     *   [dev.kstep.geometry.OcctKernel.MAX_POCKET_INPUT_FACES].
     * @throws IllegalStateException if `handle` is unknown, OCCT fails or the result is not a single valid solid.
     */
    external fun nativePocketShape(
        handle: Long,
        faceIndex: Int,
        profileUv: DoubleArray,
        circleDiameter: Double,
        circleU: Double,
        circleV: Double,
        depth: Double,
        mode: Int,
    ): Long

    /** Same as [nativePocketShape] plus the encoded edge history in `outHistory[0]`. */
    external fun nativePocketShapeTracked(
        handle: Long,
        faceIndex: Int,
        profileUv: DoubleArray,
        circleDiameter: Double,
        circleU: Double,
        circleV: Double,
        depth: Double,
        mode: Int,
        outHistory: Array<IntArray?>,
    ): Long

    /**
     * [nativePocketShapeTracked] plus the profile provenance of ADR-0109 in `outMap[0]` (layout of the derived
     * generation maps). `queries` are `(0, kind, index)` triples, kind 0 = corner (profile point `index`), 1 = wall
     * and 2 = floor (profile edge `index`; floor only for a blind pocket).
     */
    external fun nativePocketShapeNamed(
        handle: Long,
        faceIndex: Int,
        profileUv: DoubleArray,
        circleDiameter: Double,
        circleU: Double,
        circleV: Double,
        depth: Double,
        mode: Int,
        queries: IntArray,
        outHistory: Array<IntArray?>,
        outMap: Array<IntArray?>,
    ): Long

    /**
     * The pocket frame of face `faceIndex` (ADR-0135), from the same native function the pocket cut uses: returns the
     * surface kind (0 plane, 1 cylinder, 2 cone, 3 sphere) and fills `out` (length 20) with origin(3), normal(3), u(3),
     * v(3), axis point(3), axis direction(3), radius, semi-angle. For a plane the origin is the face centroid (ADR-0040);
     * for a convex cylindrical, conical or spherical face it is the point at the middle of the face's UV bounds.
     *
     * @throws IllegalArgumentException for a bad index or output array, or a face kind the pocket does not support
     *   (concave, toroidal, free-form).
     * @throws IllegalStateException if `handle` is unknown or OCCT fails.
     */
    external fun nativePocketFrame(
        handle: Long,
        faceIndex: Int,
        out: DoubleArray,
    ): Int

    /** [nativeDraftShape] plus the one-to-one edge history of ADR-0109 in `outHistory[0]`. */
    external fun nativeDraftShapeTracked(
        handle: Long,
        faces: IntArray,
        angleDegrees: Double,
        ox: Double,
        oy: Double,
        oz: Double,
        nx: Double,
        ny: Double,
        nz: Double,
        outHistory: Array<IntArray?>,
    ): Long

    /** [nativeThickenShape] plus the one-to-one edge history of ADR-0109 in `outHistory[0]`. */
    external fun nativeThickenShapeTracked(
        handle: Long,
        faces: IntArray,
        distance: Double,
        outHistory: Array<IntArray?>,
    ): Long

    /**
     * Drafts the planar faces (and cylindrical faces parallel to the pull direction, ADR-0112) `faces` by `angleDegrees` (`BRepOffsetAPI_DraftAngle`) about the neutral plane through
     * (`ox`, `oy`, `oz`) perpendicular to the pull direction (`nx`, `ny`, `nz`). A positive angle narrows the
     * material along the pull direction. For the edge history see [nativeDraftShapeTracked].
     */
    external fun nativeDraftShape(
        handle: Long,
        faces: IntArray,
        angleDegrees: Double,
        ox: Double,
        oy: Double,
        oz: Double,
        nx: Double,
        ny: Double,
        nz: Double,
    ): Long

    /**
     * Pushes the planar faces `faces` outward by `distance` > 0 and extends their neighbours
     * (`BRepOffset_MakeOffset::SetOffsetOnFace`). For the edge history see [nativeThickenShapeTracked].
     */
    external fun nativeThickenShape(
        handle: Long,
        faces: IntArray,
        distance: Double,
    ): Long

    /**
     * Pushes the planar faces `faces` inward by `depth` > 0 (ADR-0112), the counterpart of [nativeThickenShape].
     */
    external fun nativeRecessShape(
        handle: Long,
        faces: IntArray,
        depth: Double,
    ): Long

    /** [nativeRecessShape] plus the one-to-one edge history of ADR-0109 in `outHistory[0]`. */
    external fun nativeRecessShapeTracked(
        handle: Long,
        faces: IntArray,
        depth: Double,
        outHistory: Array<IntArray?>,
    ): Long

    /**
     * Sweeps a planar region (encoding as [nativeExtrudeRegion]) along a path (ADR-0108): `pathStart` is x y z,
     * `pathKinds` is 0 (line) or 1 (arc), `pathData` has mid xyz and end xyz per segment.
     */
    external fun nativeSweepRegion(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        pathStart: DoubleArray,
        pathKinds: IntArray,
        pathData: DoubleArray,
    ): Long

    /**
     * Same as [nativeSweepRegion] plus the generation map in `outMap[0]` (ADR-0129): `vertexXy` holds x,y pairs (SIDE
     * images, the chain of edges swept from the profile vertex) and `segQuery` sx,sy,ex,ey,mx,my sextuples (START / END
     * images, the copies of the profile edge in the first / last cap).
     */
    external fun nativeSweepRegionNamed(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        pathStart: DoubleArray,
        pathKinds: IntArray,
        pathData: DoubleArray,
        vertexXy: DoubleArray,
        segQuery: DoubleArray,
        outMap: Array<IntArray?>,
    ): Long

    /** Lofts through one loop per section (`loopSizes[i]` segments at height `zs[i]`) (ADR-0108). */
    external fun nativeLoft(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        zs: DoubleArray,
        ruled: Boolean,
    ): Long

    /**
     * Same as [nativeLoft] plus the generation map in `outMap[0]` (ADR-0129): `vertexQuery` holds section,x,y triples
     * (SIDE images) and `segQuery` section,sx,sy,ex,ey,mx,my septuples (START for section 0, END for the last
     * section).
     */
    external fun nativeLoftNamed(
        loopSizes: IntArray,
        segKinds: IntArray,
        segData: DoubleArray,
        zs: DoubleArray,
        ruled: Boolean,
        vertexQuery: DoubleArray,
        segQuery: DoubleArray,
        outMap: Array<IntArray?>,
    ): Long

    /**
     * Exact hidden-line removal (HLRBRep_Algo) for 1..4 views of one or more shapes, ADR-0166.
     *
     * [viewAxes] holds 6 doubles per view: the unit normal (towards the viewer) and the unit x axis, orthogonal.
     * Return layout: `[viewCount, per view: polylineCount, per polyline: kind (0 visible / 1 hidden), pointCount,
     * x0, y0, ...]` in projector coordinates (view x/y, mm).
     *
     * @param chordToleranceMm sampling chord for curved edges, clamped natively to `[0.001, 1.0]`.
     * @param maxInputFaces / [maxPoints] caller caps; the native constants are the upper bound.
     * @throws IllegalArgumentException if the face cap or point cap is exceeded or an argument is invalid.
     * @throws IllegalStateException for an unknown handle or an OCCT failure.
     */
    external fun nativeHiddenLineViews(
        handles: LongArray,
        viewAxes: DoubleArray,
        chordToleranceMm: Double,
        maxInputFaces: Int,
        maxPoints: Int,
    ): DoubleArray

    /**
     * Full-section cut for 2D drawings (ADR-0176). [planeAxes] holds 9 doubles: a point on the plane, the unit normal
     * that points into the removed half and the unit x axis of the view (orthogonal to the normal). Returns the handle
     * of the kept shape, or 0 if everything lies on the removed side. `outLoops[0]` receives
     * `[faceCount, per face: loopCount, per loop: pointCount, x0, y0, ...]` (`[0]` if the plane does not cut).
     *
     * @throws IllegalArgumentException if a cap is exceeded or an argument is invalid.
     * @throws IllegalStateException for an unknown handle or an OCCT failure.
     */
    external fun nativeSectionCut(
        shape: Long,
        planeAxes: DoubleArray,
        chordToleranceMm: Double,
        maxInputFaces: Int,
        maxLoopPoints: Int,
        outLoops: Array<DoubleArray?>,
    ): Long

    /** Number of shapes currently registered in the native handle registry (test-only handle hygiene). */
    external fun nativeLiveShapeCount(): Int
}
