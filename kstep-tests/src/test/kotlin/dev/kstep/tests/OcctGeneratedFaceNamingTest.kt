package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileVertex
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.SegmentAt
import dev.kstep.geometry.ShellDirection
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.HoleFeature
import dev.kstep.geometry.feature.MirrorFeature
import dev.kstep.geometry.feature.PocketFeature
import dev.kstep.geometry.feature.RevolveFeature
import dev.kstep.geometry.feature.ScaleFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.feature.ThickenFeature
import dev.kstep.geometry.feature.TranslateFeature
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.and
import dev.kstep.geometry.select.minus
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds
import io.kotest.matchers.doubles.shouldBeGreaterThan as doubleGreaterThan

private const val TOL = 1e-6

/**
 * Welle L4a (ADR-0134): persistent FACE names of a sweep, followed through later operations. Hand-computed values:
 * a 40x30x10 block has V = 12000; shelled INWARD by t = 2 with one face open the cavity is 36x26x8 = 7488, so
 * V = 4512 and the open rim has area 40*30 - 36*26 = 264.
 */
class OcctGeneratedFaceNamingTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val z = Direction3.Z

        fun rect(w: Double = 40.0) =
            listOf(ProfilePoint(0.0, 0.0), ProfilePoint(w, 0.0), ProfilePoint(w, 30.0), ProfilePoint(0.0, 30.0))

        fun faceOf(
            edge: Int,
            role: GeneratedRole,
            expected: Int? = 1,
        ) = GeneratedFaces(0, listOf(ProfileEdge(edge)), role, expected)

        fun shellOf(
            w: Double,
            reference: GeneratedFaces,
        ) = FeatureSequence(listOf(ExtrudeFeature(rect(w), 10.0), ShellFeature(0, reference, 2.0)))

        fun rim(
            shape: OcctShape,
            normalZ: Double,
            centroidZ: Double,
            area: Double,
        ) = shape.faces.any {
            it.normal != null &&
                kotlin.math.abs(it.normal!!.z - normalZ) < 1e-9 &&
                kotlin.math.abs(it.centroid.z - centroidZ) < 1e-5 &&
                kotlin.math.abs(it.area - area) < 1e-4
        }

        "SIDE, START and END of a profile edge name the lateral face and the two caps".config(
            enabled = occt,
            timeout = 60.seconds,
        ) {
            OcctKernel.extrudeProfileNamed(rect(), 10.0, listOf(ProfileEdge(0), ProfileEdge(2))).use { named ->
                val shape = named.shape
                val front = OcctKernel.generatedFaces(named, listOf(ProfileEdge(0)), GeneratedRole.SIDE, 1).single()
                shape.faces[front].normal!!.y shouldBe (-1.0 plusOrMinus TOL)
                val back = OcctKernel.generatedFaces(named, listOf(ProfileEdge(2)), GeneratedRole.SIDE, 1).single()
                shape.faces[back].normal!!.y shouldBe (1.0 plusOrMinus TOL)
                for (edge in listOf(0, 2)) {
                    val start =
                        OcctKernel
                            .generatedFaces(
                                named,
                                listOf(ProfileEdge(edge)),
                                GeneratedRole.START,
                                1,
                            ).single()
                    shape.faces[start].normal!!.z shouldBe (-1.0 plusOrMinus TOL)
                    shape.faces[start].centroid.z shouldBe (0.0 plusOrMinus TOL)
                    val end = OcctKernel.generatedFaces(named, listOf(ProfileEdge(edge)), GeneratedRole.END, 1).single()
                    shape.faces[end].normal!!.z shouldBe (1.0 plusOrMinus TOL)
                    shape.faces[end].centroid.z shouldBe (10.0 plusOrMinus TOL)
                }
                OcctKernel
                    .generatedFaces(
                        named,
                        listOf(ProfileEdge(0), ProfileEdge(2)),
                        GeneratedRole.SIDE,
                        2,
                    ).size shouldBe
                    2
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.generatedFaces(named, listOf(ProfileEdge(0)), GeneratedRole.CAVITY)
                }
            }
        }

        "a shell opens the END face, and START opens the other cap".config(enabled = occt, timeout = 60.seconds) {
            FeatureRebuilder.rebuild(shellOf(40.0, faceOf(0, GeneratedRole.END))).use { r ->
                r.final.volume shouldBe (4512.0 plusOrMinus 1e-6)
                r.final.faces.size shouldBe 11
                rim(r.final, 1.0, 10.0, 264.0) shouldBe true
            }
            FeatureRebuilder.rebuild(shellOf(40.0, faceOf(0, GeneratedRole.START))).use { r ->
                r.final.volume shouldBe (4512.0 plusOrMinus 1e-6)
                rim(r.final, -1.0, 0.0, 264.0) shouldBe true
            }
        }

        "the name survives a parameter change, undo and redo".config(enabled = occt, timeout = 60.seconds) {
            val history = FeatureHistory(shellOf(40.0, faceOf(0, GeneratedRole.END)))
            history.update(0) { (it as ExtrudeFeature).copy(profile = rect(60.0)) }
            FeatureRebuilder.rebuild(history.current).use { r ->
                // 60x30x10 minus 56x26x8 cavity
                r.final.volume shouldBe (18000.0 - 56.0 * 26.0 * 8.0 plusOrMinus 1e-6)
                rim(r.final, 1.0, 10.0, 1800.0 - 56.0 * 26.0) shouldBe true
            }
            history.undo()
            FeatureRebuilder.rebuild(history.current).use { r -> r.final.volume shouldBe (4512.0 plusOrMinus 1e-6) }
            history.redo()
            FeatureRebuilder.rebuild(history.current).use { r -> r.final.volume shouldBe (6352.0 plusOrMinus 1e-6) }
        }

        "the name is followed through translate and a fillet of a corner edge".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val prefix =
                listOf(
                    ExtrudeFeature(rect(), 10.0),
                    TranslateFeature(0, 5.0, 6.0, 7.0),
                    SelectedFilletFeature(
                        1,
                        GeneratedEdges(0, listOf(ProfileVertex(0)), GeneratedRole.SIDE, expected = 1),
                        2.0,
                    ),
                )
            val generated = FeatureSequence(prefix + ShellFeature(2, faceOf(0, GeneratedRole.END), 1.0))
            val direct =
                FeatureSequence(
                    prefix + ShellFeature(2, SelectFaces(Faces.normal(z) and Faces.atMax(z), expected = 1), 1.0),
                )
            FeatureRebuilder.rebuild(generated).use { a ->
                FeatureRebuilder.rebuild(direct).use { b ->
                    a.final.volume shouldBe (b.final.volume plusOrMinus 1e-6)
                    a.final.faces.size shouldBe b.final.faces.size
                    a.final.volume doubleGreaterThan 0.0
                }
            }
        }

        "an unnamed lateral face of a revolve is named by SIDE, START and END".config(
            enabled = occt,
            timeout = 60.seconds,
        ) {
            val ring =
                listOf(
                    ProfilePoint(10.0, 0.0),
                    ProfilePoint(30.0, 0.0),
                    ProfilePoint(30.0, 20.0),
                    ProfilePoint(10.0, 20.0),
                )
            OcctKernel.revolveProfileNamed(ring, 90.0, RevolveAxis.Y, listOf(ProfileEdge(1))).use { named ->
                val side = OcctKernel.generatedFaces(named, listOf(ProfileEdge(1)), GeneratedRole.SIDE, 1).single()
                named.shape.faces[side].radius!! shouldBe (30.0 plusOrMinus 1e-6)
                OcctKernel.generatedFaces(named, listOf(ProfileEdge(1)), GeneratedRole.START, 1).size shouldBe 1
                OcctKernel.generatedFaces(named, listOf(ProfileEdge(1)), GeneratedRole.END, 1).size shouldBe 1
            }
        }

        "the name is followed through mirror and scale".config(enabled = occt, timeout = 120.seconds) {
            val sequence =
                FeatureSequence(
                    listOf(
                        ExtrudeFeature(rect(), 10.0),
                        MirrorFeature(0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0),
                        ScaleFeature(1, 2.0, 0.0, 0.0, 0.0),
                        ShellFeature(2, faceOf(0, GeneratedRole.END), 2.0),
                    ),
                )
            // 80x60x20 block, cavity 76x56x18, END (z = 20) open
            FeatureRebuilder.rebuild(sequence).use { r ->
                r.final.volume shouldBe (80.0 * 60.0 * 20.0 - 76.0 * 56.0 * 18.0 plusOrMinus 1e-4)
                // a mirror flips the stored orientation, so the open rim is compared by |normal.z|
                r.final.faces.any {
                    it.normal != null &&
                        kotlin.math.abs(kotlin.math.abs(it.normal!!.z) - 1.0) < 1e-9 &&
                        kotlin.math.abs(it.centroid.z - 20.0) < 1e-5 &&
                        kotlin.math.abs(it.area - (80.0 * 60.0 - 76.0 * 56.0)) < 1e-3
                } shouldBe true
            }
        }

        "the name is followed through a hole and a pocket used as steps".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val top = SelectFaces(Faces.normal(z) and Faces.atMax(z), expected = 1)
            val steps =
                listOf(
                    HoleFeature(0, 4.0, 3.0, 8.0, 8.0, 10.0),
                    PocketFeature(1, top, PocketProfile.Rectangle(5.0, 5.0), PocketDepth.Blind(2.0)),
                )
            val prefix = listOf<dev.kstep.geometry.feature.Feature>(ExtrudeFeature(rect(), 10.0)) + steps
            val generated = FeatureSequence(prefix + ShellFeature(2, faceOf(0, GeneratedRole.START), 1.0))
            val direct =
                FeatureSequence(
                    prefix +
                        ShellFeature(
                            2,
                            SelectFaces(Faces.normal(Direction3(0.0, 0.0, -1.0)) and Faces.atMin(z), expected = 1),
                            1.0,
                        ),
                )
            FeatureRebuilder.rebuild(generated).use { a ->
                FeatureRebuilder.rebuild(direct).use { b ->
                    a.final.volume shouldBe (b.final.volume plusOrMinus 1e-6)
                    a.final.faces.size shouldBe b.final.faces.size
                    a.final.volume doubleGreaterThan 0.0
                }
            }
        }

        "a split face needs the right expected count and a pocket never picks one".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val base =
                listOf(
                    ExtrudeFeature(rect(), 10.0),
                    BoxFeature(4.0, 40.0, 20.0),
                    TranslateFeature(1, 18.0, -5.0, 5.0),
                    BooleanFeature(BooleanOperation.CUT, 0, 2),
                )
            val ambiguous = FeatureSequence(base + ShellFeature(3, faceOf(0, GeneratedRole.END, expected = 1), 1.0))
            val failure = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(ambiguous) }
            val naming = failure.faceNamingFailure ?: error(failure.message.orEmpty())
            naming.message!! shouldContain "expected 1 face(s) but 2 face(s)"
            naming.matched.size shouldBe 2
            naming.candidates.size shouldBeGreaterThan 2
            val pocket =
                FeatureSequence(
                    base +
                        PocketFeature(
                            3,
                            faceOf(0, GeneratedRole.END, expected = null),
                            PocketProfile.Rectangle(5.0, 5.0),
                            PocketDepth.Blind(2.0),
                        ),
                )
            shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(pocket) }
                .faceNamingFailure!!
                .message!! shouldContain "a pocket needs exactly one face"
            // expected = 2 resolves both halves: thickening them pushes both strips up by 1 (V = 12000 - 4*30*5 + 2*...)
            val both = FeatureSequence(base + ThickenFeature(3, faceOf(0, GeneratedRole.END, expected = 2), 1.0))
            FeatureRebuilder.rebuild(both).use { r ->
                val groove = 4.0 * 30.0 * 5.0
                val strips = (18.0 + 18.0) * 30.0 * 1.0
                r.final.volume shouldBe (12000.0 - groove + strips plusOrMinus 1e-4)
            }
        }

        "an unknown profile segment is an error with a message, never a guess".config(
            enabled = occt,
            timeout = 60.seconds,
        ) {
            val unknown = GeneratedFaces(0, listOf(SegmentAt(1.0, 1.0, 2.0, 2.0)), GeneratedRole.END)
            val failure = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(shellOf(40.0, unknown)) }
            failure.cause!!.message!! shouldContain "matches no"
        }

        "the cap of a 360 degree revolve does not exist and is a naming error".config(
            enabled = occt,
            timeout = 60.seconds,
        ) {
            val ring =
                listOf(
                    ProfilePoint(10.0, 0.0),
                    ProfilePoint(30.0, 0.0),
                    ProfilePoint(30.0, 20.0),
                    ProfilePoint(10.0, 20.0),
                )
            val sequence =
                FeatureSequence(
                    listOf(
                        RevolveFeature(ring, 360.0, RevolveAxis.Y),
                        ShellFeature(0, GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.START, 1), 1.0),
                    ),
                )
            val failure = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(sequence) }
            failure.faceNamingFailure!!.message!! shouldContain "no START face"
            failure.faceNamingFailure!!.unresolved.size shouldBe 1
        }

        "a face that an operation deleted is reported with the operation".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val sequence =
                FeatureSequence(
                    listOf(
                        ExtrudeFeature(rect(), 10.0),
                        BoxFeature(20.0, 20.0, 5.0),
                        BooleanFeature(BooleanOperation.COMMON, 0, 1),
                        ShellFeature(2, faceOf(0, GeneratedRole.END), 0.5),
                    ),
                )
            val failure = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(sequence) }
            failure.faceNamingFailure!!.message!! shouldContain "no longer exists after that operation"
        }

        "a vertex source and an outward shell on the path are refused before any native call".config(enabled = occt) {
            val vertex = GeneratedFaces(0, listOf(ProfileVertex(0)), GeneratedRole.SIDE)
            shouldThrow<IllegalArgumentException> { FeatureRebuilder.validateStructure(shellOf(40.0, vertex)) }
                .message!! shouldContain "vertex"
            val outward =
                FeatureSequence(
                    listOf(
                        ExtrudeFeature(rect(), 10.0),
                        ShellFeature(0, faceOf(0, GeneratedRole.END), 2.0, ShellDirection.OUTWARD),
                        ShellFeature(1, faceOf(0, GeneratedRole.START), 1.0),
                    ),
                )
            shouldThrow<IllegalArgumentException> { FeatureRebuilder.validateStructure(outward) }
                .message!! shouldContain "OUTWARD"
        }

        // ADR-0159: a flush box next to the block; the union merges the END cap (z = 10) with the top of the box
        fun flushUnion() =
            listOf(
                ExtrudeFeature(rect(), 10.0),
                BoxFeature(20.0, 30.0, 10.0),
                TranslateFeature(1, 40.0, 0.0, 0.0),
                BooleanFeature(BooleanOperation.UNION, 0, 2),
            )

        fun refusedAsMerged(sequence: FeatureSequence) {
            val failure = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(sequence) }
            val naming = failure.faceNamingFailure ?: error(failure.message.orEmpty())
            naming.message!! shouldContain "was merged by feature[3] (BooleanFeature)"
            naming.message!! shouldContain "ADR-0159"
        }

        "a name that a union merges with a flush face of the other operand is refused (ADR-0159)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val end = faceOf(0, GeneratedRole.END)
            refusedAsMerged(FeatureSequence(flushUnion() + ShellFeature(3, end, 2.0)))
            refusedAsMerged(FeatureSequence(flushUnion() + ThickenFeature(3, end, 1.0)))
            refusedAsMerged(
                FeatureSequence(
                    flushUnion() +
                        PocketFeature(3, end, PocketProfile.Rectangle(5.0, 5.0), PocketDepth.Blind(2.0)),
                ),
            )
        }

        "a union that leaves the named face alone does not refuse its name".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val prefix =
                listOf(
                    ExtrudeFeature(rect(), 10.0),
                    BoxFeature(10.0, 10.0, 5.0),
                    TranslateFeature(1, 10.0, 10.0, 10.0),
                    BooleanFeature(BooleanOperation.UNION, 0, 2),
                )
            // thicken, not shell: opening the ring face would cut the boss loose from the block
            val generated = FeatureSequence(prefix + ThickenFeature(3, faceOf(0, GeneratedRole.END), 1.0))
            val ring = SelectFaces(Faces.normal(z) minus Faces.atMax(z), expected = 1)
            val direct = FeatureSequence(prefix + ThickenFeature(3, ring, 1.0))
            FeatureRebuilder.rebuild(generated).use { a ->
                FeatureRebuilder.rebuild(direct).use { b ->
                    a.final.volume shouldBe (b.final.volume plusOrMinus 1e-6)
                    a.final.faces.size shouldBe b.final.faces.size
                    a.final.volume doubleGreaterThan 0.0
                }
            }
        }

        "a co-cylindrical face that a union merges with a named SIDE face is refused (ADR-0159)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            // two discs of radius 30 about Y, stacked: the SIDE of profile edge 1 of the lower one is its outer wall
            fun disc(
                from: Double,
                to: Double,
            ) = RevolveFeature(
                listOf(
                    ProfilePoint(0.0, from),
                    ProfilePoint(30.0, from),
                    ProfilePoint(30.0, to),
                    ProfilePoint(0.0, to),
                ),
                360.0,
                RevolveAxis.Y,
            )
            val wall = GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.SIDE, expected = 1)
            val sequence =
                FeatureSequence(
                    listOf(
                        disc(0.0, 20.0),
                        disc(20.0, 30.0),
                        BooleanFeature(BooleanOperation.UNION, 0, 1),
                        ThickenFeature(2, wall, 1.0),
                    ),
                )
            val failure = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(sequence) }
            val naming = failure.faceNamingFailure ?: error(failure.message.orEmpty())
            naming.message!! shouldContain "was merged by feature[2] (BooleanFeature)"
            naming.message!! shouldContain "of operand 1"
        }

        "the script host reports a merged face name as KSTEP-S-011".config(enabled = occt, timeout = 120.seconds) {
            val script =
                """
                import dev.kstep.geometry.feature.*

                val rect = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))
                val name = GeneratedFaces(0, listOf(ProfileEdge(0)), GeneratedRole.END, expected = 1)
                FeatureRebuilder.rebuild(
                    FeatureSequence(
                        listOf(
                            ExtrudeFeature(rect, 10.0),
                            BoxFeature(20.0, 30.0, 10.0),
                            TranslateFeature(1, 40.0, 0.0, 0.0),
                            BooleanFeature(BooleanOperation.UNION, 0, 2),
                            ShellFeature(3, name, 2.0),
                        ),
                    ),
                )
                """.trimIndent()
            val outcome = KStepScriptHost.eval(script) as KStepScriptOutcome.RuntimeError
            outcome.code shouldBe "KSTEP-S-011"
            outcome.message shouldContain "was merged by feature[3]"
        }

        "generatedFaces fails predictably when the native bridge is unavailable".config(enabled = !occt) {
            shouldThrow<OcctUnavailableException> {
                OcctKernel.extrudeProfileNamed(rect(), 10.0, listOf(ProfileEdge(0)))
            }
        }
    })
