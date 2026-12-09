package dev.kstep.geometry.feature.io

import dev.kstep.geometry.feature.io.FeatureHistoryFormatErrorKind.UNKNOWN_KIND
import dev.kstep.geometry.feature.io.ValueEncoder.direction
import dev.kstep.geometry.feature.io.ValueEncoder.obj
import dev.kstep.geometry.feature.io.ValueEncoder.optDouble
import dev.kstep.geometry.feature.io.ValueEncoder.point3
import dev.kstep.geometry.select.AllEdgesSelector
import dev.kstep.geometry.select.AllFacesSelector
import dev.kstep.geometry.select.AllVerticesSelector
import dev.kstep.geometry.select.AndSelector
import dev.kstep.geometry.select.EdgeExtremeSelector
import dev.kstep.geometry.select.EdgeLengthSelector
import dev.kstep.geometry.select.EdgeSelector
import dev.kstep.geometry.select.EdgeTypeSelector
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.EdgesAtVertexSelector
import dev.kstep.geometry.select.EdgesOfFaceSelector
import dev.kstep.geometry.select.FaceAndSelector
import dev.kstep.geometry.select.FaceExtremeSelector
import dev.kstep.geometry.select.FaceMinusSelector
import dev.kstep.geometry.select.FaceNormalSelector
import dev.kstep.geometry.select.FaceOrSelector
import dev.kstep.geometry.select.FaceSelector
import dev.kstep.geometry.select.FaceTypeSelector
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.MinusSelector
import dev.kstep.geometry.select.NearestEdgeSelector
import dev.kstep.geometry.select.NearestFaceSelector
import dev.kstep.geometry.select.NearestVertexSelector
import dev.kstep.geometry.select.OrSelector
import dev.kstep.geometry.select.ParallelToSelector
import dev.kstep.geometry.select.SeamEdgesSelector
import dev.kstep.geometry.select.SelectorTree
import dev.kstep.geometry.select.VertexAndSelector
import dev.kstep.geometry.select.VertexExtremeSelector
import dev.kstep.geometry.select.VertexMinusSelector
import dev.kstep.geometry.select.VertexOrSelector
import dev.kstep.geometry.select.VertexSelector
import dev.kstep.geometry.select.Vertices
import dev.kstep.geometry.select.VerticesOfEdgeSelector
import dev.kstep.geometry.select.and
import dev.kstep.geometry.select.minus
import dev.kstep.geometry.select.or
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put

/** Writes edge, face and vertex selector trees. Exhaustive `when` without `else`: a new selector breaks the build. */
internal object SelectorEncoder {
    private fun orNull(sel: EdgeSelector?): JsonElement = if (sel == null) JsonNull else edge(sel)

    fun edge(s: EdgeSelector): JsonObject =
        when (s) {
            AllEdgesSelector -> obj("all-edges") {}
            is ParallelToSelector -> obj("parallel-to") { put("direction", direction(s.direction)) }
            is EdgeTypeSelector ->
                obj("edge-type") {
                    put("edgeKind", Enums.edgeKind.encode(s.kind))
                    put("radius", optDouble(s.radius))
                }
            is EdgeExtremeSelector ->
                obj("edge-extreme") {
                    put("direction", direction(s.direction))
                    put("max", s.max)
                }
            is EdgesOfFaceSelector -> obj("edges-of-face") { put("face", face(s.face)) }
            is EdgeLengthSelector -> obj("edge-length") { put("longest", s.longest) }
            SeamEdgesSelector -> obj("seam-edges") {}
            is AndSelector ->
                obj("and") {
                    put("left", edge(s.left))
                    put("right", edge(s.right))
                }
            is OrSelector ->
                obj("or") {
                    put("left", edge(s.left))
                    put("right", edge(s.right))
                }
            is MinusSelector ->
                obj("minus") {
                    put("left", edge(s.left))
                    put("right", edge(s.right))
                }
            is NearestEdgeSelector ->
                obj("nearest-edge") {
                    put("point", point3(s.point))
                    put("within", orNull(s.within))
                }
            is EdgesAtVertexSelector -> obj("edges-at-vertex") { put("vertex", vertex(s.vertex)) }
        }

    fun face(s: FaceSelector): JsonObject =
        when (s) {
            AllFacesSelector -> obj("all-faces") {}
            is NearestFaceSelector ->
                obj("nearest-face") {
                    put("point", point3(s.point))
                    put("within", if (s.within == null) JsonNull else face(s.within))
                }
            is FaceAndSelector ->
                obj("face-and") {
                    put("left", face(s.left))
                    put("right", face(s.right))
                }
            is FaceOrSelector ->
                obj("face-or") {
                    put("left", face(s.left))
                    put("right", face(s.right))
                }
            is FaceMinusSelector ->
                obj("face-minus") {
                    put("left", face(s.left))
                    put("right", face(s.right))
                }
            is FaceNormalSelector -> obj("face-normal") { put("direction", direction(s.direction)) }
            is FaceExtremeSelector ->
                obj("face-extreme") {
                    put("direction", direction(s.direction))
                    put("max", s.max)
                }
            is FaceTypeSelector ->
                obj("face-type") {
                    put("faceKind", Enums.faceKind.encode(s.kind))
                    put("radius", optDouble(s.radius))
                }
        }

    fun vertex(s: VertexSelector): JsonObject =
        when (s) {
            AllVerticesSelector -> obj("all-vertices") {}
            is VertexExtremeSelector ->
                obj("vertex-extreme") {
                    put("direction", direction(s.direction))
                    put("max", s.max)
                }
            is NearestVertexSelector ->
                obj("nearest-vertex") {
                    put("point", point3(s.point))
                    put("within", if (s.within == null) JsonNull else vertex(s.within))
                }
            is VerticesOfEdgeSelector -> obj("vertices-of-edge") { put("edge", edge(s.edge)) }
            is VertexAndSelector ->
                obj("vertex-and") {
                    put("left", vertex(s.left))
                    put("right", vertex(s.right))
                }
            is VertexOrSelector ->
                obj("vertex-or") {
                    put("left", vertex(s.left))
                    put("right", vertex(s.right))
                }
            is VertexMinusSelector ->
                obj("vertex-minus") {
                    put("left", vertex(s.left))
                    put("right", vertex(s.right))
                }
        }
}

/** Reads selector trees through the public factories, then bounds the result with [SelectorTree.validate]. */
internal object SelectorDecoder {
    fun edge(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): EdgeSelector = edge(r.obj(parent, key), r.at(key)).also { validate(it, r.at(key)) }

    fun edgeOrNull(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): EdgeSelector? = if (r.isNull(parent, key)) null else edge(parent, key, r)

    fun face(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): FaceSelector = face(r.obj(parent, key), r.at(key)).also { validate(it, r.at(key)) }

    fun faceOrNull(
        parent: JsonObject,
        key: String,
        r: HistoryValueReader,
    ): FaceSelector? = if (r.isNull(parent, key)) null else face(parent, key, r)

    private fun validate(
        root: Any,
        r: HistoryValueReader,
    ) = r.guard { SelectorTree.validate(root) }

    private fun edge(
        o: JsonObject,
        r: HistoryValueReader,
    ): EdgeSelector =
        when (val k = ValueDecoder.kind(o, r)) {
            "all-edges" -> none(o, r) { Edges.all() }
            "parallel-to" -> {
                r.requireOnlyKeys(o, "direction")
                Edges.parallelTo(ValueDecoder.direction(o, "direction", r))
            }
            "edge-type" -> {
                r.requireOnlyKeys(o, "edgeKind", "radius")
                val kind = Enums.edgeKind.decode(r.string(o, "edgeKind"), r, "edgeKind")
                val radius = r.doubleOrNull(o, "radius")
                r.guard { Edges.ofType(kind, radius) }
            }
            "edge-extreme" -> {
                r.requireOnlyKeys(o, "direction", "max")
                val d = ValueDecoder.direction(o, "direction", r)
                if (r.boolean(o, "max")) Edges.atMax(d) else Edges.atMin(d)
            }
            "edges-of-face" -> {
                r.requireOnlyKeys(o, "face")
                Edges.ofFace(face(r.obj(o, "face"), r.at("face")))
            }
            "edge-length" -> {
                r.requireOnlyKeys(o, "longest")
                if (r.boolean(o, "longest")) Edges.longest() else Edges.shortest()
            }
            "seam-edges" -> none(o, r) { Edges.seams() }
            "and" -> binary(o, r) { a, b -> a and b }
            "or" -> binary(o, r) { a, b -> a or b }
            "minus" -> binary(o, r) { a, b -> a minus b }
            "nearest-edge" -> {
                r.requireOnlyKeys(o, "point", "within")
                val point = ValueDecoder.point3(o, "point", r)
                val within = if (r.isNull(o, "within")) null else edge(r.obj(o, "within"), r.at("within"))
                r.guard { Edges.nearest(point, within) }
            }
            "edges-at-vertex" -> {
                r.requireOnlyKeys(o, "vertex")
                Edges.atVertex(vertex(r.obj(o, "vertex"), r.at("vertex")))
            }
            else -> r.fail(UNKNOWN_KIND, "unknown edge selector kind ${quoteInput(k)}", "kind")
        }

    private fun face(
        o: JsonObject,
        r: HistoryValueReader,
    ): FaceSelector =
        when (val k = ValueDecoder.kind(o, r)) {
            "all-faces" -> none(o, r) { Faces.all() }
            "nearest-face" -> {
                r.requireOnlyKeys(o, "point", "within")
                val point = ValueDecoder.point3(o, "point", r)
                val within = if (r.isNull(o, "within")) null else face(r.obj(o, "within"), r.at("within"))
                r.guard { Faces.nearest(point, within) }
            }
            "face-and" -> faceBinary(o, r) { a, b -> a and b }
            "face-or" -> faceBinary(o, r) { a, b -> a or b }
            "face-minus" -> faceBinary(o, r) { a, b -> a minus b }
            "face-normal" -> {
                r.requireOnlyKeys(o, "direction")
                Faces.normal(ValueDecoder.direction(o, "direction", r))
            }
            "face-extreme" -> {
                r.requireOnlyKeys(o, "direction", "max")
                val d = ValueDecoder.direction(o, "direction", r)
                if (r.boolean(o, "max")) Faces.atMax(d) else Faces.atMin(d)
            }
            "face-type" -> {
                r.requireOnlyKeys(o, "faceKind", "radius")
                val kind = Enums.faceKind.decode(r.string(o, "faceKind"), r, "faceKind")
                val radius = r.doubleOrNull(o, "radius")
                r.guard { Faces.ofType(kind, radius) }
            }
            else -> r.fail(UNKNOWN_KIND, "unknown face selector kind ${quoteInput(k)}", "kind")
        }

    private fun vertex(
        o: JsonObject,
        r: HistoryValueReader,
    ): VertexSelector =
        when (val k = ValueDecoder.kind(o, r)) {
            "all-vertices" -> none(o, r) { Vertices.all() }
            "vertex-extreme" -> {
                r.requireOnlyKeys(o, "direction", "max")
                val d = ValueDecoder.direction(o, "direction", r)
                if (r.boolean(o, "max")) Vertices.atMax(d) else Vertices.atMin(d)
            }
            "nearest-vertex" -> {
                r.requireOnlyKeys(o, "point", "within")
                val point = ValueDecoder.point3(o, "point", r)
                val within = if (r.isNull(o, "within")) null else vertex(r.obj(o, "within"), r.at("within"))
                r.guard { Vertices.nearest(point, within) }
            }
            "vertices-of-edge" -> {
                r.requireOnlyKeys(o, "edge")
                Vertices.ofEdge(edge(r.obj(o, "edge"), r.at("edge")))
            }
            "vertex-and" -> vertexBinary(o, r) { a, b -> a and b }
            "vertex-or" -> vertexBinary(o, r) { a, b -> a or b }
            "vertex-minus" -> vertexBinary(o, r) { a, b -> a minus b }
            else -> r.fail(UNKNOWN_KIND, "unknown vertex selector kind ${quoteInput(k)}", "kind")
        }

    private fun <T> none(
        o: JsonObject,
        r: HistoryValueReader,
        make: () -> T,
    ): T {
        r.requireOnlyKeys(o)
        return make()
    }

    private fun binary(
        o: JsonObject,
        r: HistoryValueReader,
        make: (EdgeSelector, EdgeSelector) -> EdgeSelector,
    ): EdgeSelector {
        r.requireOnlyKeys(o, "left", "right")
        return make(edge(r.obj(o, "left"), r.at("left")), edge(r.obj(o, "right"), r.at("right")))
    }

    private fun faceBinary(
        o: JsonObject,
        r: HistoryValueReader,
        make: (FaceSelector, FaceSelector) -> FaceSelector,
    ): FaceSelector {
        r.requireOnlyKeys(o, "left", "right")
        return make(face(r.obj(o, "left"), r.at("left")), face(r.obj(o, "right"), r.at("right")))
    }

    private fun vertexBinary(
        o: JsonObject,
        r: HistoryValueReader,
        make: (VertexSelector, VertexSelector) -> VertexSelector,
    ): VertexSelector {
        r.requireOnlyKeys(o, "left", "right")
        return make(vertex(r.obj(o, "left"), r.at("left")), vertex(r.obj(o, "right"), r.at("right")))
    }
}
