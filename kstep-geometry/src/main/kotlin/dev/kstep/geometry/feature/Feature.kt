package dev.kstep.geometry.feature

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.BsplineKnots
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.LoftSection
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.PocketBoundary
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.RevolveAxisSpec
import dev.kstep.geometry.ShellDirection
import dev.kstep.geometry.SweepPath
import dev.kstep.geometry.select.EdgeSelector
import dev.kstep.geometry.select.FaceSelector
import dev.kstep.geometry.select.GeometrySelector
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.SelectionTolerance

/**
 * One step of a [FeatureSequence]: a value-only description of a single OCCT operation, replayed
 * by [FeatureRebuilder.rebuild] against the existing, unchanged `OcctKernel` API.
 *
 * Two kinds of case: root features that build a shape from scalars ([BoxFeature],
 * [ExtrudeFeature], [CylinderFeature],
 * [ConeFeature], [SphereFeature], [TorusFeature], [HelixFeature], [BsplineSurfaceFeature], [RevolveFeature], [SweepRegionFeature], [LoftFeature]) and [DerivedFeature]s that consume one or
 * more EARLIER shapes of the same sequence, referenced by index ([FilletFeature],
 * [ChamferFeature], [TranslateFeature], [MirrorFeature], [ScaleFeature], [ShellFeature], [PocketFeature],
 * [DraftFeature], [ThickenFeature], [RecessFeature], [BooleanFeature], [HoleFeature]). The split exists so
 * [FeatureRebuilder] can validate every referenced index generically (ADR-0015 anticipated it once
 * a second `baseIndex`-carrying feature existed; ADR-0029 introduced it).
 *
 * Every case is a plain data class of `Double`/`Int`/`List`/enum values -- no `OcctShape`, no native
 * handle, nothing that outlives a single JVM process. That is what makes a [FeatureSequence] safe
 * to hold, copy (e.g. `.copy(radius = 8.0)` to change one parameter), and rebuild repeatedly
 * without touching OCCT until [FeatureRebuilder.rebuild] actually runs. (There is deliberately no
 * feature wrapping a `Placement`: that type has no value-`equals`.)
 */
sealed interface Feature

/** Replays [dev.kstep.geometry.OcctKernel.makeBox]. */
data class BoxFeature(
    val dx: Double,
    val dy: Double,
    val dz: Double,
) : Feature

/** Replays [dev.kstep.geometry.OcctKernel.extrudeProfile]. */
data class ExtrudeFeature(
    val profile: List<ProfilePoint>,
    val height: Double,
) : Feature

/**
 * Replays [dev.kstep.geometry.OcctKernel.fillet] against the shape produced by an earlier feature
 * in the same [FeatureSequence].
 *
 * @property baseIndex Position (0-based) of an EARLIER [Feature] in the same [FeatureSequence],
 *   whose rebuilt shape is filleted -- referenced by index, never by shape/handle, so the sequence
 *   stays a pure, previous-OCCT-state-free value list. Must be strictly less than this feature's
 *   own position in the sequence; enforced centrally in [FeatureRebuilder.rebuild], not here.
 * @property edgeIndices 0-based edge indices into `baseIndex`'s shape, in the same opaque,
 *   construction-order-dependent ordering [dev.kstep.geometry.OcctKernel.fillet] itself uses. This
 *   wave inherits that limitation as-is -- see [dev.kstep.geometry.OcctKernel.fillet]'s KDoc and
 *   ADR-0008's "Geometrie Welle 5b" row. The opaque index is still construction-order dependent; a stable
 *   edge identity exists in other forms: geometric selection ([SelectEdges], ADR-0031), [TrackedEdges] and
 *   [GeneratedEdges] (ADR-0033, ADR-0034) and, for faces, [GeneratedFaces] (ADR-0134). Known limits: a name that a boolean
 *   merges into another edge or face is refused (ADR-0159, ADR-0160), and some operations record no history (see the
 *   KDoc of [GeneratedFaces]).
 */
data class FilletFeature(
    val baseIndex: Int,
    val edgeIndices: List<Int>,
    val radius: Double,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = null
}

/**
 * Replays [dev.kstep.geometry.OcctKernel.sweepRegion] (ADR-0108). A root feature; with [dev.kstep.geometry.GeneratedEdges]
 * it names its edges through [dev.kstep.geometry.OcctKernel.sweepRegionNamed] (ADR-0129).
 */
data class SweepRegionFeature(
    val region: ProfileRegion,
    val path: SweepPath,
) : Feature

/**
 * Replays [dev.kstep.geometry.OcctKernel.loft] (ADR-0108). A root feature; with [dev.kstep.geometry.GeneratedEdges] it
 * names its edges through [dev.kstep.geometry.OcctKernel.loftNamed] (ADR-0129).
 */
data class LoftFeature(
    val sections: List<LoftSection>,
    val ruled: Boolean = false,
) : Feature

/** A [Feature] that consumes earlier shapes of the same [FeatureSequence], referenced by index. */
sealed interface DerivedFeature : Feature {
    /** Positions (0-based) of the EARLIER features this one reads; each must be strictly less than
     *  this feature's own position -- enforced centrally in [FeatureRebuilder.rebuild]. */
    val baseIndices: List<Int>

    /**
     * The edge selection this feature consumes, or `null`. Deliberately without a default: every [DerivedFeature] decides,
     * so a new selector-carrying feature cannot silently skip the selector-tree bound (ADR-0189 D5). A getter, not a
     * stored property: equality and the feature codec do not change.
     */
    val edgeReference: EdgeReference?

    /** The face selection this feature consumes, or `null`. See [edgeReference]. */
    val faceReference: FaceReference?
}

/** Replays [dev.kstep.geometry.OcctKernel.makeCone] (ADR-0107). A root feature without persistent names. */
data class ConeFeature(
    val radius1: Double,
    val radius2: Double,
    val height: Double,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val dirX: Double = 0.0,
    val dirY: Double = 0.0,
    val dirZ: Double = 1.0,
) : Feature

/** Replays [dev.kstep.geometry.OcctKernel.makeSphere] (ADR-0107). A root feature without persistent names. */
data class SphereFeature(
    val radius: Double,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
) : Feature

/** Replays [dev.kstep.geometry.OcctKernel.makeTorus] (ADR-0174). A root feature without persistent names. */
data class TorusFeature(
    val majorRadius: Double,
    val minorRadius: Double,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val dirX: Double = 0.0,
    val dirY: Double = 0.0,
    val dirZ: Double = 1.0,
) : Feature

/**
 * Replays [dev.kstep.geometry.OcctKernel.makeHelix] (ADR-0183). A root feature without persistent names; its result
 * is one edge (in a wire), not a solid.
 */
data class HelixFeature(
    val radius: Double,
    val pitch: Double,
    val height: Double,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val dirX: Double = 0.0,
    val dirY: Double = 0.0,
    val dirZ: Double = 1.0,
    val leftHanded: Boolean = false,
) : Feature

/**
 * Replays [dev.kstep.geometry.OcctKernel.makeBsplineSurface] (ADR-0182). A root feature without persistent names;
 * its result is a single face, not a solid. The lists are held as given: pass immutable lists, a later change to a
 * mutable list would change the feature.
 */
data class BsplineSurfaceFeature(
    val controlPoints: List<List<Point3>>,
    val degreeU: Int,
    val degreeV: Int,
    val weights: List<List<Double>>? = null,
    val uKnots: BsplineKnots? = null,
    val vKnots: BsplineKnots? = null,
) : Feature {
    /** Short on purpose: rebuild errors embed the feature text and a grid has up to 4096 points. */
    override fun toString(): String =
        "BsplineSurfaceFeature(${controlPoints.size}x${controlPoints.firstOrNull()?.size ?: 0} points, " +
            "degree ${degreeU}x$degreeV, rational=${weights != null})"
}

/** Replays [dev.kstep.geometry.OcctKernel.makeCylinder]. */
data class CylinderFeature(
    val radius: Double,
    val height: Double,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val dirX: Double = 0.0,
    val dirY: Double = 0.0,
    val dirZ: Double = 1.0,
) : Feature

/** Replays [dev.kstep.geometry.OcctKernel.revolveProfile]. */
data class RevolveFeature(
    val profile: List<ProfilePoint>,
    val angleDegrees: Double = 360.0,
    val axis: RevolveAxisSpec = RevolveAxis.Y,
) : Feature

/** Replays [dev.kstep.geometry.OcctKernel.translate] on the shape of feature [baseIndex]. */
data class TranslateFeature(
    val baseIndex: Int,
    val dx: Double,
    val dy: Double,
    val dz: Double,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = null
}

/**
 * Replays [dev.kstep.geometry.OcctKernel.mirror] (Welle P, ADR-0036): a mirrored COPY of feature [baseIndex],
 * reflected in the plane through ([originX], [originY], [originZ]) with the normal ([normalX], [normalY], [normalZ]).
 * The defaults describe the plane x = 0 (normal +X), so `MirrorFeature(0)` mirrors in the YZ plane.
 */
data class MirrorFeature(
    val baseIndex: Int,
    val originX: Double = 0.0,
    val originY: Double = 0.0,
    val originZ: Double = 0.0,
    val normalX: Double = 1.0,
    val normalY: Double = 0.0,
    val normalZ: Double = 0.0,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = null
}

/**
 * Replays [dev.kstep.geometry.OcctKernel.scale] (Welle P, ADR-0036): a COPY of feature [baseIndex] uniformly scaled
 * by [factor] about ([aboutX], [aboutY], [aboutZ]) (default: the origin).
 */
data class ScaleFeature(
    val baseIndex: Int,
    val factor: Double,
    val aboutX: Double = 0.0,
    val aboutY: Double = 0.0,
    val aboutZ: Double = 0.0,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = null
}

/** Replays [dev.kstep.geometry.OcctKernel.boolean] on the shapes of features [leftIndex] and [rightIndex]. */
data class BooleanFeature(
    val operation: BooleanOperation,
    val leftIndex: Int,
    val rightIndex: Int,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(leftIndex, rightIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = null
}

/** Replays [dev.kstep.geometry.OcctKernel.hole] on the shape of feature [baseIndex]. */
data class HoleFeature(
    val baseIndex: Int,
    val diameter: Double,
    val depth: Double,
    val x: Double,
    val y: Double,
    val z: Double,
    val dirX: Double = 0.0,
    val dirY: Double = 0.0,
    val dirZ: Double = -1.0,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = null
}

/** Replays [dev.kstep.geometry.OcctKernel.chamfer]; [edgeIndices] share [FilletFeature]'s opaque addressing. */
data class ChamferFeature(
    val baseIndex: Int,
    val edgeIndices: List<Int>,
    val distance: Double,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = null
}

/** Replays [dev.kstep.geometry.OcctKernel.extrudeRegion] (Welle L, ADR-0031): a planar region with holes, extruded along +Z. */
data class ExtrudeRegionFeature(
    val region: ProfileRegion,
    val height: Double,
) : Feature

/** Replays [dev.kstep.geometry.OcctKernel.revolveRegion] (Welle L, ADR-0031). */
data class RevolveRegionFeature(
    val region: ProfileRegion,
    val angleDegrees: Double = 360.0,
    val axis: RevolveAxisSpec = RevolveAxis.Y,
) : Feature

/** Replays [dev.kstep.geometry.OcctKernel.extrudeRegions] (Welle M, ADR-0032): several disjoint regions as separate bodies. */
data class ExtrudeRegionsFeature(
    val regions: List<ProfileRegion>,
    val height: Double,
) : Feature

/** Replays [dev.kstep.geometry.OcctKernel.revolveRegions] (Welle M, ADR-0032). */
data class RevolveRegionsFeature(
    val regions: List<ProfileRegion>,
    val angleDegrees: Double = 360.0,
    val axis: RevolveAxisSpec = RevolveAxis.Y,
) : Feature

/**
 * Which edges a [SelectedFilletFeature] / [SelectedChamferFeature] acts on, described
 * geometrically instead of by opaque index (Welle L, ADR-0031).
 */
sealed interface EdgeReference

/**
 * Resolve [selector] against the shape of the feature's own `baseIndex`, afresh on every rebuild.
 * [expected], if set, must equal the number of matched edges.
 */
data class SelectEdges(
    val selector: EdgeSelector,
    val expected: Int? = null,
    val tolerance: SelectionTolerance = SelectionTolerance(),
) : EdgeReference

/**
 * Resolve [selector] against the shape of the EARLIER feature [sourceIndex] (e.g. the original box
 * before a pocket was cut), then follow those edges through every operation between [sourceIndex]
 * and the consuming feature's `baseIndex` using OCCT's own edge history (`Modified`/`IsDeleted`).
 * That keeps an edge addressable by what it WAS even after later operations created look-alike
 * edges. [expected], if set, must equal the number of resulting edges (a split edge maps to all its
 * pieces). Requires exactly one operation path from [sourceIndex] to the consuming `baseIndex`.
 */
data class TrackedEdges(
    val sourceIndex: Int,
    val selector: EdgeSelector,
    val expected: Int? = null,
    val tolerance: SelectionTolerance = SelectionTolerance(),
) : EdgeReference

/**
 * The edges that the EARLIER root feature [featureIndex] GENERATED from the profile [sources] (Welle N, ADR-0033):
 * the vertical edge swept from a corner, or the START / END copy of a profile edge. The name is "generated by
 * feature k from source s" -- the source is the profile definition (for a sketch, a point name), not the
 * geometry, so a parameter change keeps hitting the same logical edges. The edges are followed from
 * [featureIndex] to the consuming feature's `baseIndex` through OCCT's own edge history. Strict: a source
 * without an image, a deleted or lost edge, a wrong [expected] count or a generator that cannot name edges
 * ends in an [dev.kstep.geometry.select.EdgeNamingException] listing candidates -- never a guess.
 *
 * Since Welle N2 (ADR-0034) [featureIndex] may also point to a DERIVED generator: a fillet or chamfer (sources
 * `BlendedEdges`, `OperandEdges`, role `BOUNDARY`), a boolean (`BooleanSection`, `OperandFaces`, role `SECTION`) or a hole
 * (additionally `HoleWall` with the roles `SECTION`, `RIM_ENTRY`, `RIM_EXIT`). The combination of generator, sources and
 * role is checked before any native call. Since Welle T (ADR-0041) an INWARD shell is a generator too: sources
 * `ShellInnerEdges` / `ShellInnerFaces`, role `CAVITY` (the inner copy of the named INPUT edge or face). Since Welle G4
 * (ADR-0110) a shell of either direction is a generator for `ShellOffsetEdges` / `ShellOffsetFaces`, role `OFFSET`
 * (OUTWARD: the new outer skin). Since Welle G3 (ADR-0109) a pocket is a generator too
 * (`PocketCorner` / `PocketWall`), and names are followed through draft and thicken. The signature is unchanged, so `SelectEdges`, `TrackedEdges` and the index
 * API keep working.
 *
 * [featureIndex] may equal the consuming feature's `baseIndex` (no step in between); otherwise exactly one
 * operation path must lead from it to `baseIndex`. [within], if set, additionally restricts the result with
 * a geometric selector on the base shape.
 */
data class GeneratedEdges(
    val featureIndex: Int,
    val sources: List<GenerationSource>,
    val role: GeneratedRole = GeneratedRole.SIDE,
    val expected: Int? = null,
    val within: EdgeSelector? = null,
    val tolerance: SelectionTolerance = SelectionTolerance(),
) : EdgeReference

/** Like [FilletFeature], but the edges are chosen by an [EdgeReference] instead of by index. */
data class SelectedFilletFeature(
    val baseIndex: Int,
    val edges: EdgeReference,
    val radius: Double,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = edges
    override val faceReference: FaceReference? get() = null
}

/** Like [ChamferFeature], but the edges are chosen by an [EdgeReference] instead of by index. */
data class SelectedChamferFeature(
    val baseIndex: Int,
    val edges: EdgeReference,
    val distance: Double,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = edges
    override val faceReference: FaceReference? get() = null
}

/**
 * Which faces a [ShellFeature] opens, described geometrically instead of by opaque index (Welle Q, ADR-0037).
 */
sealed interface FaceReference

/**
 * Resolve [selector] against the shape of the feature's own `baseIndex`, afresh on every rebuild. [expected], if
 * set, must equal the number of matched faces; an empty or ambiguous match is an error listing the candidates.
 */
data class SelectFaces(
    val selector: FaceSelector,
    val expected: Int? = null,
    val tolerance: SelectionTolerance = SelectionTolerance(),
) : FaceReference

/**
 * Open exactly the faces with these 0-based FACE indices of the base shape (`MapShapes(TopAbs_FACE)` order, the
 * order of `OcctShape.faces`) -- the index API's counterpart of [SelectFaces]. These are face indices of the base
 * shape, NOT feature indices: [FeatureIndexRemap] never rewrites them.
 */
data class FaceIndices(
    val indices: List<Int>,
) : FaceReference

/**
 * The FACES that the EARLIER root generator [featureIndex] generated from the edge-type profile [sources] (Welle L4a,
 * ADR-0134): [GeneratedRole.SIDE] = the lateral face swept from the source edge, [GeneratedRole.START] /
 * [GeneratedRole.END] = the cap face that carries the first / last copy of the source edge. Like [GeneratedEdges] the
 * name is "generated by feature k from source s", so a parameter change keeps hitting the same logical faces; the
 * faces are followed from [featureIndex] to the consuming feature's `baseIndex` through OCCT's own face history
 * (transform, fillet, chamfer, boolean, hole, pocket and an INWARD shell; NOT draft, thicken or recess, which record no
 * face history).
 *
 * Generators: extrude / revolve of a profile, region or sketch, and an external root that supports generation naming
 * (also a path sweep, whose cap faces and chained lateral faces are named the same way). Not covered, and refused
 * before any native call: lofts, multi-body sweeps, derived generators (fillet, chamfer, boolean, hole, shell,
 * pocket), vertex sources (a vertex generates an edge, not a face). Strict: a source without a face (a 360 degree
 * revolve has no caps), a face deleted or lost on the way, a split face with a wrong [expected] count or an
 * operation without face history ends in a [dev.kstep.geometry.select.FaceNamingException] listing candidates --
 * never a guess. A [PocketFeature] needs exactly one face: a split face is an error, not a pick.
 *
 * [within], if set, additionally restricts the result with a geometric selector on the base shape.
 */
data class GeneratedFaces(
    val featureIndex: Int,
    val sources: List<GenerationSource>,
    val role: GeneratedRole = GeneratedRole.SIDE,
    val expected: Int? = null,
    val within: FaceSelector? = null,
    val tolerance: SelectionTolerance = SelectionTolerance(),
) : FaceReference

/**
 * Replays [dev.kstep.geometry.OcctKernel.shell] (Welle Q, ADR-0037): hollows the shape of feature [baseIndex], opening
 * the faces [openFaces] and growing a wall of [thickness] (> 0) in [direction]. A tracked edge can be followed through
 * an INWARD shell (the original edges stay the edges of the outer skin); an OUTWARD shell cannot be tracked through.
 * For edge names a shell is a generator: an INWARD shell gives the inner wall persistent names (Welle T, ADR-0041,
 * `ShellInnerEdges` and `ShellInnerFaces`), a shell of either direction the offset names (Welle G4, ADR-0110), see
 * [GeneratedEdges]. For persistent FACE names ([GeneratedFaces]) a shell is not a generator.
 */
data class ShellFeature(
    val baseIndex: Int,
    val openFaces: FaceReference,
    val thickness: Double,
    val direction: ShellDirection = ShellDirection.INWARD,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = openFaces
}

/**
 * Replays [dev.kstep.geometry.OcctKernel.pocket] (Welle Q2, ADR-0040): cuts [profile] to [depth] into the ONE planar
 * face [face] resolves to on the shape of feature [baseIndex]. Resolving to several faces is an error (a pocket never
 * picks the first of a tie); [FaceIndices] must hold exactly one index. A tracked edge can be followed through a
 * pocket. The pocket walls and corners can be named (ADR-0109); [boundary] OPEN cuts over the face boundary
 * (ADR-0111).
 */
data class PocketFeature(
    val baseIndex: Int,
    val face: FaceReference,
    val profile: PocketProfile,
    val depth: PocketDepth,
    val boundary: PocketBoundary = PocketBoundary.INSIDE,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = face
}

/**
 * Replays [dev.kstep.geometry.OcctKernel.draft] (Welle Q2, ADR-0040): drafts the [faces] (planar, or cylindrical and parallel to the
 * pull direction, ADR-0112; cones with a parallel axis, ADR-0138) of the shape of feature [baseIndex] by [angleDegrees] about [neutralPlane]. A positive angle narrows the material along the pull direction.
 * Edges are followed one-to-one through a draft (ADR-0109).
 */
data class DraftFeature(
    val baseIndex: Int,
    val faces: FaceReference,
    val angleDegrees: Double,
    val neutralPlane: NeutralPlane,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = faces
}

/**
 * Replays [dev.kstep.geometry.OcctKernel.thicken] (Welle Q2, ADR-0040): pushes the planar [faces] of the shape of
 * feature [baseIndex] outward by [distance] (> 0), extending the neighbours. [RecessFeature] is the inward counterpart.
 */
data class ThickenFeature(
    val baseIndex: Int,
    val faces: FaceReference,
    val distance: Double,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = faces
}

/**
 * Replays [dev.kstep.geometry.OcctKernel.recess] (ADR-0112, ADR-0140): pushes the [faces] (planar, cylindrical, conical,
 * spherical or toroidal; a curved face needs its whole tangent chain) of the shape of feature
 * [baseIndex] inward by [depth] (> 0), shortening the neighbours. Edges are followed one-to-one; it generates none.
 */
data class RecessFeature(
    val baseIndex: Int,
    val faces: FaceReference,
    val depth: Double,
) : DerivedFeature {
    override val baseIndices: List<Int> get() = listOf(baseIndex)
    override val edgeReference: EdgeReference? get() = null
    override val faceReference: FaceReference? get() = faces
}

/**
 * The selector trees an [EdgeReference] carries, in no particular order and WITHOUT hashing or comparing them (a hostile
 * deep tree recurses there): `SelectorTree.validate` runs over these roots first (ADR-0189 D5).
 */
internal fun EdgeReference.selectorRoots(): List<GeometrySelector> =
    when (this) {
        is SelectEdges -> listOf(selector)
        is TrackedEdges -> listOf(selector)
        is GeneratedEdges -> listOfNotNull(within) + sources.flatMap { it.selectors }
    }

/** The selector trees a [FaceReference] carries; see [EdgeReference.selectorRoots]. */
internal fun FaceReference.selectorRoots(): List<GeometrySelector> =
    when (this) {
        is SelectFaces -> listOf(selector)
        is FaceIndices -> emptyList()
        is GeneratedFaces -> listOfNotNull(within) + sources.flatMap { it.selectors }
    }
