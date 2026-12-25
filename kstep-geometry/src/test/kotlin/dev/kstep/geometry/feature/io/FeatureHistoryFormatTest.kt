package dev.kstep.geometry.feature.io

import dev.kstep.geometry.BlendedEdges
import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.BooleanSection
import dev.kstep.geometry.BsplineKnots
import dev.kstep.geometry.ExternalGenerationSource
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.HoleWall
import dev.kstep.geometry.LoftEdge
import dev.kstep.geometry.LoftSection
import dev.kstep.geometry.LoftVertex
import dev.kstep.geometry.MultiRegionEdge
import dev.kstep.geometry.MultiRegionVertex
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OperandEdges
import dev.kstep.geometry.OperandFaces
import dev.kstep.geometry.PathSegment
import dev.kstep.geometry.PocketBoundary
import dev.kstep.geometry.PocketCorner
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.PocketWall
import dev.kstep.geometry.PointAt
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.ProfileVertex
import dev.kstep.geometry.RegionEdge
import dev.kstep.geometry.RegionVertex
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.RevolveAxisLine
import dev.kstep.geometry.SegmentAt
import dev.kstep.geometry.ShellDirection
import dev.kstep.geometry.ShellInnerEdges
import dev.kstep.geometry.ShellInnerFaces
import dev.kstep.geometry.ShellOffsetEdges
import dev.kstep.geometry.ShellOffsetFaces
import dev.kstep.geometry.SweepPath
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.BsplineSurfaceFeature
import dev.kstep.geometry.feature.ChamferFeature
import dev.kstep.geometry.feature.ConeFeature
import dev.kstep.geometry.feature.CylinderFeature
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.ExternalRootFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.ExtrudeRegionFeature
import dev.kstep.geometry.feature.ExtrudeRegionsFeature
import dev.kstep.geometry.feature.FaceIndices
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.GeneratedEdges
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
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.SelectionTolerance
import dev.kstep.geometry.select.Vertices
import dev.kstep.geometry.select.and
import dev.kstep.geometry.select.minus
import dev.kstep.geometry.select.or
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Welle G10a (ADR-0117): the feature-history JSON format, OCCT-free. */
class FeatureHistoryFormatTest :
    StringSpec({
        val table = CodecTable(emptyList())
        val enc = FeatureEncoder(table)
        val dec = FeatureDecoder(table)

        fun roundTrip(f: Feature): Feature = dec.feature(enc.feature(f), HistoryValueReader("/features/0"))

        val z = Direction3.Z
        val edgeSelectors =
            listOf(
                Edges.all(),
                Edges.parallelTo(Direction3(1.0, 1.0, 0.0)),
                Edges.ofType(EdgeKind.LINE),
                Edges.ofType(EdgeKind.CIRCLE, 2.5),
                Edges.ofType(EdgeKind.OTHER),
                Edges.atMax(z),
                Edges.atMin(Direction3.NEG_X),
                Edges.ofFace(Faces.atMax(z)),
                Edges.longest(),
                Edges.shortest(),
                Edges.seams(),
                Edges.all() and Edges.longest(),
                Edges.all() or Edges.seams(),
                Edges.all() minus Edges.longest(),
                Edges.nearest(Point3(1.0, 2.0, 3.0)),
                Edges.nearest(Point3(1.0, 2.0, 3.0), Edges.atMax(z)),
                Edges.atVertex(Vertices.atMax(z)),
            )
        val faceSelectors =
            listOf(
                Faces.all(),
                Faces.nearest(Point3(0.5, 0.0, -0.0)),
                Faces.nearest(Point3(0.5, 0.0, 1.0), Faces.all()),
                Faces.all() and Faces.atMax(z),
                Faces.all() or Faces.atMin(z),
                Faces.all() minus Faces.normal(z),
                Faces.normal(Direction3(0.0, 1.0, 1.0)),
                Faces.atMax(z),
                Faces.atMin(z),
                Faces.ofType(FaceKind.PLANE),
                Faces.ofType(FaceKind.CYLINDER, 4.0),
                Faces.ofType(FaceKind.OTHER),
            )
        val vertexSelectors =
            listOf(
                Vertices.all(),
                Vertices.atMax(z),
                Vertices.atMin(z),
                Vertices.nearest(Point3(1.0, 1.0, 1.0)),
                Vertices.nearest(Point3(1.0, 1.0, 1.0), Vertices.all()),
                Vertices.ofEdge(Edges.longest()),
                Vertices.all() and Vertices.atMax(z),
                Vertices.all() or Vertices.atMax(z),
                Vertices.all() minus Vertices.atMax(z),
            )
        val loop =
            ProfileLoop(
                listOf(
                    ProfileSegment.Line(ProfilePoint(0.0, 0.0), ProfilePoint(4.0, 0.0)),
                    ProfileSegment.Arc(ProfilePoint(4.0, 0.0), ProfilePoint(5.0, 1.0), ProfilePoint(4.0, 2.0)),
                    ProfileSegment.Line(ProfilePoint(4.0, 2.0), ProfilePoint(0.0, 0.0)),
                ),
            )
        val circle = ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(1.0, 1.0), 0.5)))
        val region = ProfileRegion(loop, listOf(circle))
        val path =
            SweepPath(
                Point3(0.0, 0.0, 0.0),
                listOf(
                    PathSegment.Line(Point3(0.0, 0.0, 5.0)),
                    PathSegment.Arc(Point3(1.0, 0.0, 6.0), Point3(2.0, 0.0, 5.0)),
                ),
            )
        val tol = SelectionTolerance(1e-4, 1e-5)
        val sources: List<GenerationSource> =
            listOf(
                ProfileVertex(2),
                ProfileEdge(3),
                RegionVertex(1, 2),
                RegionEdge(0, 1),
                MultiRegionVertex(1, 0, 2),
                MultiRegionEdge(2, 1, 0),
                LoftVertex(1, 2),
                LoftEdge(0, 1),
                PointAt(1.5, -2.5),
                SegmentAt(0.0, 1.0, 2.0, 3.0),
                OperandEdges(1, Edges.longest()),
                OperandFaces(0, Faces.atMax(z)),
                BlendedEdges,
                BooleanSection,
                HoleWall,
                ShellInnerEdges(Edges.all()),
                ShellInnerFaces(Faces.all()),
                ShellOffsetEdges(Edges.seams()),
                ShellOffsetFaces(Faces.atMin(z)),
                PocketCorner(3),
                PocketWall(4),
            )
        val features: List<Feature> =
            listOf(
                BoxFeature(40.0, 30.0, 20.0),
                ExtrudeFeature(listOf(ProfilePoint(0.0, 0.0), ProfilePoint(4.0, 0.0), ProfilePoint(0.0, 3.0)), 7.0),
                FilletFeature(0, listOf(0, 3, 5), 1.5),
                SweepRegionFeature(region, path),
                LoftFeature(listOf(LoftSection(loop, 0.0), LoftSection(circle, 5.0)), ruled = true),
                ConeFeature(3.0, 1.0, 5.0, 1.0, 2.0, 3.0, 0.0, 1.0, 0.0),
                SphereFeature(2.5, 1.0, 1.0, 1.0),
                TorusFeature(10.0, 2.0, 1.0, 2.0, 3.0, 0.0, 1.0, 0.0),
                HelixFeature(5.0, 2.0, 10.0, 1.0, 2.0, 3.0, 0.0, 1.0, 0.0, true),
                HelixFeature(1.5, 0.5, 20.0),
                BsplineSurfaceFeature(
                    listOf(
                        listOf(Point3(0.0, 0.0, 0.0), Point3(0.0, 1.0, 0.5)),
                        listOf(Point3(1.0, 0.0, 0.5), Point3(1.0, 1.0, 0.0)),
                    ),
                    1,
                    1,
                ),
                BsplineSurfaceFeature(
                    List(3) { i -> List(4) { j -> Point3(i.toDouble(), j.toDouble(), 0.5 * i * j) } },
                    2,
                    3,
                    List(3) { i -> List(4) { j -> 1.0 + 0.25 * i + 0.5 * j } },
                    BsplineKnots(listOf(0.0, 1.0), listOf(3, 3)),
                    BsplineKnots(listOf(0.0, 2.5), listOf(4, 4)),
                ),
                CylinderFeature(2.0, 6.0, 1.0, 2.0, 3.0, 1.0, 0.0, 0.0),
                RevolveFeature(
                    listOf(ProfilePoint(1.0, 0.0), ProfilePoint(2.0, 0.0), ProfilePoint(2.0, 3.0)),
                    180.0,
                    RevolveAxis.X,
                ),
                RevolveFeature(listOf(ProfilePoint(1.0, 0.0)), 90.0, RevolveAxisLine(1.0, 2.0, 0.0, 1.0)),
                TranslateFeature(0, 1.0, -2.0, 3.0),
                MirrorFeature(0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0),
                ScaleFeature(0, 2.0, 1.0, 1.0, 1.0),
                BooleanFeature(BooleanOperation.UNION, 0, 1),
                BooleanFeature(BooleanOperation.CUT, 0, 1),
                BooleanFeature(BooleanOperation.COMMON, 0, 1),
                HoleFeature(0, 4.0, 10.0, 1.0, 2.0, 3.0, 0.0, 0.0, -1.0),
                ChamferFeature(0, listOf(1, 2), 0.5),
                ExtrudeRegionFeature(region, 3.0),
                RevolveRegionFeature(region, 270.0, RevolveAxis.Y),
                ExtrudeRegionsFeature(listOf(region, ProfileRegion(circle)), 3.0),
                RevolveRegionsFeature(listOf(region), 360.0, RevolveAxisLine(0.0, 0.0, 1.0, 0.0)),
                SelectedFilletFeature(0, SelectEdges(Edges.all(), 12, tol), 1.0),
                SelectedFilletFeature(1, TrackedEdges(0, Edges.longest(), null, SelectionTolerance()), 1.0),
                SelectedChamferFeature(
                    1,
                    GeneratedEdges(0, sources, GeneratedRole.BOUNDARY, 4, Edges.atMax(z), tol),
                    0.5,
                ),
                SelectedChamferFeature(
                    1,
                    GeneratedEdges(0, emptyList(), GeneratedRole.SIDE, null, null, SelectionTolerance()),
                    0.5,
                ),
                ShellFeature(0, SelectFaces(Faces.atMax(z), 1, tol), 2.0, ShellDirection.OUTWARD),
                ShellFeature(0, FaceIndices(listOf(1, 2)), 2.0, ShellDirection.INWARD),
                PocketFeature(
                    0,
                    SelectFaces(Faces.atMax(z)),
                    PocketProfile.Rectangle(5.0, 4.0, 1.0, 1.0, 30.0),
                    PocketDepth.Blind(2.0),
                ),
                PocketFeature(0, FaceIndices(listOf(2)), PocketProfile.Circle(3.0, 0.5, 0.5), PocketDepth.Through),
                PocketFeature(
                    0,
                    FaceIndices(listOf(2)),
                    PocketProfile.Polygon(
                        listOf(ProfilePoint(0.0, 0.0), ProfilePoint(1.0, 0.0), ProfilePoint(0.0, 1.0)),
                    ),
                    PocketDepth.Blind(1.0),
                    PocketBoundary.OPEN,
                ),
                DraftFeature(0, SelectFaces(Faces.ofType(FaceKind.PLANE)), 3.0, NeutralPlane(Point3(0.0, 0.0, 0.0), z)),
                ThickenFeature(0, SelectFaces(Faces.atMax(z)), 1.0),
                RecessFeature(0, FaceIndices(listOf(0)), 1.0),
            )

        "every built-in feature kind round-trips through encode and decode" {
            features.forEach { roundTrip(it) shouldBe it }
            features.map { enc.feature(it)["kind"].toString().trim('"') }.toSet() shouldBe BuiltInKinds.features
        }

        "every generation source kind round-trips" {
            val kinds = HashSet<String>()
            sources.forEach { s ->
                val ref = SelectedFilletFeature(0, GeneratedEdges(0, listOf(s)), 1.0)
                roundTrip(ref) shouldBe ref
                kinds.add(
                    ((enc.feature(ref)["edges"] as JsonObject)["sources"] as kotlinx.serialization.json.JsonArray)
                        .let { (it[0] as JsonObject)["kind"].toString().trim('"') },
                )
            }
            kinds shouldBe BuiltInKinds.sources
        }

        "every edge, face and vertex selector variant round-trips" {
            edgeSelectors.forEach { s ->
                val f = SelectedFilletFeature(0, SelectEdges(s), 1.0)
                roundTrip(f) shouldBe f
            }
            faceSelectors.forEach { s ->
                val f = ShellFeature(0, SelectFaces(s), 1.0)
                roundTrip(f) shouldBe f
            }
            vertexSelectors.forEach { s ->
                val f = SelectedFilletFeature(0, SelectEdges(Edges.atVertex(s)), 1.0)
                roundTrip(f) shouldBe f
            }
        }

        "negative zero and awkward doubles survive bit for bit" {
            val f = BoxFeature(-0.0, 1.0 / 3.0, Double.MIN_VALUE)
            val back = roundTrip(f) as BoxFeature
            back.dx.toRawBits() shouldBe (-0.0).toRawBits()
            back.dy shouldBe 1.0 / 3.0
            back.dz shouldBe Double.MIN_VALUE
            roundTrip(BoxFeature(1e300, 1.0E-300, 123456789.12345679)) shouldBe
                BoxFeature(1e300, 1.0E-300, 123456789.12345679)
        }

        "a sequence encodes deterministically and re-encodes byte for byte" {
            val seq =
                FeatureSequence(
                    listOf(
                        BoxFeature(40.0, 30.0, 20.0),
                        TranslateFeature(0, 1.0, 2.0, 3.0),
                        SelectedFilletFeature(1, TrackedEdges(0, Edges.atMax(z), 4), 2.0),
                        ShellFeature(2, SelectFaces(Faces.atMax(z), 1), 1.0),
                    ),
                )
            val text = FeatureHistoryFormat.encode(seq)
            text shouldBe FeatureHistoryFormat.encode(seq)
            val back = FeatureHistoryFormat.decode(text)
            back shouldBe seq
            FeatureHistoryFormat.encode(back) shouldBe text
            text.startsWith("{\n    \"format\": \"kstep-feature-history\",\n    \"version\": 1,") shouldBe true
        }

        "defaults are written out, so old files do not depend on Kotlin defaults" {
            val text = FeatureHistoryFormat.encode(FeatureSequence(listOf(ConeFeature(2.0, 1.0, 3.0))))
            text.contains("\"dirZ\": 1.0") shouldBe true
            text.contains("\"dirX\": 0.0") shouldBe true
        }

        "an external feature needs a codec; with one it round-trips" {
            val seq = FeatureSequence(listOf(FakeExternal("a", 2.0)))
            val ex = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.encode(seq) }
            ex.kind shouldBe FeatureHistoryFormatErrorKind.UNREGISTERED_EXTERNAL
            ex.path.startsWith("/features/0") shouldBe true
            val text = FeatureHistoryFormat.encode(seq, listOf(FakeCodec))
            FeatureHistoryFormat.decode(text, listOf(FakeCodec)) shouldBe seq
            val missing = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.decode(text) }
            missing.kind shouldBe FeatureHistoryFormatErrorKind.UNKNOWN_KIND
            missing.path shouldBe "/features/0/kind"
        }

        "an external generation source goes through its codec" {
            val ref = SelectedFilletFeature(0, GeneratedEdges(0, listOf(FakeSource("p"))), 1.0)
            val seq = FeatureSequence(listOf(FakeExternal("a", 2.0), ref))
            val text = FeatureHistoryFormat.encode(seq, listOf(FakeCodec))
            FeatureHistoryFormat.decode(text, listOf(FakeCodec)) shouldBe seq
        }

        "codec kinds must be well-formed, distinct and not built in" {
            fun codec(k: String) =
                object : ExternalFeatureCodec {
                    override val kind = k

                    override fun encodeFeature(feature: ExternalRootFeature): JsonObject? = null

                    override fun decodeFeature(
                        body: JsonObject,
                        reader: HistoryValueReader,
                    ): ExternalRootFeature = error("unused")
                }
            val seq = FeatureSequence(listOf(BoxFeature(1.0, 1.0, 1.0)))
            shouldThrow<IllegalArgumentException> { FeatureHistoryFormat.encode(seq, listOf(codec("box"))) }
            shouldThrow<IllegalArgumentException> { FeatureHistoryFormat.encode(seq, listOf(codec("blended-edges"))) }
            shouldThrow<IllegalArgumentException> { FeatureHistoryFormat.encode(seq, listOf(codec("Bad Kind"))) }
            shouldThrow<IllegalArgumentException> { FeatureHistoryFormat.encode(seq, listOf(codec("x"), codec("x"))) }
        }

        "a codec body containing a kind key is rejected" {
            val bad =
                object : ExternalFeatureCodec {
                    override val kind = "bad"

                    override fun encodeFeature(feature: ExternalRootFeature): JsonObject? =
                        buildJsonObject { put("kind", "x") }

                    override fun decodeFeature(
                        body: JsonObject,
                        reader: HistoryValueReader,
                    ): ExternalRootFeature = error("unused")
                }
            val e =
                shouldThrow<FeatureHistoryFormatException> {
                    FeatureHistoryFormat.encode(FeatureSequence(listOf(FakeExternal("a", 1.0))), listOf(bad))
                }
            e.kind shouldBe FeatureHistoryFormatErrorKind.INVALID_VALUE
            e.path shouldBe "/features/0"
        }

        "encode rejects a structurally invalid sequence and non-finite values" {
            val forward = FeatureSequence(listOf(TranslateFeature(0, 1.0, 1.0, 1.0)))
            shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.encode(forward) }.kind shouldBe
                FeatureHistoryFormatErrorKind.INVALID_FEATURE
            val nan = FeatureSequence(listOf(BoxFeature(Double.NaN, 1.0, 1.0)))
            val ex = shouldThrow<FeatureHistoryFormatException> { FeatureHistoryFormat.encode(nan) }
            ex.kind shouldBe FeatureHistoryFormatErrorKind.NON_FINITE_NUMBER
            ex.path shouldBe "/features/0"
        }

        "every enum is covered by its table" {
            EdgeKind.entries.forEach { Enums.edgeKind.encode(it) }
            FaceKind.entries.forEach { Enums.faceKind.encode(it) }
            GeneratedRole.entries.forEach { Enums.role.encode(it) }
            BooleanOperation.entries.forEach { Enums.operation.encode(it) }
            ShellDirection.entries.forEach { Enums.shell.encode(it) }
            PocketBoundary.entries.forEach { Enums.boundary.encode(it) }
            RevolveAxis.entries.forEach { Enums.axis.encode(it) }
        }
    })

internal data class FakeExternal(
    override val label: String,
    val size: Double,
) : ExternalRootFeature {
    override val supportsGeneratedNaming: Boolean get() = true

    override fun buildShape(): OcctShape = error("not built in these tests")
}

internal data class FakeSource(
    val name: String,
) : ExternalGenerationSource {
    override val selectors: List<dev.kstep.geometry.select.GeometrySelector> get() = emptyList()
    override val description: String get() = "fake $name"
}

internal object FakeCodec : ExternalFeatureCodec {
    override val kind = "fake"

    override fun encodeFeature(feature: ExternalRootFeature): JsonObject? =
        (feature as? FakeExternal)?.let {
            buildJsonObject {
                put("label", it.label)
                put("size", HistoryValueWriter.number(it.size))
            }
        }

    override fun decodeFeature(
        body: JsonObject,
        reader: HistoryValueReader,
    ): ExternalRootFeature {
        reader.requireOnlyKeys(body, "label", "size")
        return FakeExternal(reader.string(body, "label"), reader.double(body, "size"))
    }

    override fun encodeSource(source: ExternalGenerationSource): JsonObject? =
        (source as? FakeSource)?.let { buildJsonObject { put("name", it.name) } }

    override fun decodeSource(
        body: JsonObject,
        reader: HistoryValueReader,
    ): ExternalGenerationSource {
        reader.requireOnlyKeys(body, "name")
        return FakeSource(reader.string(body, "name"))
    }
}
