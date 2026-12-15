package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.SegmentAt
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.FaceIndices
import dev.kstep.geometry.feature.FaceReference
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.FinalFaceOutcome
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.RevolveFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.ShapeCorrespondence
import dev.kstep.geometry.feature.TranslateFeature
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.FaceNamingException
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.TopologySelectionException
import dev.kstep.geometry.select.or
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

private const val TOL = 1e-6

/**
 * Face names resolved against the END shape of a feature sequence (ADR-0164 wave 6b), with real OCCT. Hand-computed:
 * the 40x30 rectangle extruded by 10 has the y = 0 wall for ProfileEdge(0) (normal -y), the x = w wall for
 * ProfileEdge(1), the bottom (z = 0, normal -z) as START and the top (z = 10, normal +z) as END.
 */
class OcctFinalFaceQueryTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available

        fun rect(w: Double = 40.0) =
            listOf(ProfilePoint(0.0, 0.0), ProfilePoint(w, 0.0), ProfilePoint(w, 30.0), ProfilePoint(0.0, 30.0))

        fun face(
            edge: Int,
            role: GeneratedRole,
        ) = GeneratedFaces(0, listOf(ProfileEdge(edge)), role)

        val opened = mutableListOf<AutoCloseable>()
        afterSpec { opened.forEach { it.close() } }

        fun resolve(
            features: List<Feature>,
            vararg refs: FaceReference,
        ): Pair<OcctShape, List<FinalFaceOutcome>> {
            val result = FeatureRebuilder.rebuild(FeatureSequence(features), refs.toList())
            opened += result
            return result.final to result.finalFaces
        }

        fun index(outcome: FinalFaceOutcome) = (outcome as FinalFaceOutcome.Resolved).faceIndex

        "the three names of a plate resolve to the wall, the bottom and the top".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val (shape, outcomes) =
                resolve(
                    listOf(ExtrudeFeature(rect(), 10.0)),
                    face(0, GeneratedRole.SIDE),
                    face(0, GeneratedRole.START),
                    face(0, GeneratedRole.END),
                )
            val wall = shape.faces[index(outcomes[0])]
            val bottom = shape.faces[index(outcomes[1])]
            val top = shape.faces[index(outcomes[2])]
            wall.normal!!.y shouldBe (-1.0 plusOrMinus TOL)
            wall.centroid.y shouldBe (0.0 plusOrMinus TOL)
            bottom.normal!!.z shouldBe (-1.0 plusOrMinus TOL)
            bottom.centroid.z shouldBe (0.0 plusOrMinus TOL)
            top.normal!!.z shouldBe (1.0 plusOrMinus TOL)
            top.centroid.z shouldBe (10.0 plusOrMinus TOL)
        }

        "the names survive a fillet and a translation of the result".config(enabled = occt, timeout = 120.seconds) {
            val (shape, outcomes) =
                resolve(
                    listOf(
                        ExtrudeFeature(rect(), 10.0),
                        FilletFeature(0, listOf(0), 2.0),
                        TranslateFeature(1, 5.0, 7.0, 3.0),
                    ),
                    face(0, GeneratedRole.SIDE),
                    face(0, GeneratedRole.START),
                    face(0, GeneratedRole.END),
                )
            shape.faces[index(outcomes[0])].normal!!.y shouldBe (-1.0 plusOrMinus TOL)
            shape.faces[index(outcomes[0])].centroid.y shouldBe (7.0 plusOrMinus TOL)
            shape.faces[index(outcomes[1])].centroid.z shouldBe (3.0 plusOrMinus TOL)
            shape.faces[index(outcomes[2])].centroid.z shouldBe (13.0 plusOrMinus TOL)
        }

        "the same logical face is found after a parameter change".config(enabled = occt, timeout = 120.seconds) {
            for (w in listOf(40.0, 50.0, 73.5)) {
                val (shape, outcomes) = resolve(listOf(ExtrudeFeature(rect(w), 10.0)), face(1, GeneratedRole.SIDE))
                val wall = shape.faces[index(outcomes[0])]
                wall.normal!!.x shouldBe (1.0 plusOrMinus TOL)
                wall.centroid.x shouldBe (w plusOrMinus TOL)
            }
        }

        "a face name is followed through a draft as the last feature".config(enabled = occt, timeout = 120.seconds) {
            val (shape, outcomes) =
                resolve(
                    listOf(
                        ExtrudeFeature(rect(), 10.0),
                        DraftFeature(
                            0,
                            GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.SIDE, expected = 1),
                            5.0,
                            NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z),
                        ),
                    ),
                    face(0, GeneratedRole.START),
                )
            shape.faces[index(outcomes[0])].normal!!.z shouldBe (-1.0 plusOrMinus TOL)
        }

        "a geometric selector and an index give the same face as the direct selection".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val (shape, outcomes) =
                resolve(
                    listOf(ExtrudeFeature(rect(), 10.0)),
                    SelectFaces(Faces.atMax(Direction3.Z)),
                    FaceIndices(listOf(2)),
                )
            val direct = OcctKernel.selectFaces(shape, Faces.atMax(Direction3.Z), 1)
            index(outcomes[0]) shouldBe direct.single()
            index(outcomes[1]) shouldBe 2
        }

        "an ambiguous selector is refused as a selection failure".config(enabled = occt, timeout = 120.seconds) {
            val (_, outcomes) =
                resolve(
                    listOf(ExtrudeFeature(rect(), 10.0)),
                    SelectFaces(Faces.atMin(Direction3.Z) or Faces.atMax(Direction3.Z)),
                )
            val refused = outcomes.single().shouldBeInstanceOf<FinalFaceOutcome.Refused>()
            refused.reason.shouldBeInstanceOf<TopologySelectionException>()
        }

        "a face that a cut split in two is refused because a PMI target needs exactly one".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val (_, outcomes) =
                resolve(
                    listOf(
                        ExtrudeFeature(rect(), 10.0),
                        BoxFeature(4.0, 40.0, 20.0),
                        TranslateFeature(1, 18.0, -5.0, 5.0),
                        BooleanFeature(BooleanOperation.CUT, 0, 2),
                    ),
                    GeneratedFaces(0, listOf(ProfileEdge(0)), GeneratedRole.END),
                )
            val reason = outcomes.single().shouldBeInstanceOf<FinalFaceOutcome.Refused>().reason
            reason.shouldBeInstanceOf<FaceNamingException>()
            reason.message!! shouldContain "a PMI target needs exactly one face"
        }

        "a face that a flush union merged is refused with the merging operation".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val (_, outcomes) =
                resolve(
                    listOf(
                        ExtrudeFeature(rect(), 10.0),
                        BoxFeature(20.0, 30.0, 10.0),
                        TranslateFeature(1, 40.0, 0.0, 0.0),
                        BooleanFeature(BooleanOperation.UNION, 0, 2),
                    ),
                    face(0, GeneratedRole.END),
                )
            val reason = outcomes.single().shouldBeInstanceOf<FinalFaceOutcome.Refused>().reason
            reason.shouldBeInstanceOf<FaceNamingException>()
            reason.message!! shouldContain "was merged by feature[3] (BooleanFeature)"
            reason.message!! shouldContain "ADR-0159"
        }

        "a source that matches nothing fails the rebuild with the naming reason".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val failure =
                shouldThrow<FeatureRebuildException> {
                    resolve(
                        listOf(ExtrudeFeature(rect(), 10.0)),
                        GeneratedFaces(0, listOf(SegmentAt(1.0, 1.0, 2.0, 2.0)), GeneratedRole.END),
                    )
                }
            failure.cause!!.message!! shouldContain "matches no"
        }

        "the cap of a 360 degree revolve does not exist and is refused".config(enabled = occt, timeout = 120.seconds) {
            val ring =
                listOf(
                    ProfilePoint(10.0, 0.0),
                    ProfilePoint(30.0, 0.0),
                    ProfilePoint(30.0, 20.0),
                    ProfilePoint(10.0, 20.0),
                )
            val (_, outcomes) =
                resolve(
                    listOf(RevolveFeature(ring, 360.0, RevolveAxis.Y)),
                    GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.START),
                )
            val reason = outcomes.single().shouldBeInstanceOf<FinalFaceOutcome.Refused>().reason
            reason.shouldBeInstanceOf<FaceNamingException>()
            reason.message!! shouldContain "no START face"
        }

        "a face that an operation deleted is refused".config(enabled = occt, timeout = 120.seconds) {
            val (_, outcomes) =
                resolve(
                    listOf(
                        ExtrudeFeature(rect(), 10.0),
                        BoxFeature(20.0, 20.0, 5.0),
                        BooleanFeature(BooleanOperation.COMMON, 0, 1),
                    ),
                    face(0, GeneratedRole.END),
                )
            val reason = outcomes.single().shouldBeInstanceOf<FinalFaceOutcome.Refused>().reason
            reason.shouldBeInstanceOf<FaceNamingException>()
            reason.message!! shouldContain "no longer exists after that operation"
        }

        "the shape correspondence accepts the same sequence and names the first difference otherwise".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val base = listOf(ExtrudeFeature(rect(), 10.0))
            FeatureRebuilder.rebuild(FeatureSequence(base)).use { a ->
                FeatureRebuilder.rebuild(FeatureSequence(base)).use { same ->
                    ShapeCorrespondence.firstFaceMismatch(a.final, same.final).shouldBeNull()
                }
                FeatureRebuilder.rebuild(FeatureSequence(listOf(ExtrudeFeature(rect(50.0), 10.0)))).use { wider ->
                    ShapeCorrespondence.firstFaceMismatch(a.final, wider.final).shouldNotBeNull()
                }
                FeatureRebuilder.rebuild(FeatureSequence(base + FilletFeature(0, listOf(0), 2.0))).use { rounded ->
                    ShapeCorrespondence.firstFaceMismatch(a.final, rounded.final)!! shouldContain "face count"
                }
                FeatureRebuilder.rebuild(FeatureSequence(base + TranslateFeature(0, 1.0, 0.0, 0.0))).use { moved ->
                    ShapeCorrespondence.firstFaceMismatch(a.final, moved.final)!! shouldContain "face "
                }
            }
        }

        "finalFaces rebuild fails predictably when the native bridge is unavailable".config(enabled = !occt) {
            shouldThrow<OcctUnavailableException> {
                FeatureRebuilder.rebuild(
                    FeatureSequence(listOf(ExtrudeFeature(rect(), 10.0))),
                    listOf(face(0, GeneratedRole.SIDE)),
                )
            }
        }
    })
