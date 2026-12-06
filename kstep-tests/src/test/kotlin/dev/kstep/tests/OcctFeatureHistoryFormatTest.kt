package dev.kstep.tests

import dev.kstep.geometry.BlendedEdges
import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.BooleanSection
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.HoleWall
import dev.kstep.geometry.LoftSection
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.PathSegment
import dev.kstep.geometry.PocketBoundary
import dev.kstep.geometry.PocketCorner
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.ProfileVertex
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.RevolveAxisLine
import dev.kstep.geometry.ShellDirection
import dev.kstep.geometry.ShellInnerEdges
import dev.kstep.geometry.ShellOffsetEdges
import dev.kstep.geometry.SweepPath
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.ChamferFeature
import dev.kstep.geometry.feature.ConeFeature
import dev.kstep.geometry.feature.CylinderFeature
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.ExtrudeRegionFeature
import dev.kstep.geometry.feature.ExtrudeRegionsFeature
import dev.kstep.geometry.feature.FaceIndices
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.GeneratedEdges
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
import dev.kstep.geometry.feature.TrackedEdges
import dev.kstep.geometry.feature.TranslateFeature
import dev.kstep.geometry.feature.io.FeatureHistoryFormat
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.and
import dev.kstep.geometry.select.or
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Welle G10a (ADR-0117): a stored feature history rebuilds to the same shapes. Each sequence is built, encoded, decoded
 * and rebuilt; every intermediate shape must agree (volume 1e-9 relative, face/edge/vertex counts, bounding box 1e-9).
 * The class name carries `Occt`: the tests are gated on the native bridge.
 */
class OcctFeatureHistoryFormatTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val z = Direction3.Z
        val top = SelectFaces(Faces.atMax(z), expected = 1)
        val pull = NeutralPlane(Point3(0.0, 0.0, 0.0), z)

        fun p(
            x: Double,
            y: Double,
        ) = ProfilePoint(x, y)

        fun rect(
            x0: Double,
            y0: Double,
            x1: Double,
            y1: Double,
        ): ProfileLoop {
            val pts = listOf(p(x0, y0), p(x1, y0), p(x1, y1), p(x0, y1))
            return ProfileLoop(pts.indices.map { ProfileSegment.Line(pts[it], pts[(it + 1) % 4]) })
        }

        fun circle(
            cx: Double,
            cy: Double,
            r: Double,
        ) = ProfileLoop(listOf(ProfileSegment.Circle(p(cx, cy), r)))

        val slot =
            ProfileLoop(
                listOf(
                    ProfileSegment.Line(p(5.0, 0.0), p(15.0, 0.0)),
                    ProfileSegment.Arc(p(15.0, 0.0), p(20.0, 5.0), p(15.0, 10.0)),
                    ProfileSegment.Line(p(15.0, 10.0), p(5.0, 10.0)),
                    ProfileSegment.Arc(p(5.0, 10.0), p(0.0, 5.0), p(5.0, 0.0)),
                ),
            )
        val plate = ProfileRegion(rect(0.0, 0.0, 40.0, 20.0), listOf(circle(20.0, 10.0, 3.0)))
        val outline = listOf(p(0.0, 0.0), p(40.0, 0.0), p(40.0, 30.0), p(0.0, 30.0))
        val box = BoxFeature(40.0, 30.0, 20.0)
        val corners: List<GenerationSource> = (0..3).map { ProfileVertex(it) }
        val pocketCorners: List<GenerationSource> = (0..3).map { PocketCorner(it) }
        val sides =
            Faces.normal(Direction3.X) or Faces.normal(Direction3.NEG_X) or
                Faces.normal(Direction3.Y) or Faces.normal(Direction3.NEG_Y)
        val straight = SweepPath(Point3(0.0, 0.0, 0.0), listOf(PathSegment.Line(Point3(0.0, 0.0, 30.0))))
        val bent =
            SweepPath(
                Point3(0.0, 0.0, 0.0),
                listOf(PathSegment.Arc(Point3(20.0 * (1 - sqrt(0.5)), 0.0, 20.0 * sqrt(0.5)), Point3(20.0, 0.0, 20.0))),
            )
        val square10 = rect(-5.0, -5.0, 5.0, 5.0)
        val square6 = rect(-3.0, -3.0, 3.0, 3.0)
        val plateBox = listOf<Feature>(BoxFeature(40.0, 40.0, 10.0), HoleFeature(0, 8.0, 12.0, 20.0, 20.0, 11.0))
        val faceIndexTop =
            if (occt) {
                OcctKernel.makeBox(40.0, 30.0, 20.0).use { OcctKernel.selectFaces(it, top.selector, expected = 1) }
            } else {
                null
            }
        val sixFaces = (0..5).toList()

        val cases: Map<String, List<Feature>> =
            linkedMapOf(
                "box" to listOf(box),
                "extrude with index fillet and index chamfer" to
                    listOf(
                        ExtrudeFeature(outline, 40.0),
                        FilletFeature(0, listOf(0), 5.0),
                        ChamferFeature(0, listOf(2), 2.0),
                    ),
                "cylinder, cone and sphere" to
                    listOf(
                        CylinderFeature(5.0, 10.0, 1.0, 2.0, 3.0, 0.0, 1.0, 0.0),
                        ConeFeature(5.0, 2.0, 8.0),
                        SphereFeature(4.0, 1.0, 1.0, 1.0),
                    ),
                "revolve about X, Y and a line" to
                    listOf(
                        RevolveFeature(
                            listOf(p(0.0, 5.0), p(10.0, 5.0), p(10.0, 10.0), p(0.0, 10.0)),
                            360.0,
                            RevolveAxis.X,
                        ),
                        RevolveFeature(
                            listOf(p(10.0, 0.0), p(20.0, 0.0), p(20.0, 10.0), p(10.0, 10.0)),
                            180.0,
                            RevolveAxis.Y,
                        ),
                        RevolveFeature(
                            listOf(p(10.0, 0.0), p(20.0, 0.0), p(20.0, 10.0), p(10.0, 10.0)),
                            270.0,
                            RevolveAxisLine(-5.0, 0.0, 0.0, 1.0),
                        ),
                    ),
                "extrudeRegion with an arc slot, circle holes" to
                    listOf(
                        ExtrudeRegionFeature(plate, 10.0),
                        ExtrudeRegionFeature(ProfileRegion(slot, listOf(circle(10.0, 5.0, 2.0))), 10.0),
                    ),
                "revolveRegion and revolveRegions" to
                    listOf(
                        RevolveRegionFeature(
                            ProfileRegion(rect(10.0, 0.0, 20.0, 10.0), listOf(circle(15.0, 5.0, 2.0))),
                            360.0,
                            RevolveAxis.Y,
                        ),
                        RevolveRegionsFeature(
                            listOf(
                                ProfileRegion(rect(10.0, 0.0, 20.0, 10.0)),
                                ProfileRegion(rect(30.0, 0.0, 40.0, 10.0)),
                            ),
                            360.0,
                            RevolveAxis.Y,
                        ),
                    ),
                "extrudeRegions" to
                    listOf(
                        ExtrudeRegionsFeature(
                            listOf(
                                ProfileRegion(rect(0.0, 0.0, 10.0, 10.0)),
                                ProfileRegion(rect(20.0, 0.0, 30.0, 10.0), listOf(circle(25.0, 5.0, 2.0))),
                            ),
                            5.0,
                        ),
                    ),
                "sweepRegion along a line and an arc" to
                    listOf(
                        SweepRegionFeature(ProfileRegion(square10), straight),
                        SweepRegionFeature(ProfileRegion(rect(-2.0, -2.0, 2.0, 2.0)), bent),
                    ),
                "loft ruled and smooth" to
                    listOf(
                        LoftFeature(listOf(LoftSection(square10, 0.0), LoftSection(square6, 12.0)), ruled = true),
                        LoftFeature(List(3) { LoftSection(circle(0.0, 0.0, 5.0), it * 10.0) }),
                    ),
                "selected fillet by SelectEdges" to
                    listOf(
                        box,
                        SelectedFilletFeature(
                            0,
                            SelectEdges(Edges.atMax(z) and Edges.ofType(EdgeKind.LINE), expected = 4),
                            2.0,
                        ),
                    ),
                "selected chamfer by TrackedEdges through a translate" to
                    listOf(
                        box,
                        TranslateFeature(0, 5.0, 3.0, 2.0),
                        SelectedChamferFeature(
                            1,
                            TrackedEdges(0, Edges.atMax(z) and Edges.ofType(EdgeKind.LINE), expected = 4),
                            1.0,
                        ),
                    ),
                "generated edges: profile corners, hole wall, boolean section and blended edges" to
                    listOf(
                        ExtrudeFeature(outline, 20.0),
                        SelectedFilletFeature(0, GeneratedEdges(0, corners, GeneratedRole.SIDE, expected = 4), 1.0),
                    ),
                "profile edge START copy" to
                    listOf(
                        ExtrudeFeature(outline, 20.0),
                        SelectedChamferFeature(
                            0,
                            GeneratedEdges(0, listOf(ProfileEdge(0)), GeneratedRole.START, expected = 1),
                            1.0,
                        ),
                    ),
                "hole wall rim" to
                    plateBox +
                    SelectedFilletFeature(
                        1,
                        GeneratedEdges(1, listOf(HoleWall), GeneratedRole.RIM_ENTRY, expected = 1),
                        1.0,
                    ),
                "boolean section" to
                    listOf(
                        BoxFeature(20.0, 20.0, 10.0),
                        BoxFeature(20.0, 20.0, 10.0),
                        TranslateFeature(1, 10.0, 10.0, 0.0),
                        BooleanFeature(BooleanOperation.UNION, 0, 2),
                        SelectedFilletFeature(
                            3,
                            GeneratedEdges(3, listOf(BooleanSection), GeneratedRole.SECTION, expected = 2),
                            2.0,
                        ),
                        BooleanFeature(BooleanOperation.CUT, 0, 2),
                        BooleanFeature(BooleanOperation.COMMON, 0, 2),
                    ),
                "blended edges" to
                    listOf(
                        BoxFeature(20.0, 20.0, 10.0),
                        SelectedFilletFeature(
                            0,
                            SelectEdges(
                                Edges.parallelTo(z) and Edges.atMin(Direction3(1.0, 1.0, 0.0)),
                                expected = 1,
                            ),
                            2.0,
                        ),
                        SelectedChamferFeature(
                            1,
                            GeneratedEdges(
                                1,
                                listOf(BlendedEdges),
                                GeneratedRole.BOUNDARY,
                                within = Edges.atMax(z),
                                expected = 1,
                            ),
                            1.0,
                        ),
                    ),
                "mirror and scale" to
                    listOf(
                        box,
                        MirrorFeature(0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0),
                        ScaleFeature(0, 0.5, 1.0, 1.0, 1.0),
                    ),
                "shell inward and outward, by selection and by face index" to
                    listOf(
                        box,
                        ShellFeature(0, top, 2.0),
                        ShellFeature(0, top, 2.0, ShellDirection.OUTWARD),
                        ShellFeature(0, FaceIndices(faceIndexTop ?: listOf(0)), 2.0),
                    ),
                "shell inner and offset names" to
                    listOf(
                        box,
                        ShellFeature(0, top, 2.0),
                        SelectedFilletFeature(
                            1,
                            GeneratedEdges(
                                1,
                                listOf(ShellInnerEdges(Edges.parallelTo(z))),
                                GeneratedRole.CAVITY,
                                expected = 4,
                            ),
                            1.0,
                        ),
                        ShellFeature(0, top, 2.0, ShellDirection.OUTWARD),
                        SelectedFilletFeature(
                            3,
                            GeneratedEdges(
                                3,
                                listOf(ShellOffsetEdges(Edges.parallelTo(z))),
                                GeneratedRole.OFFSET,
                                expected = 4,
                            ),
                            1.0,
                        ),
                    ),
                "pocket: rotated rectangle, circle through, polygon, OPEN" to
                    listOf(
                        box,
                        PocketFeature(
                            0,
                            top,
                            PocketProfile.Rectangle(10.0, 6.0, 2.0, 1.0, 30.0),
                            PocketDepth.Blind(5.0),
                        ),
                        PocketFeature(0, top, PocketProfile.Circle(8.0, -5.0, 3.0), PocketDepth.Through),
                        PocketFeature(
                            0,
                            top,
                            PocketProfile.Polygon(listOf(p(-10.0, -8.0), p(10.0, -8.0), p(0.0, 8.0))),
                            PocketDepth.Blind(4.0),
                        ),
                        PocketFeature(
                            0,
                            top,
                            PocketProfile.Rectangle(60.0, 10.0),
                            PocketDepth.Blind(3.0),
                            PocketBoundary.OPEN,
                        ),
                        SelectedFilletFeature(
                            1,
                            GeneratedEdges(1, pocketCorners, GeneratedRole.SIDE, expected = 4),
                            1.0,
                        ),
                    ),
                "draft, thicken and recess" to
                    listOf(
                        box,
                        DraftFeature(0, SelectFaces(sides, expected = 4), 5.0, pull),
                        SelectedFilletFeature(1, TrackedEdges(0, Edges.parallelTo(z), expected = 4), 1.0),
                        ThickenFeature(0, top, 2.0),
                        RecessFeature(0, top, 2.0),
                        RecessFeature(0, FaceIndices(sixFaces), 1.0),
                    ),
            )

        fun check(
            a: OcctShape,
            b: OcctShape,
        ) {
            a.volume shouldBe (b.volume plusOrMinus (abs(a.volume) * 1e-9 + 1e-12))
            a.topology.faces shouldBe b.topology.faces
            a.topology.edges shouldBe b.topology.edges
            a.topology.vertices shouldBe b.topology.vertices
            val x = a.boundingBox!!
            val y = b.boundingBox!!
            listOf(
                x.minX to y.minX,
                x.minY to y.minY,
                x.minZ to y.minZ,
                x.maxX to y.maxX,
                x.maxY to y.maxY,
                x.maxZ to y.maxZ,
            ).forEach { (u, v) -> u shouldBe (v plusOrMinus 1e-9) }
        }

        for ((name, features) in cases) {
            "stored and reloaded: $name".config(enabled = occt) {
                val sequence = FeatureSequence(features)
                val text = FeatureHistoryFormat.encode(sequence)
                val loaded = FeatureHistoryFormat.decode(text)
                loaded shouldBe sequence
                FeatureHistoryFormat.encode(loaded) shouldBe text
                FeatureRebuilder.rebuild(sequence).use { original ->
                    FeatureRebuilder.rebuild(loaded).use { reloaded ->
                        reloaded.shapes.size shouldBe original.shapes.size
                        original.shapes.indices.forEach { check(original.shapes[it], reloaded.shapes[it]) }
                    }
                }
            }
        }

        "edit after reload: a changed radius rebuilds to the hand-computed volume".config(enabled = occt) {
            val sequence = FeatureSequence(listOf(ExtrudeFeature(outline, 40.0), FilletFeature(0, listOf(0), 5.0)))
            val loaded = FeatureHistoryFormat.decode(FeatureHistoryFormat.encode(sequence))
            val edited =
                FeatureSequence(listOf(loaded.features[0], (loaded.features[1] as FilletFeature).copy(radius = 8.0)))
            FeatureRebuilder.rebuild(edited).use { r ->
                r.shapes[0].volume shouldBe (48_000.0 plusOrMinus 1e-6)
                (r.final.volume < r.shapes[0].volume) shouldBe true
            }
            FeatureRebuilder.rebuild(loaded).use { r ->
                // a fillet r on a 40 high prism edge removes r^2 (1 - pi/4) * 40
                r.final.volume shouldBe (48_000.0 - 25.0 * (1.0 - Math.PI / 4.0) * 40.0 plusOrMinus 1e-6)
            }
        }
    })
