package dev.kstep.geometry.feature.io

import dev.kstep.geometry.BlendedEdges
import dev.kstep.geometry.BooleanSection
import dev.kstep.geometry.ExternalGenerationSource
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.HoleWall
import dev.kstep.geometry.LoftEdge
import dev.kstep.geometry.LoftVertex
import dev.kstep.geometry.MultiRegionEdge
import dev.kstep.geometry.MultiRegionVertex
import dev.kstep.geometry.OperandEdges
import dev.kstep.geometry.OperandFaces
import dev.kstep.geometry.PocketCorner
import dev.kstep.geometry.PocketWall
import dev.kstep.geometry.PointAt
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfileVertex
import dev.kstep.geometry.RegionEdge
import dev.kstep.geometry.RegionVertex
import dev.kstep.geometry.SegmentAt
import dev.kstep.geometry.ShellInnerEdges
import dev.kstep.geometry.ShellInnerFaces
import dev.kstep.geometry.ShellOffsetEdges
import dev.kstep.geometry.ShellOffsetFaces
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.BsplineSurfaceFeature
import dev.kstep.geometry.feature.ChamferFeature
import dev.kstep.geometry.feature.ConeFeature
import dev.kstep.geometry.feature.CylinderFeature
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.EdgeReference
import dev.kstep.geometry.feature.ExternalRootFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.ExtrudeRegionFeature
import dev.kstep.geometry.feature.ExtrudeRegionsFeature
import dev.kstep.geometry.feature.FaceIndices
import dev.kstep.geometry.feature.FaceReference
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.HelixFeature
import dev.kstep.geometry.feature.HoleFeature
import dev.kstep.geometry.feature.LoftFeature
import dev.kstep.geometry.feature.MirrorFeature
import dev.kstep.geometry.feature.PocketFeature
import dev.kstep.geometry.feature.RecessFeature
import dev.kstep.geometry.feature.RevolveFeature
import dev.kstep.geometry.feature.RevolveRegionFeature
import dev.kstep.geometry.feature.RevolveRegionsFeature
import dev.kstep.geometry.feature.ScaleFeature
import dev.kstep.geometry.feature.SelectEdges
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedChamferFeature
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.feature.SphereFeature
import dev.kstep.geometry.feature.SweepRegionFeature
import dev.kstep.geometry.feature.ThickenFeature
import dev.kstep.geometry.feature.TorusFeature
import dev.kstep.geometry.feature.TrackedEdges
import dev.kstep.geometry.feature.TranslateFeature
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNKNOWN_KIND
import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNREGISTERED_EXTERNAL
import dev.kstep.geometry.feature.io.ValueEncoder.num
import dev.kstep.geometry.feature.io.ValueEncoder.obj
import dev.kstep.geometry.feature.io.ValueEncoder.optInt
import dev.kstep.geometry.feature.io.ValueEncoder.tolerance
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The built-in discriminators; an external codec may use none of them. */
internal object BuiltInKinds {
    val features: Set<String> =
        setOf(
            "box",
            "extrude",
            "fillet",
            "sweep-region",
            "loft",
            "cone",
            "sphere",
            "torus",
            "helix",
            "bspline-surface",
            "cylinder",
            "revolve",
            "translate",
            "mirror",
            "scale",
            "boolean",
            "hole",
            "chamfer",
            "extrude-region",
            "revolve-region",
            "extrude-regions",
            "revolve-regions",
            "selected-fillet",
            "selected-chamfer",
            "shell",
            "pocket",
            "draft",
            "thicken",
            "recess",
        )
    val sources: Set<String> =
        setOf(
            "profile-vertex",
            "profile-edge",
            "region-vertex",
            "region-edge",
            "multi-region-vertex",
            "multi-region-edge",
            "loft-vertex",
            "loft-edge",
            "point-at",
            "segment-at",
            "operand-edges",
            "operand-faces",
            "blended-edges",
            "boolean-section",
            "hole-wall",
            "shell-inner-edges",
            "shell-inner-faces",
            "shell-offset-edges",
            "shell-offset-faces",
            "pocket-corner",
            "pocket-wall",
        )
}

/** The validated list of caller-supplied codecs. */
internal class CodecTable(
    val codecs: List<ExternalFeatureCodec>,
) {
    private val byKind: Map<String, ExternalFeatureCodec>

    init {
        val seen = HashMap<String, ExternalFeatureCodec>()
        for (c in codecs) {
            require(KIND.matches(c.kind)) { "codec kind '${sanitizeMessage(c.kind)}' must match ${KIND.pattern}" }
            require(c.kind !in BuiltInKinds.features && c.kind !in BuiltInKinds.sources) {
                "codec kind '${c.kind}' collides with a built-in kind"
            }
            require(seen.put(c.kind, c) == null) { "codec kind '${c.kind}' is registered twice" }
        }
        byKind = seen
    }

    fun find(kind: String): ExternalFeatureCodec? = byKind[kind]

    private companion object {
        val KIND = Regex("[a-z][a-z0-9-]{0,31}")
    }
}

private fun wrap(
    codec: ExternalFeatureCodec,
    body: JsonObject,
): JsonObject {
    require("kind" !in body) { "the body of codec '${codec.kind}' must not contain a 'kind' key" }
    return buildJsonObject {
        put("kind", codec.kind)
        body.forEach { (k, v) -> put(k, v) }
    }
}

private fun ints(list: List<Int>): JsonArray = JsonArray(list.map { JsonPrimitive(it) })

/** Writes features, references and generation sources. */
internal class FeatureEncoder(
    private val codecs: CodecTable,
) {
    fun feature(f: Feature): JsonObject =
        when (f) {
            is BoxFeature ->
                obj("box") {
                    put("dx", num(f.dx))
                    put("dy", num(f.dy))
                    put("dz", num(f.dz))
                }
            is ExtrudeFeature ->
                obj("extrude") {
                    put("profile", ValueEncoder.points(f.profile))
                    put("height", num(f.height))
                }
            is FilletFeature ->
                obj("fillet") {
                    put("baseIndex", f.baseIndex)
                    put("edgeIndices", ints(f.edgeIndices))
                    put("radius", num(f.radius))
                }
            is SweepRegionFeature ->
                obj("sweep-region") {
                    put("region", ValueEncoder.region(f.region))
                    put("path", ValueEncoder.sweepPath(f.path))
                }
            is LoftFeature ->
                obj("loft") {
                    put("sections", JsonArray(f.sections.map { ValueEncoder.loftSection(it) }))
                    put("ruled", f.ruled)
                }
            is ConeFeature ->
                obj("cone") {
                    put("radius1", num(f.radius1))
                    put("radius2", num(f.radius2))
                    put("height", num(f.height))
                    put("x", num(f.x))
                    put("y", num(f.y))
                    put("z", num(f.z))
                    put("dirX", num(f.dirX))
                    put("dirY", num(f.dirY))
                    put("dirZ", num(f.dirZ))
                }
            is SphereFeature ->
                obj("sphere") {
                    put("radius", num(f.radius))
                    put("x", num(f.x))
                    put("y", num(f.y))
                    put("z", num(f.z))
                }
            is TorusFeature ->
                obj("torus") {
                    put("majorRadius", num(f.majorRadius))
                    put("minorRadius", num(f.minorRadius))
                    put("x", num(f.x))
                    put("y", num(f.y))
                    put("z", num(f.z))
                    put("dirX", num(f.dirX))
                    put("dirY", num(f.dirY))
                    put("dirZ", num(f.dirZ))
                }
            is HelixFeature ->
                obj("helix") {
                    put("radius", num(f.radius))
                    put("pitch", num(f.pitch))
                    put("height", num(f.height))
                    put("x", num(f.x))
                    put("y", num(f.y))
                    put("z", num(f.z))
                    put("dirX", num(f.dirX))
                    put("dirY", num(f.dirY))
                    put("dirZ", num(f.dirZ))
                    put("leftHanded", f.leftHanded)
                }
            is BsplineSurfaceFeature ->
                obj("bspline-surface") {
                    put("controlPoints", ValueEncoder.point3Rows(f.controlPoints))
                    put("degreeU", JsonPrimitive(f.degreeU))
                    put("degreeV", JsonPrimitive(f.degreeV))
                    put("weights", f.weights?.let { ValueEncoder.doubleRows(it) } ?: JsonNull)
                    put("uKnots", ValueEncoder.knots(f.uKnots))
                    put("vKnots", ValueEncoder.knots(f.vKnots))
                }
            is CylinderFeature ->
                obj("cylinder") {
                    put("radius", num(f.radius))
                    put("height", num(f.height))
                    put("x", num(f.x))
                    put("y", num(f.y))
                    put("z", num(f.z))
                    put("dirX", num(f.dirX))
                    put("dirY", num(f.dirY))
                    put("dirZ", num(f.dirZ))
                }
            is RevolveFeature ->
                obj("revolve") {
                    put("profile", ValueEncoder.points(f.profile))
                    put("angleDegrees", num(f.angleDegrees))
                    put("axis", ValueEncoder.axis(f.axis))
                }
            is TranslateFeature ->
                obj("translate") {
                    put("baseIndex", f.baseIndex)
                    put("dx", num(f.dx))
                    put("dy", num(f.dy))
                    put("dz", num(f.dz))
                }
            is MirrorFeature ->
                obj("mirror") {
                    put("baseIndex", f.baseIndex)
                    put("originX", num(f.originX))
                    put("originY", num(f.originY))
                    put("originZ", num(f.originZ))
                    put("normalX", num(f.normalX))
                    put("normalY", num(f.normalY))
                    put("normalZ", num(f.normalZ))
                }
            is ScaleFeature ->
                obj("scale") {
                    put("baseIndex", f.baseIndex)
                    put("factor", num(f.factor))
                    put("aboutX", num(f.aboutX))
                    put("aboutY", num(f.aboutY))
                    put("aboutZ", num(f.aboutZ))
                }
            is BooleanFeature ->
                obj("boolean") {
                    put("operation", Enums.operation.encode(f.operation))
                    put("leftIndex", f.leftIndex)
                    put("rightIndex", f.rightIndex)
                }
            is HoleFeature ->
                obj("hole") {
                    put("baseIndex", f.baseIndex)
                    put("diameter", num(f.diameter))
                    put("depth", num(f.depth))
                    put("x", num(f.x))
                    put("y", num(f.y))
                    put("z", num(f.z))
                    put("dirX", num(f.dirX))
                    put("dirY", num(f.dirY))
                    put("dirZ", num(f.dirZ))
                }
            is ChamferFeature ->
                obj("chamfer") {
                    put("baseIndex", f.baseIndex)
                    put("edgeIndices", ints(f.edgeIndices))
                    put("distance", num(f.distance))
                }
            is ExtrudeRegionFeature ->
                obj("extrude-region") {
                    put("region", ValueEncoder.region(f.region))
                    put("height", num(f.height))
                }
            is RevolveRegionFeature ->
                obj("revolve-region") {
                    put("region", ValueEncoder.region(f.region))
                    put("angleDegrees", num(f.angleDegrees))
                    put("axis", ValueEncoder.axis(f.axis))
                }
            is ExtrudeRegionsFeature ->
                obj("extrude-regions") {
                    put("regions", ValueEncoder.regions(f.regions))
                    put("height", num(f.height))
                }
            is RevolveRegionsFeature ->
                obj("revolve-regions") {
                    put("regions", ValueEncoder.regions(f.regions))
                    put("angleDegrees", num(f.angleDegrees))
                    put("axis", ValueEncoder.axis(f.axis))
                }
            is SelectedFilletFeature ->
                obj("selected-fillet") {
                    put("baseIndex", f.baseIndex)
                    put("edges", edgeReference(f.edges))
                    put("radius", num(f.radius))
                }
            is SelectedChamferFeature ->
                obj("selected-chamfer") {
                    put("baseIndex", f.baseIndex)
                    put("edges", edgeReference(f.edges))
                    put("distance", num(f.distance))
                }
            is ShellFeature ->
                obj("shell") {
                    put("baseIndex", f.baseIndex)
                    put("openFaces", faceReference(f.openFaces))
                    put("thickness", num(f.thickness))
                    put("direction", Enums.shell.encode(f.direction))
                }
            is PocketFeature ->
                obj("pocket") {
                    put("baseIndex", f.baseIndex)
                    put("face", faceReference(f.face))
                    put("profile", ValueEncoder.pocketProfile(f.profile))
                    put("depth", ValueEncoder.pocketDepth(f.depth))
                    put("boundary", Enums.boundary.encode(f.boundary))
                }
            is DraftFeature ->
                obj("draft") {
                    put("baseIndex", f.baseIndex)
                    put("faces", faceReference(f.faces))
                    put("angleDegrees", num(f.angleDegrees))
                    put("neutralPlane", ValueEncoder.neutralPlane(f.neutralPlane))
                }
            is ThickenFeature ->
                obj("thicken") {
                    put("baseIndex", f.baseIndex)
                    put("faces", faceReference(f.faces))
                    put("distance", num(f.distance))
                }
            is RecessFeature ->
                obj("recess") {
                    put("baseIndex", f.baseIndex)
                    put("faces", faceReference(f.faces))
                    put("depth", num(f.depth))
                }
            is ExternalRootFeature -> external(f)
        }

    private fun external(f: ExternalRootFeature): JsonObject {
        for (codec in codecs.codecs) {
            val body = codec.encodeFeature(f) ?: continue
            return wrap(codec, body)
        }
        throw FeatureHistoryFormatException(
            UNREGISTERED_EXTERNAL,
            "",
            "no codec stores the external feature '${sanitizeMessage(f.label)}'",
        )
    }

    private fun edgeReference(r: EdgeReference): JsonObject =
        when (r) {
            is SelectEdges ->
                obj("select-edges") {
                    put("selector", SelectorEncoder.edge(r.selector))
                    put("expected", optInt(r.expected))
                    put("tolerance", tolerance(r.tolerance))
                }
            is TrackedEdges ->
                obj("tracked-edges") {
                    put("sourceIndex", r.sourceIndex)
                    put("selector", SelectorEncoder.edge(r.selector))
                    put("expected", optInt(r.expected))
                    put("tolerance", tolerance(r.tolerance))
                }
            is GeneratedEdges ->
                obj("generated-edges") {
                    put("featureIndex", r.featureIndex)
                    put("sources", JsonArray(r.sources.map { source(it) }))
                    put("role", Enums.role.encode(r.role))
                    put("expected", optInt(r.expected))
                    put("within", if (r.within == null) JsonNull else SelectorEncoder.edge(r.within))
                    put("tolerance", tolerance(r.tolerance))
                }
        }

    private fun faceReference(r: FaceReference): JsonObject =
        when (r) {
            is SelectFaces ->
                obj("select-faces") {
                    put("selector", SelectorEncoder.face(r.selector))
                    put("expected", optInt(r.expected))
                    put("tolerance", tolerance(r.tolerance))
                }
            is FaceIndices -> obj("face-indices") { put("indices", ints(r.indices)) }
            is GeneratedFaces ->
                obj("generated-faces") {
                    put("featureIndex", r.featureIndex)
                    put("sources", JsonArray(r.sources.map { source(it) }))
                    put("role", Enums.role.encode(r.role))
                    put("expected", optInt(r.expected))
                    put("within", if (r.within == null) JsonNull else SelectorEncoder.face(r.within))
                    put("tolerance", tolerance(r.tolerance))
                }
        }

    private fun source(s: GenerationSource): JsonObject =
        when (s) {
            is ProfileVertex -> obj("profile-vertex") { put("index", s.index) }
            is ProfileEdge -> obj("profile-edge") { put("index", s.index) }
            is RegionVertex ->
                obj("region-vertex") {
                    put("loop", s.loop)
                    put("segment", s.segment)
                }
            is RegionEdge ->
                obj("region-edge") {
                    put("loop", s.loop)
                    put("segment", s.segment)
                }
            is MultiRegionVertex ->
                obj("multi-region-vertex") {
                    put("region", s.region)
                    put("loop", s.loop)
                    put("segment", s.segment)
                }
            is MultiRegionEdge ->
                obj("multi-region-edge") {
                    put("region", s.region)
                    put("loop", s.loop)
                    put("segment", s.segment)
                }
            is LoftVertex ->
                obj("loft-vertex") {
                    put("section", s.section)
                    put("segment", s.segment)
                }
            is LoftEdge ->
                obj("loft-edge") {
                    put("section", s.section)
                    put("segment", s.segment)
                }
            is PointAt ->
                obj("point-at") {
                    put("x", num(s.x))
                    put("y", num(s.y))
                }
            is SegmentAt ->
                obj("segment-at") {
                    put("startX", num(s.startX))
                    put("startY", num(s.startY))
                    put("endX", num(s.endX))
                    put("endY", num(s.endY))
                }
            is ExternalGenerationSource -> externalSource(s)
            is OperandEdges ->
                obj("operand-edges") {
                    put("operand", s.operand)
                    put("selector", SelectorEncoder.edge(s.selector))
                }
            is OperandFaces ->
                obj("operand-faces") {
                    put("operand", s.operand)
                    put("selector", SelectorEncoder.face(s.selector))
                }
            BlendedEdges -> obj("blended-edges") {}
            BooleanSection -> obj("boolean-section") {}
            HoleWall -> obj("hole-wall") {}
            is ShellInnerEdges -> obj("shell-inner-edges") { put("selector", SelectorEncoder.edge(s.selector)) }
            is ShellInnerFaces -> obj("shell-inner-faces") { put("selector", SelectorEncoder.face(s.selector)) }
            is ShellOffsetEdges -> obj("shell-offset-edges") { put("selector", SelectorEncoder.edge(s.selector)) }
            is ShellOffsetFaces -> obj("shell-offset-faces") { put("selector", SelectorEncoder.face(s.selector)) }
            is PocketCorner -> obj("pocket-corner") { put("index", s.index) }
            is PocketWall -> obj("pocket-wall") { put("index", s.index) }
        }

    private fun externalSource(s: ExternalGenerationSource): JsonObject {
        for (codec in codecs.codecs) {
            val body = codec.encodeSource(s) ?: continue
            return wrap(codec, body)
        }
        throw FeatureHistoryFormatException(
            UNREGISTERED_EXTERNAL,
            "",
            "no codec stores the external source '${sanitizeMessage(s.description)}'",
        )
    }
}

/** Reads features, references and generation sources. */
internal class FeatureDecoder(
    private val codecs: CodecTable,
) {
    @Suppress("CyclomaticComplexMethod", "LongMethod")
    fun feature(
        o: JsonObject,
        r: HistoryValueReader,
    ): Feature =
        when (val k = ValueDecoder.kind(o, r)) {
            "box" -> {
                r.requireOnlyKeys(o, "dx", "dy", "dz")
                BoxFeature(r.double(o, "dx"), r.double(o, "dy"), r.double(o, "dz"))
            }
            "extrude" -> {
                r.requireOnlyKeys(o, "profile", "height")
                ExtrudeFeature(ValueDecoder.points(o, "profile", r), r.double(o, "height"))
            }
            "fillet" -> {
                r.requireOnlyKeys(o, "baseIndex", "edgeIndices", "radius")
                FilletFeature(r.int(o, "baseIndex"), r.ints(o, "edgeIndices"), r.double(o, "radius"))
            }
            "sweep-region" -> {
                r.requireOnlyKeys(o, "region", "path")
                SweepRegionFeature(ValueDecoder.region(o, "region", r), ValueDecoder.sweepPath(o, "path", r))
            }
            "loft" -> {
                r.requireOnlyKeys(o, "sections", "ruled")
                LoftFeature(r.objects(o, "sections", ValueDecoder::loftSection), r.boolean(o, "ruled"))
            }
            "cone" -> {
                r.requireOnlyKeys(o, "radius1", "radius2", "height", "x", "y", "z", "dirX", "dirY", "dirZ")
                ConeFeature(
                    r.double(o, "radius1"),
                    r.double(o, "radius2"),
                    r.double(o, "height"),
                    r.double(o, "x"),
                    r.double(o, "y"),
                    r.double(o, "z"),
                    r.double(o, "dirX"),
                    r.double(o, "dirY"),
                    r.double(o, "dirZ"),
                )
            }
            "sphere" -> {
                r.requireOnlyKeys(o, "radius", "x", "y", "z")
                SphereFeature(r.double(o, "radius"), r.double(o, "x"), r.double(o, "y"), r.double(o, "z"))
            }
            "torus" -> {
                r.requireOnlyKeys(o, "majorRadius", "minorRadius", "x", "y", "z", "dirX", "dirY", "dirZ")
                TorusFeature(
                    r.double(o, "majorRadius"),
                    r.double(o, "minorRadius"),
                    r.double(o, "x"),
                    r.double(o, "y"),
                    r.double(o, "z"),
                    r.double(o, "dirX"),
                    r.double(o, "dirY"),
                    r.double(o, "dirZ"),
                )
            }
            "helix" -> {
                r.requireOnlyKeys(o, "radius", "pitch", "height", "x", "y", "z", "dirX", "dirY", "dirZ", "leftHanded")
                HelixFeature(
                    r.double(o, "radius"),
                    r.double(o, "pitch"),
                    r.double(o, "height"),
                    r.double(o, "x"),
                    r.double(o, "y"),
                    r.double(o, "z"),
                    r.double(o, "dirX"),
                    r.double(o, "dirY"),
                    r.double(o, "dirZ"),
                    r.boolean(o, "leftHanded"),
                )
            }
            "bspline-surface" -> {
                r.requireOnlyKeys(o, "controlPoints", "degreeU", "degreeV", "weights", "uKnots", "vKnots")
                BsplineSurfaceFeature(
                    r.point3Rows(o, "controlPoints"),
                    r.int(o, "degreeU"),
                    r.int(o, "degreeV"),
                    if (r.isNull(o, "weights")) null else r.doubleRows(o, "weights"),
                    r.knotsOrNull(o, "uKnots"),
                    r.knotsOrNull(o, "vKnots"),
                )
            }
            "cylinder" -> {
                r.requireOnlyKeys(o, "radius", "height", "x", "y", "z", "dirX", "dirY", "dirZ")
                CylinderFeature(
                    r.double(o, "radius"),
                    r.double(o, "height"),
                    r.double(o, "x"),
                    r.double(o, "y"),
                    r.double(o, "z"),
                    r.double(o, "dirX"),
                    r.double(o, "dirY"),
                    r.double(o, "dirZ"),
                )
            }
            "revolve" -> {
                r.requireOnlyKeys(o, "profile", "angleDegrees", "axis")
                RevolveFeature(
                    ValueDecoder.points(o, "profile", r),
                    r.double(o, "angleDegrees"),
                    ValueDecoder.revolveAxis(o, "axis", r),
                )
            }
            "translate" -> {
                r.requireOnlyKeys(o, "baseIndex", "dx", "dy", "dz")
                TranslateFeature(r.int(o, "baseIndex"), r.double(o, "dx"), r.double(o, "dy"), r.double(o, "dz"))
            }
            "mirror" -> {
                r.requireOnlyKeys(o, "baseIndex", "originX", "originY", "originZ", "normalX", "normalY", "normalZ")
                MirrorFeature(
                    r.int(o, "baseIndex"),
                    r.double(o, "originX"),
                    r.double(o, "originY"),
                    r.double(o, "originZ"),
                    r.double(o, "normalX"),
                    r.double(o, "normalY"),
                    r.double(o, "normalZ"),
                )
            }
            "scale" -> {
                r.requireOnlyKeys(o, "baseIndex", "factor", "aboutX", "aboutY", "aboutZ")
                ScaleFeature(
                    r.int(o, "baseIndex"),
                    r.double(o, "factor"),
                    r.double(o, "aboutX"),
                    r.double(o, "aboutY"),
                    r.double(o, "aboutZ"),
                )
            }
            "boolean" -> {
                r.requireOnlyKeys(o, "operation", "leftIndex", "rightIndex")
                BooleanFeature(
                    Enums.operation.decode(r.string(o, "operation"), r, "operation"),
                    r.int(o, "leftIndex"),
                    r.int(o, "rightIndex"),
                )
            }
            "hole" -> {
                r.requireOnlyKeys(o, "baseIndex", "diameter", "depth", "x", "y", "z", "dirX", "dirY", "dirZ")
                HoleFeature(
                    r.int(o, "baseIndex"),
                    r.double(o, "diameter"),
                    r.double(o, "depth"),
                    r.double(o, "x"),
                    r.double(o, "y"),
                    r.double(o, "z"),
                    r.double(o, "dirX"),
                    r.double(o, "dirY"),
                    r.double(o, "dirZ"),
                )
            }
            "chamfer" -> {
                r.requireOnlyKeys(o, "baseIndex", "edgeIndices", "distance")
                ChamferFeature(r.int(o, "baseIndex"), r.ints(o, "edgeIndices"), r.double(o, "distance"))
            }
            "extrude-region" -> {
                r.requireOnlyKeys(o, "region", "height")
                ExtrudeRegionFeature(ValueDecoder.region(o, "region", r), r.double(o, "height"))
            }
            "revolve-region" -> {
                r.requireOnlyKeys(o, "region", "angleDegrees", "axis")
                RevolveRegionFeature(
                    ValueDecoder.region(o, "region", r),
                    r.double(o, "angleDegrees"),
                    ValueDecoder.revolveAxis(o, "axis", r),
                )
            }
            "extrude-regions" -> {
                r.requireOnlyKeys(o, "regions", "height")
                ExtrudeRegionsFeature(ValueDecoder.regions(o, "regions", r), r.double(o, "height"))
            }
            "revolve-regions" -> {
                r.requireOnlyKeys(o, "regions", "angleDegrees", "axis")
                RevolveRegionsFeature(
                    ValueDecoder.regions(o, "regions", r),
                    r.double(o, "angleDegrees"),
                    ValueDecoder.revolveAxis(o, "axis", r),
                )
            }
            "selected-fillet" -> {
                r.requireOnlyKeys(o, "baseIndex", "edges", "radius")
                SelectedFilletFeature(r.int(o, "baseIndex"), edgeReference(o, "edges", r), r.double(o, "radius"))
            }
            "selected-chamfer" -> {
                r.requireOnlyKeys(o, "baseIndex", "edges", "distance")
                SelectedChamferFeature(r.int(o, "baseIndex"), edgeReference(o, "edges", r), r.double(o, "distance"))
            }
            "shell" -> {
                r.requireOnlyKeys(o, "baseIndex", "openFaces", "thickness", "direction")
                ShellFeature(
                    r.int(o, "baseIndex"),
                    faceReference(o, "openFaces", r),
                    r.double(o, "thickness"),
                    Enums.shell.decode(r.string(o, "direction"), r, "direction"),
                )
            }
            "pocket" -> {
                r.requireOnlyKeys(o, "baseIndex", "face", "profile", "depth", "boundary")
                PocketFeature(
                    r.int(o, "baseIndex"),
                    faceReference(o, "face", r),
                    ValueDecoder.pocketProfile(o, "profile", r),
                    ValueDecoder.pocketDepth(o, "depth", r),
                    Enums.boundary.decode(r.string(o, "boundary"), r, "boundary"),
                )
            }
            "draft" -> {
                r.requireOnlyKeys(o, "baseIndex", "faces", "angleDegrees", "neutralPlane")
                DraftFeature(
                    r.int(o, "baseIndex"),
                    faceReference(o, "faces", r),
                    r.double(o, "angleDegrees"),
                    ValueDecoder.neutralPlane(o, "neutralPlane", r),
                )
            }
            "thicken" -> {
                r.requireOnlyKeys(o, "baseIndex", "faces", "distance")
                ThickenFeature(r.int(o, "baseIndex"), faceReference(o, "faces", r), r.double(o, "distance"))
            }
            "recess" -> {
                r.requireOnlyKeys(o, "baseIndex", "faces", "depth")
                RecessFeature(r.int(o, "baseIndex"), faceReference(o, "faces", r), r.double(o, "depth"))
            }
            else -> {
                val codec =
                    codecs.find(k)
                        ?: r.fail(UNKNOWN_KIND, "unknown feature kind ${quoteInput(k)}", "kind")
                val body = JsonObject(o.filterKeys { it != "kind" })
                r.guard { codec.decodeFeature(body, r) }
            }
        }

    private fun edgeReference(
        parent: JsonObject,
        key: String,
        parentReader: HistoryValueReader,
    ): EdgeReference {
        val o = parentReader.obj(parent, key)
        val r = parentReader.at(key)
        return when (val k = ValueDecoder.kind(o, r)) {
            "select-edges" -> {
                r.requireOnlyKeys(o, "selector", "expected", "tolerance")
                SelectEdges(
                    SelectorDecoder.edge(o, "selector", r),
                    r.intOrNull(o, "expected"),
                    ValueDecoder.tolerance(o, "tolerance", r),
                )
            }
            "tracked-edges" -> {
                r.requireOnlyKeys(o, "sourceIndex", "selector", "expected", "tolerance")
                TrackedEdges(
                    r.int(o, "sourceIndex"),
                    SelectorDecoder.edge(o, "selector", r),
                    r.intOrNull(o, "expected"),
                    ValueDecoder.tolerance(o, "tolerance", r),
                )
            }
            "generated-edges" -> {
                r.requireOnlyKeys(o, "featureIndex", "sources", "role", "expected", "within", "tolerance")
                GeneratedEdges(
                    r.int(o, "featureIndex"),
                    r.objects(o, "sources", ::source),
                    Enums.role.decode(r.string(o, "role"), r, "role"),
                    r.intOrNull(o, "expected"),
                    SelectorDecoder.edgeOrNull(o, "within", r),
                    ValueDecoder.tolerance(o, "tolerance", r),
                )
            }
            else -> r.fail(UNKNOWN_KIND, "unknown edge reference kind ${quoteInput(k)}", "kind")
        }
    }

    private fun faceReference(
        parent: JsonObject,
        key: String,
        parentReader: HistoryValueReader,
    ): FaceReference {
        val o = parentReader.obj(parent, key)
        val r = parentReader.at(key)
        return when (val k = ValueDecoder.kind(o, r)) {
            "select-faces" -> {
                r.requireOnlyKeys(o, "selector", "expected", "tolerance")
                SelectFaces(
                    SelectorDecoder.face(o, "selector", r),
                    r.intOrNull(o, "expected"),
                    ValueDecoder.tolerance(o, "tolerance", r),
                )
            }
            "face-indices" -> {
                r.requireOnlyKeys(o, "indices")
                FaceIndices(r.ints(o, "indices"))
            }
            "generated-faces" -> {
                r.requireOnlyKeys(o, "featureIndex", "sources", "role", "expected", "within", "tolerance")
                GeneratedFaces(
                    r.int(o, "featureIndex"),
                    r.objects(o, "sources", ::source),
                    Enums.role.decode(r.string(o, "role"), r, "role"),
                    r.intOrNull(o, "expected"),
                    SelectorDecoder.faceOrNull(o, "within", r),
                    ValueDecoder.tolerance(o, "tolerance", r),
                )
            }
            else -> r.fail(UNKNOWN_KIND, "unknown face reference kind ${quoteInput(k)}", "kind")
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun source(
        o: JsonObject,
        r: HistoryValueReader,
    ): GenerationSource =
        when (val k = ValueDecoder.kind(o, r)) {
            "profile-vertex" -> {
                r.requireOnlyKeys(o, "index")
                ProfileVertex(r.int(o, "index"))
            }
            "profile-edge" -> {
                r.requireOnlyKeys(o, "index")
                ProfileEdge(r.int(o, "index"))
            }
            "region-vertex" -> {
                r.requireOnlyKeys(o, "loop", "segment")
                RegionVertex(r.int(o, "loop"), r.int(o, "segment"))
            }
            "region-edge" -> {
                r.requireOnlyKeys(o, "loop", "segment")
                RegionEdge(r.int(o, "loop"), r.int(o, "segment"))
            }
            "multi-region-vertex" -> {
                r.requireOnlyKeys(o, "region", "loop", "segment")
                MultiRegionVertex(r.int(o, "region"), r.int(o, "loop"), r.int(o, "segment"))
            }
            "multi-region-edge" -> {
                r.requireOnlyKeys(o, "region", "loop", "segment")
                MultiRegionEdge(r.int(o, "region"), r.int(o, "loop"), r.int(o, "segment"))
            }
            "loft-vertex" -> {
                r.requireOnlyKeys(o, "section", "segment")
                LoftVertex(r.int(o, "section"), r.int(o, "segment"))
            }
            "loft-edge" -> {
                r.requireOnlyKeys(o, "section", "segment")
                LoftEdge(r.int(o, "section"), r.int(o, "segment"))
            }
            "point-at" -> {
                r.requireOnlyKeys(o, "x", "y")
                PointAt(r.double(o, "x"), r.double(o, "y"))
            }
            "segment-at" -> {
                r.requireOnlyKeys(o, "startX", "startY", "endX", "endY")
                SegmentAt(r.double(o, "startX"), r.double(o, "startY"), r.double(o, "endX"), r.double(o, "endY"))
            }
            "operand-edges" -> {
                r.requireOnlyKeys(o, "operand", "selector")
                OperandEdges(r.int(o, "operand"), SelectorDecoder.edge(o, "selector", r))
            }
            "operand-faces" -> {
                r.requireOnlyKeys(o, "operand", "selector")
                OperandFaces(r.int(o, "operand"), SelectorDecoder.face(o, "selector", r))
            }
            "blended-edges" -> noFields(o, r, BlendedEdges)
            "boolean-section" -> noFields(o, r, BooleanSection)
            "hole-wall" -> noFields(o, r, HoleWall)
            "shell-inner-edges" -> {
                r.requireOnlyKeys(o, "selector")
                ShellInnerEdges(SelectorDecoder.edge(o, "selector", r))
            }
            "shell-inner-faces" -> {
                r.requireOnlyKeys(o, "selector")
                ShellInnerFaces(SelectorDecoder.face(o, "selector", r))
            }
            "shell-offset-edges" -> {
                r.requireOnlyKeys(o, "selector")
                ShellOffsetEdges(SelectorDecoder.edge(o, "selector", r))
            }
            "shell-offset-faces" -> {
                r.requireOnlyKeys(o, "selector")
                ShellOffsetFaces(SelectorDecoder.face(o, "selector", r))
            }
            "pocket-corner" -> {
                r.requireOnlyKeys(o, "index")
                val index = r.int(o, "index")
                r.guard("index") { PocketCorner(index) }
            }
            "pocket-wall" -> {
                r.requireOnlyKeys(o, "index")
                val index = r.int(o, "index")
                r.guard("index") { PocketWall(index) }
            }
            else -> {
                val codec =
                    codecs.find(k)
                        ?: r.fail(UNKNOWN_KIND, "unknown generation source kind ${quoteInput(k)}", "kind")
                val body = JsonObject(o.filterKeys { it != "kind" })
                r.guard { codec.decodeSource(body, r) }
            }
        }

    private fun <T : GenerationSource> noFields(
        o: JsonObject,
        r: HistoryValueReader,
        value: T,
    ): T {
        r.requireOnlyKeys(o)
        return value
    }
}
