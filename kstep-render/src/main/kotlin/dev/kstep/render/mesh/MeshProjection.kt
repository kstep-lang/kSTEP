package dev.kstep.render.mesh

import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.TriangleMesh
import kotlin.math.max
import kotlin.math.min

/** The box of the drawn (front-facing) triangles in the screen plane, at scale 1 and before centring (ADR-0228). */
class ScreenBox(
    val minX: Double,
    val minY: Double,
    val maxX: Double,
    val maxY: Double,
) {
    /** The smallest box that holds this one and [other]. */
    fun union(other: ScreenBox): ScreenBox =
        ScreenBox(min(minX, other.minX), min(minY, other.minY), max(maxX, other.maxX), max(maxY, other.maxY))
}

/**
 * Pure data transformation `TriangleMesh -> List<ProjectedTriangle>`. Knows nothing about
 * Compose (see this file's package -- `dev.kstep.render.mesh` -- and
 * `MeshPackageComposeBoundaryTest`'s automated import check) -- which is exactly why it is
 * testable without a window, and why both the Compose canvas AND the headless AWT
 * rasterizer/SVG writer consume the SAME list from THIS function, instead of several similar
 * paths.
 *
 * [project] is a pure, stateless function -- no object-level mutable state -- so it is safe to
 * call concurrently (e.g. from a Compose recomposition on one thread while a render call runs on
 * another).
 *
 * Moved from `kstep-viewer` into this module in kSTEP's headless-preview-rendering wave (see
 * docs/adr/ADR-0011-headless-preview-rendering.adoc) -- `kstep-viewer` now depends on
 * `kstep-render` instead of owning this package itself, so `kstep-cli`'s `render` command can
 * reuse the identical projection math without pulling Compose Desktop onto its classpath.
 *
 * Renamed from `IsometricProjection` in kSTEP's viewer-camera-interaction wave (see
 * docs/adr/ADR-0012-viewer-camera-interaction.adoc) once the camera pose stopped being a single
 * fixed isometric direction -- "isometric" is now just [Camera.ISOMETRIC]'s default pose, not
 * this object's only pose.
 */
object MeshProjection {
    /**
     * Fixed home view direction (from the viewer, into the scene), `normalize(-1, -1, -1)`.
     *
     * `private`, not `internal` like the pre-wave `VIEW_DIRECTION` this replaces: nothing outside
     * this object needs the raw home direction any more -- [Camera.ISOMETRIC] is the public way
     * to name this pose now, and [basisFor] is the only caller that ever reads this `val`. Kept
     * as its own named constant (rather than inlined into [RIGHT_HOME]/[TRUE_UP_HOME]'s
     * initializers) so [basisFor]'s ISOMETRIC fast path can return it directly.
     */
    private val VIEW_DIRECTION_HOME: Vec3 = Vec3(-1.0, -1.0, -1.0).normalized()

    /**
     * Fixed key-light direction (from the light, into the scene) -- DELIBERATELY NOT
     * [VIEW_DIRECTION_HOME]. Verified by actually rendering a box and looking at the PNG (see
     * `docs/adr/ADR-0010-occt-triangulation-and-viewer.adoc`'s Stolperfallen): a light shining
     * exactly along the camera's own view direction makes every visible face of an
     * axis-aligned solid IDENTICALLY shaded -- the three visible faces' normals `(1,0,0)`,
     * `(0,1,0)`, `(0,0,1)` are each exactly `1/sqrt(3)` from `-VIEW_DIRECTION_HOME`, so a box
     * rendered that way is a flat, uniform-gray hexagon with no visible face separation at all
     * (the PNG this bug produced is preserved in this wave's implementation notes). Offsetting
     * the light from the camera -- a standard technique in isometric CAD/game rendering -- gives
     * the three faces genuinely different shades instead.
     *
     * As of the viewer-camera-interaction wave (see docs/adr/ADR-0012-viewer-camera-interaction.adoc)
     * this direction is fixed relative to the HOME camera basis, not to world space: [basisFor]
     * decomposes it into [LIGHT_RIGHT_COMPONENT]/[LIGHT_UP_COMPONENT]/[LIGHT_VIEW_COMPONENT] once,
     * below, and recombines those against each call's actual screen basis -- so the key light
     * orbits together with the camera instead of staying fixed in world space and going edge-on
     * (and the shaded faces flat again) once the camera has orbited far enough from home.
     */
    private val LIGHT_DIRECTION_HOME: Vec3 = Vec3(-0.2, -0.4, -1.0).normalized()

    /**
     * Fixed fill-light direction (from the light, into the scene), added on top of [AMBIENT] and
     * the key light in kSTEP's multi-shape-composition-and-fill-light wave (see
     * `docs/adr/ADR-0013-multi-shape-composition-and-fill-light.adoc`) -- a second, dimmer light
     * that softens the shadow side a key-only render leaves at exactly [AMBIENT], without
     * touching [AMBIENT] or [KEY_WEIGHT] themselves.
     *
     * DELIBERATELY NOT the antiparallel of [LIGHT_DIRECTION_HOME] (i.e. not
     * `Vec3(0.2, 0.4, 1.0)`): an antiparallel fill would shine exactly opposite the key light, so
     * for a symmetric solid the two faces on either side of the key light would end up
     * identically lit again -- the same flattening failure mode `LIGHT_DIRECTION_HOME`'s own KDoc
     * already documents for a light aligned with the view direction, just relocated to the
     * fill/key pair instead of the key/view pair. Decomposed into the home camera basis and
     * recombined against the actual camera basis exactly like [LIGHT_DIRECTION_HOME] -- see
     * [FILL_RIGHT_COMPONENT]/[FILL_UP_COMPONENT]/[FILL_VIEW_COMPONENT] and [basisFor].
     */
    private val FILL_DIRECTION_HOME: Vec3 = Vec3(-0.8, -0.45, 0.35).normalized()

    /** World-space "up" for the screen basis. Not a camera degree of freedom -- every [Camera]
     *  pose in this wave orbits around this fixed axis; see [Camera]'s own KDoc. */
    private val UP: Vec3 = Vec3(0.0, 0.0, 1.0)

    const val MARGIN_FRACTION: Double = 0.05
    const val AMBIENT: Double = 0.25

    /** Key-light weight -- was inlined as `(1.0 - AMBIENT)` before kSTEP's
     *  multi-shape-composition-and-fill-light wave; named explicitly now that a second,
     *  [FILL_WEIGHT] term exists alongside it in [projectInternal]'s shading formula. */
    private const val KEY_WEIGHT: Double = 0.75

    /** Fill-light weight -- deliberately small relative to [KEY_WEIGHT], so the fill light softens
     *  the shadow side without washing out the key light's own face-to-face contrast. See
     *  `docs/adr/ADR-0013-multi-shape-composition-and-fill-light.adoc` for the measured effect on
     *  the darkest visible face (bumps it from exactly [AMBIENT] to comfortably above it). */
    private const val FILL_WEIGHT: Double = 0.18

    private const val DEGENERATE_LENGTH: Double = 1e-12

    // The home screen basis, computed once at class-init time -- this is BOTH (a) the exact
    // basis the ISOMETRIC fast path in basisFor() returns, bit-identical to what this codebase
    // computed before this wave, and (b) the fixed reference frame LIGHT_DIRECTION_HOME is
    // decomposed into below, so a non-ISOMETRIC call's recombined light is expressed relative to
    // this same frame regardless of which camera the caller actually asked for.
    private val RIGHT_HOME: Vec3 =
        (UP cross VIEW_DIRECTION_HOME).normalized().let { if (it == Vec3.ZERO) Vec3(1.0, 0.0, 0.0) else it }
    private val TRUE_UP_HOME: Vec3 =
        (VIEW_DIRECTION_HOME cross RIGHT_HOME).normalized().let { if (it == Vec3.ZERO) Vec3(0.0, 1.0, 0.0) else it }

    // LIGHT_DIRECTION_HOME expressed in the (RIGHT_HOME, TRUE_UP_HOME, VIEW_DIRECTION_HOME)
    // orthonormal basis. Recombining these three scalars against a DIFFERENT orthonormal basis in
    // basisFor() rotates the light together with whatever that basis represents.
    private val LIGHT_RIGHT_COMPONENT: Double = LIGHT_DIRECTION_HOME dot RIGHT_HOME
    private val LIGHT_UP_COMPONENT: Double = LIGHT_DIRECTION_HOME dot TRUE_UP_HOME
    private val LIGHT_VIEW_COMPONENT: Double = LIGHT_DIRECTION_HOME dot VIEW_DIRECTION_HOME

    // FILL_DIRECTION_HOME expressed in the same (RIGHT_HOME, TRUE_UP_HOME, VIEW_DIRECTION_HOME)
    // orthonormal basis -- see LIGHT_RIGHT_COMPONENT/LIGHT_UP_COMPONENT/LIGHT_VIEW_COMPONENT above
    // for why this decompose-once/recombine-per-call shape exists at all.
    private val FILL_RIGHT_COMPONENT: Double = FILL_DIRECTION_HOME dot RIGHT_HOME
    private val FILL_UP_COMPONENT: Double = FILL_DIRECTION_HOME dot TRUE_UP_HOME
    private val FILL_VIEW_COMPONENT: Double = FILL_DIRECTION_HOME dot VIEW_DIRECTION_HOME

    private data class RawTriangle(
        val ax: Double,
        val ay: Double,
        val bx: Double,
        val by: Double,
        val cx: Double,
        val cy: Double,
        val shade: Double,
        val depth: Double,
        val color: MeshColor,
        val vertexShades: VertexShades?,
        val sourceIndex: Int,
        val az: Double,
        val bz: Double,
        val cz: Double,
    )

    /** The resolved screen basis + key-light and fill-light directions for one [Camera] pose. */
    private data class ScreenBasis(
        val right: Vec3,
        val trueUp: Vec3,
        val view: Vec3,
        val lightDirection: Vec3,
        val fillDirection: Vec3,
    )

    /**
     * Resolves [camera] into a screen basis + key-light direction.
     *
     * The `camera === Camera.ISOMETRIC` fast path exists ONLY to guarantee bit-for-bit identical
     * output to this codebase's pre-wave behavior for the (extremely common -- every call site
     * before this wave, and the implicit default of both [project] and [fitScale] today) case
     * where no camera argument is given at all. A structurally equal but separately constructed
     * `Camera.of(45.0, 35.264389682754654)` deliberately does NOT take this fast path -- it goes
     * through the general trig + light-recombination path below like any other pose, and lands
     * within `1e-12` of the fast path's result rather than bit-identical to it (see
     * `CameraProjectionTest`).
     */
    private fun basisFor(camera: Camera): ScreenBasis {
        if (camera === Camera.ISOMETRIC) {
            return ScreenBasis(RIGHT_HOME, TRUE_UP_HOME, VIEW_DIRECTION_HOME, LIGHT_DIRECTION_HOME, FILL_DIRECTION_HOME)
        }

        val view = camera.viewDirection()
        // Same UP-cross-view degenerate fallback as the fixed-camera code this replaces -- UP is
        // never parallel to view for any camera in [-89, 89] elevation (Camera.of's own clamp),
        // so this is unreachable in practice, but keeps a future camera-construction change fail
        // safe (a degenerate, still-finite basis) instead of propagating NaNs downstream.
        val right = (UP cross view).normalized().let { if (it == Vec3.ZERO) Vec3(1.0, 0.0, 0.0) else it }
        val trueUp = (view cross right).normalized().let { if (it == Vec3.ZERO) Vec3(0.0, 1.0, 0.0) else it }

        val recombinedLight =
            Vec3(
                right.x * LIGHT_RIGHT_COMPONENT + trueUp.x * LIGHT_UP_COMPONENT + view.x * LIGHT_VIEW_COMPONENT,
                right.y * LIGHT_RIGHT_COMPONENT + trueUp.y * LIGHT_UP_COMPONENT + view.y * LIGHT_VIEW_COMPONENT,
                right.z * LIGHT_RIGHT_COMPONENT + trueUp.z * LIGHT_UP_COMPONENT + view.z * LIGHT_VIEW_COMPONENT,
            ).normalized()
        // The recombination of three orthonormal components is already unit length up to
        // rounding -- normalized() above is a no-op in practice, but the Vec3.ZERO fallback below
        // still protects against a future change to LIGHT_DIRECTION_HOME that made the light
        // exactly antiparallel to itself under some basis (never true today, kept fail-safe).
        val lightDirection = if (recombinedLight == Vec3.ZERO) LIGHT_DIRECTION_HOME else recombinedLight

        // Identical recombination for the fill light, against the same (right, trueUp, view)
        // basis -- see FILL_DIRECTION_HOME's own KDoc for why the fill direction is decomposed
        // and recombined exactly like the key light rather than left fixed in world space.
        val recombinedFill =
            Vec3(
                right.x * FILL_RIGHT_COMPONENT + trueUp.x * FILL_UP_COMPONENT + view.x * FILL_VIEW_COMPONENT,
                right.y * FILL_RIGHT_COMPONENT + trueUp.y * FILL_UP_COMPONENT + view.y * FILL_VIEW_COMPONENT,
                right.z * FILL_RIGHT_COMPONENT + trueUp.z * FILL_UP_COMPONENT + view.z * FILL_VIEW_COMPONENT,
            ).normalized()
        val fillDirection = if (recombinedFill == Vec3.ZERO) FILL_DIRECTION_HOME else recombinedFill

        return ScreenBasis(right, trueUp, view, lightDirection, fillDirection)
    }

    /** Everything [project]/[fitScale] share: the culled, shaded, screen-space triangles for one
     *  call, plus the scale actually used -- either [requestedScale] itself, or (when it is
     *  `null`) the auto-fit scale this call computed from the projected silhouette's bounding
     *  box. [fitScale] is a thin wrapper that discards [ProjectionResult.triangles] and keeps only
     *  [ProjectionResult.scale] -- see [fitScale]'s own KDoc for why that (rather than a second,
     *  bbox-only code path) is this wave's deliberate choice. */
    private data class ProjectionResult(
        val triangles: List<ProjectedTriangle>,
        val scale: Double,
        val frame: ScreenFrame? = null,
    )

    /**
     * The same additive two-light shading formula [projectInternal] uses for [ProjectedTriangle.shade]
     * (`AMBIENT + KEY_WEIGHT * key + FILL_WEIGHT * fill`, clamped to `[0, 1]`), evaluated against
     * ONE vertex normal instead of the triangle's flat face normal -- added in a later wave, see
     * docs/adr/ADR-0018-smooth-vertex-normals.adoc.
     *
     * Defensive, not merely optimistic: a hand-built [dev.kstep.geometry.TriangleMesh] is not
     * required to carry unit-length normals (only [dev.kstep.geometry.OcctShape.triangulate]'s own
     * native output is), so this normalizes on every call, and falls back to [fallback] (the
     * triangle's already-computed flat [ProjectedTriangle.shade]) for a degenerate (near-zero)
     * normal rather than dividing by (near) zero.
     *
     * @param vn the source mesh's [dev.kstep.geometry.TriangleMesh.vertexNormals] array (never
     *   `null` at the call site -- callers only invoke this once they have already checked that).
     * @param offset index of this vertex's `x` component into [vn] (`y`/`z` follow at `+1`/`+2`).
     */
    private fun vertexShadeAt(
        vn: DoubleArray,
        offset: Int,
        negLightDirection: Vec3,
        negFillDirection: Vec3,
        fallback: Double,
    ): Double {
        val nx = vn[offset]
        val ny = vn[offset + 1]
        val nz = vn[offset + 2]
        val length = Math.sqrt(nx * nx + ny * ny + nz * nz)
        if (!length.isFinite() || length <= DEGENERATE_LENGTH) return fallback
        val unit = Vec3(nx / length, ny / length, nz / length)
        return (
            AMBIENT +
                KEY_WEIGHT * max(0.0, unit dot negLightDirection) +
                FILL_WEIGHT * max(0.0, unit dot negFillDirection)
        ).coerceIn(0.0, 1.0)
    }

    /** The box of the front-facing silhouette of [mesh], the same rule as in [projectInternal]; `null` when empty. */
    private fun screenBoxOf(
        mesh: TriangleMesh,
        basis: ScreenBasis,
    ): ScreenBox? {
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        val c = mesh.coordinates
        var i = 0
        while (i < c.size) {
            val v0 = Vec3(c[i], c[i + 1], c[i + 2])
            val v1 = Vec3(c[i + 3], c[i + 4], c[i + 5])
            val v2 = Vec3(c[i + 6], c[i + 7], c[i + 8])
            i += 9
            val normal = (v1 - v0) cross (v2 - v0)
            if (normal.length() <= DEGENERATE_LENGTH || (normal dot basis.view) >= 0.0) continue
            for (v in arrayOf(v0, v1, v2)) {
                val x = v dot basis.right
                val y = -(v dot basis.trueUp)
                minX = min(minX, x)
                maxX = max(maxX, x)
                minY = min(minY, y)
                maxY = max(maxY, y)
            }
        }
        return if (minX <= maxX && minY <= maxY) ScreenBox(minX, minY, maxX, maxY) else null
    }

    private fun ScreenBox.centre(): Pair<Double, Double> = (minX + maxX) / 2.0 to (minY + maxY) / 2.0

    /** The scale that fits a silhouette box of [bboxWidth] x [bboxHeight] into the canvas, with the margin. */
    private fun autoFitScale(
        bboxWidth: Double,
        bboxHeight: Double,
        canvasWidth: Double,
        canvasHeight: Double,
    ): Double {
        val widthFits = bboxWidth > DEGENERATE_LENGTH
        val heightFits = bboxHeight > DEGENERATE_LENGTH
        return when {
            !widthFits && !heightFits -> 1.0
            !heightFits -> (canvasWidth * (1.0 - 2.0 * MARGIN_FRACTION)) / bboxWidth
            !widthFits -> (canvasHeight * (1.0 - 2.0 * MARGIN_FRACTION)) / bboxHeight
            else ->
                min(
                    (canvasWidth * (1.0 - 2.0 * MARGIN_FRACTION)) / bboxWidth,
                    (canvasHeight * (1.0 - 2.0 * MARGIN_FRACTION)) / bboxHeight,
                )
        }
    }

    /**
     * The box of the drawn (front-facing) triangles of [mesh] in the screen plane of [camera], at scale 1 and before
     * centring (ADR-0228); `null` when nothing would be drawn.
     */
    fun screenBox(
        mesh: TriangleMesh,
        camera: Camera = Camera.ISOMETRIC,
    ): ScreenBox? = screenBoxOf(mesh, basisFor(camera))

    /**
     * [project] with a given [box] instead of the box of the drawn mesh: scale and centre come from [box], so that a
     * sequence of pictures of one moving model keeps one camera (ADR-0228). With the box of [coloredMesh] itself the
     * result equals the auto-fit [project].
     */
    fun project(
        coloredMesh: ColoredMesh,
        canvasWidth: Double,
        canvasHeight: Double,
        box: ScreenBox,
        camera: Camera = Camera.ISOMETRIC,
    ): List<ProjectedTriangle> =
        projectInternal(
            coloredMesh.mesh,
            canvasWidth,
            canvasHeight,
            camera,
            requestedScale = autoFitScale(box.maxX - box.minX, box.maxY - box.minY, canvasWidth, canvasHeight),
            panX = 0.0,
            panY = 0.0,
            centre = box.centre(),
            colorAt = coloredMesh::colorAt,
        ).triangles

    private fun projectInternal(
        mesh: TriangleMesh,
        canvasWidth: Double,
        canvasHeight: Double,
        camera: Camera,
        requestedScale: Double?,
        panX: Double,
        panY: Double,
        centre: Pair<Double, Double>? = null,
        colorAt: (Int) -> MeshColor,
    ): ProjectionResult {
        require(canvasWidth > 0.0 && canvasHeight > 0.0) {
            "canvasWidth/canvasHeight must be positive, got ($canvasWidth, $canvasHeight)"
        }
        if (mesh.triangleCount == 0) return ProjectionResult(emptyList(), requestedScale ?: 1.0)

        val basis = basisFor(camera)
        val negLightDirection = Vec3(-basis.lightDirection.x, -basis.lightDirection.y, -basis.lightDirection.z)
        val negFillDirection = Vec3(-basis.fillDirection.x, -basis.fillDirection.y, -basis.fillDirection.z)

        val raw = ArrayList<RawTriangle>(mesh.triangleCount)
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY

        val c = mesh.coordinates
        val vn = mesh.vertexNormals
        var i = 0
        while (i < c.size) {
            // Captured BEFORE i += 9 below: colorAt indexes by TRIANGLE, not by coordinate
            // offset. Capturing this after the increment would shift every triangle's color by
            // one triangle -- see ADR-0017's Stolperfallen. `base` is the identical offset into
            // `vn` (vertexNormals is exactly as long as coordinates, see TriangleMesh's own
            // invariant) -- captured here for the SAME reason, one wave later (see ADR-0018's
            // Stolperfallen, which names this exact precedent).
            val triangleIndex = i / 9
            val base = i
            val v0 = Vec3(c[i], c[i + 1], c[i + 2])
            val v1 = Vec3(c[i + 3], c[i + 4], c[i + 5])
            val v2 = Vec3(c[i + 6], c[i + 7], c[i + 8])
            i += 9

            val normal = (v1 - v0) cross (v2 - v0)
            val normalLength = normal.length()
            if (normalLength <= DEGENERATE_LENGTH) {
                continue // degenerate (zero-area) triangle
            }

            // Backface culling: a normal pointing away from the viewer has a non-negative
            // component along the view direction (which points FROM the viewer INTO the scene).
            if ((normal dot basis.view) >= 0.0) continue

            val unitNormal = Vec3(normal.x / normalLength, normal.y / normalLength, normal.z / normalLength)
            // Additive two-light model: AMBIENT floor + a KEY_WEIGHT-weighted key light (as
            // before this wave) + a dimmer FILL_WEIGHT-weighted fill light on top (new in kSTEP's
            // multi-shape-composition-and-fill-light wave, see
            // docs/adr/ADR-0013-multi-shape-composition-and-fill-light.adoc). coerceIn is
            // FUNCTIONALLY REQUIRED, not defensive polish: the brightest possible face
            // (unitNormal exactly anti-parallel to both lights) sums to
            // AMBIENT + KEY_WEIGHT + FILL_WEIGHT = 1.18, which must be clamped back into a valid
            // shade/brightness range.
            val shade =
                (
                    AMBIENT +
                        KEY_WEIGHT * max(0.0, unitNormal dot negLightDirection) +
                        FILL_WEIGHT * max(0.0, unitNormal dot negFillDirection)
                ).coerceIn(0.0, 1.0)

            // Per-vertex ("smooth"/Gouraud) shading, added in a later wave -- see
            // docs/adr/ADR-0018-smooth-vertex-normals.adoc. `shade` above (the flat, face-normal
            // shade) is computed FIRST and is NEVER touched by this block -- Jobs' condition that
            // flat shading stay byte-for-byte identical whether or not the mesh carries vertex
            // normals. `vn == null` (the overwhelmingly common case, and every pre-wave mesh) is
            // the cheapest possible path: no allocation, `vertexShades` stays `null`.
            val vertexShades =
                if (vn == null) {
                    null
                } else {
                    VertexShades(
                        vertexShadeAt(vn, base, negLightDirection, negFillDirection, fallback = shade),
                        vertexShadeAt(vn, base + 3, negLightDirection, negFillDirection, fallback = shade),
                        vertexShadeAt(vn, base + 6, negLightDirection, negFillDirection, fallback = shade),
                    )
                }

            val ax = v0 dot basis.right
            val ay = -(v0 dot basis.trueUp)
            val bx = v1 dot basis.right
            val by = -(v1 dot basis.trueUp)
            val cx = v2 dot basis.right
            val cy = -(v2 dot basis.trueUp)

            minX = min(minX, min(ax, min(bx, cx)))
            maxX = max(maxX, max(ax, max(bx, cx)))
            minY = min(minY, min(ay, min(by, cy)))
            maxY = max(maxY, max(ay, max(by, cy)))

            val centroid = Vec3((v0.x + v1.x + v2.x) / 3.0, (v0.y + v1.y + v2.y) / 3.0, (v0.z + v1.z + v2.z) / 3.0)
            val depth = centroid dot basis.view

            raw.add(
                RawTriangle(
                    ax,
                    ay,
                    bx,
                    by,
                    cx,
                    cy,
                    shade,
                    depth,
                    colorAt(triangleIndex),
                    vertexShades,
                    triangleIndex,
                    az = v0 dot basis.view,
                    bz = v1 dot basis.view,
                    cz = v2 dot basis.view,
                ),
            )
        }

        if (raw.isEmpty()) return ProjectionResult(emptyList(), requestedScale ?: 1.0)

        val autoFitScale = autoFitScale(maxX - minX, maxY - minY, canvasWidth, canvasHeight)
        val effectiveScale = requestedScale ?: autoFitScale
        // Centering is ALWAYS computed from the current projected silhouette's bounding box,
        // regardless of whether the caller passed an explicit scale or left it to auto-fit -- a
        // caller-supplied zoom scale changes how large the silhouette appears, not where its own
        // center sits on screen.
        val centerX = centre?.first ?: ((minX + maxX) / 2.0)
        val centerY = centre?.second ?: ((minY + maxY) / 2.0)
        val halfW = canvasWidth / 2.0
        val halfH = canvasHeight / 2.0
        // originX/originY fold panX/panY into the canvas-center origin BEFORE scaling is applied
        // to any vertex coordinate -- panX/panY are already caller-side pixel offsets (see
        // `project`'s KDoc), so adding them here keeps pan a pure, scale-independent screen-space
        // translation instead of scaling along with zoom. At panX = panY = 0.0 this is bit-for-bit
        // identical to `halfW`/`halfH` alone (0.0 is IEEE-754-exact for `+`), preserving every
        // pre-pan caller's output exactly.
        val originX = halfW + panX
        val originY = halfH + panY

        val triangles =
            raw
                .map { t ->
                    ProjectedTriangle(
                        ax = (t.ax - centerX) * effectiveScale + originX,
                        ay = (t.ay - centerY) * effectiveScale + originY,
                        bx = (t.bx - centerX) * effectiveScale + originX,
                        by = (t.by - centerY) * effectiveScale + originY,
                        cx = (t.cx - centerX) * effectiveScale + originX,
                        cy = (t.cy - centerY) * effectiveScale + originY,
                        shade = t.shade,
                        depth = t.depth,
                        color = t.color,
                        az = t.az,
                        bz = t.bz,
                        cz = t.cz,
                        vertexShades = t.vertexShades,
                        sourceIndex = t.sourceIndex,
                    )
                }.sortedByDescending { it.depth }

        val frame =
            ScreenFrame(
                right = doubleArrayOf(basis.right.x, basis.right.y, basis.right.z),
                trueUp = doubleArrayOf(basis.trueUp.x, basis.trueUp.y, basis.trueUp.z),
                view = doubleArrayOf(basis.view.x, basis.view.y, basis.view.z),
                centerX = centerX,
                centerY = centerY,
                scale = effectiveScale,
                originX = originX,
                originY = originY,
            )
        return ProjectionResult(triangles, effectiveScale, frame)
    }

    /**
     * The scale factor [project] would use to auto-fit [mesh]'s silhouette (as seen from
     * [camera]) into a [canvasWidth] x [canvasHeight] canvas, without building the projected
     * triangle list.
     *
     * Implemented as a thin wrapper around the same private pipeline [project] uses (called with
     * `requestedScale = null`, i.e. auto-fit) rather than a second, bbox-only code path -- a
     * second path risks silently drifting out of sync with [project]'s actual auto-fit formula.
     * This means a [fitScale] call pays for the full cull/shade/triangle-build pipeline just to
     * extract one `Double` out of it; deliberately accepted for this wave, because `kstep-viewer`
     * calls this at most once per window resize or camera reset (see
     * `dev.kstep.viewer.ui.ShapeCanvas`), never once per frame -- see
     * docs/adr/ADR-0012-viewer-camera-interaction.adoc for the reasoning, so a future wave that
     * DOES need this in a hot path knows this was a conscious tradeoff, not an oversight.
     */
    fun fitScale(
        mesh: TriangleMesh,
        canvasWidth: Double,
        canvasHeight: Double,
        camera: Camera = Camera.ISOMETRIC,
    ): Double =
        projectInternal(
            mesh,
            canvasWidth,
            canvasHeight,
            camera,
            requestedScale = null,
            panX = 0.0,
            panY = 0.0,
        ) { MeshColor.NEUTRAL }.scale

    /**
     * Projects [mesh] as seen from [camera] onto a [canvasWidth] x [canvasHeight] canvas,
     * flat-shaded and painter's-algorithm-ordered (see [ProjectedTriangle.depth]).
     *
     * [camera] defaults to [Camera.ISOMETRIC] and [scale] defaults to `null` (auto-fit) -- calling
     * this with no arguments beyond [mesh]/[canvasWidth]/[canvasHeight] reproduces this
     * codebase's pre-wave behavior exactly (see `CameraProjectionTest`'s determinism guard, which
     * asserts the implicit-default call and the fully-explicit
     * `project(mesh, w, h, Camera.ISOMETRIC, null)` call return identical output).
     *
     * @param scale `null` auto-fits [mesh]'s silhouette to the canvas, same as this codebase's
     *   only behavior before this wave. A non-null value is used AS THE SCALE FACTOR directly
     *   (e.g. `fitScale(...) * zoomFactor` from a caller that wants to zoom around the auto-fit
     *   size) -- must be finite and strictly positive.
     * @param panX @param panY Screen-space pixel offset added to the canvas-center origin AFTER
     *   scaling, i.e. `originX = canvasWidth / 2.0 + panX` (see `dev.kstep.viewer.camera.
     *   CameraInteraction.onPan`'s KDoc for the resize-/zoom-invariant fraction unit callers
     *   convert from). Both default to `0.0` -- the pre-pan center-only behavior -- and both must
     *   be finite.
     */
    fun project(
        mesh: TriangleMesh,
        canvasWidth: Double,
        canvasHeight: Double,
        camera: Camera = Camera.ISOMETRIC,
        scale: Double? = null,
        panX: Double = 0.0,
        panY: Double = 0.0,
    ): List<ProjectedTriangle> {
        require(scale == null || (scale.isFinite() && scale > 0.0)) {
            "scale must be null (auto-fit) or a finite, positive value, got $scale"
        }
        require(panX.isFinite() && panY.isFinite()) { "panX/panY must be finite, got ($panX, $panY)" }
        return projectInternal(mesh, canvasWidth, canvasHeight, camera, scale, panX, panY) {
            MeshColor.NEUTRAL
        }.triangles
    }

    /**
     * Overload of [project] for a [ColoredMesh] (see `dev.kstep.geometry.MeshComposition.mergeColored`)
     * -- identical projection/shading pipeline, but each [ProjectedTriangle.color] comes from
     * [ColoredMesh.colorAt] instead of defaulting to [MeshColor.NEUTRAL].
     */
    fun project(
        coloredMesh: ColoredMesh,
        canvasWidth: Double,
        canvasHeight: Double,
        camera: Camera = Camera.ISOMETRIC,
        scale: Double? = null,
        panX: Double = 0.0,
        panY: Double = 0.0,
    ): List<ProjectedTriangle> {
        require(scale == null || (scale.isFinite() && scale > 0.0)) {
            "scale must be null (auto-fit) or a finite, positive value, got $scale"
        }
        require(panX.isFinite() && panY.isFinite()) { "panX/panY must be finite, got ($panX, $panY)" }
        return projectInternal(
            coloredMesh.mesh,
            canvasWidth,
            canvasHeight,
            camera,
            scale,
            panX,
            panY,
            colorAt = coloredMesh::colorAt,
        ).triangles
    }

    /**
     * Like [project] for a [TriangleMesh], but also returns the [ScreenFrame] the projection was
     * built with (null when the mesh is empty or every triangle was culled). Runs through the
     * SAME private pipeline as [project] -- there is no second code path.
     */
    fun projectFramed(
        mesh: TriangleMesh,
        canvasWidth: Double,
        canvasHeight: Double,
        camera: Camera = Camera.ISOMETRIC,
        scale: Double? = null,
        panX: Double = 0.0,
        panY: Double = 0.0,
    ): FramedProjection {
        require(scale == null || (scale.isFinite() && scale > 0.0)) {
            "scale must be null (auto-fit) or a finite, positive value, got $scale"
        }
        require(panX.isFinite() && panY.isFinite()) { "panX/panY must be finite, got ($panX, $panY)" }
        val r = projectInternal(mesh, canvasWidth, canvasHeight, camera, scale, panX, panY) { MeshColor.NEUTRAL }
        return FramedProjection(r.triangles, r.frame)
    }

    /**
     * [ColoredMesh] overload of [projectFramed]. With [centerOn] the picture is centred on the silhouette of that mesh
     * instead of the drawn one, so that drawing a part of a model (the section view, ADR-0155) does not move it; `null`
     * keeps the centring on [coloredMesh] exactly as before.
     */
    fun projectFramed(
        coloredMesh: ColoredMesh,
        canvasWidth: Double,
        canvasHeight: Double,
        camera: Camera = Camera.ISOMETRIC,
        scale: Double? = null,
        panX: Double = 0.0,
        panY: Double = 0.0,
        centerOn: TriangleMesh? = null,
    ): FramedProjection {
        require(scale == null || (scale.isFinite() && scale > 0.0)) {
            "scale must be null (auto-fit) or a finite, positive value, got $scale"
        }
        require(panX.isFinite() && panY.isFinite()) { "panX/panY must be finite, got ($panX, $panY)" }
        val centre = centerOn?.let { screenBoxOf(it, basisFor(camera))?.centre() }
        val r =
            projectInternal(
                coloredMesh.mesh,
                canvasWidth,
                canvasHeight,
                camera,
                scale,
                panX,
                panY,
                centre,
                coloredMesh::colorAt,
            )
        return FramedProjection(r.triangles, r.frame)
    }
}
