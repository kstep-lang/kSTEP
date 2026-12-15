package dev.kstep.tests

import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfileLoop
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.ProfileRegion
import dev.kstep.geometry.ProfileSegment
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.EdgeReference
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.ExtrudeRegionFeature
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.SelectEdges
import dev.kstep.geometry.feature.SelectedChamferFeature
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.TrackedEdges
import dev.kstep.geometry.feature.TranslateFeature
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeKind
import dev.kstep.geometry.select.EdgeSelector
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.and
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

/** ADR-0160: edge names that a boolean merges with a foreign edge are refused; harmless coincidences are not. */
class OcctEdgeMergeNamingTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val rect =
            listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))

        // the top edge along y = 0: the one line that is parallel to X, at the largest z and the smallest y
        val topFront: EdgeSelector =
            Edges.parallelTo(Direction3.X) and Edges.atMax(Direction3.Z) and Edges.atMin(Direction3.Y)

        fun tracked(source: Int) = TrackedEdges(source, topFront, expected = 1)

        val generated = GeneratedEdges(0, listOf(ProfileEdge(0)), GeneratedRole.END, expected = 1)

        /** Block (feature 0) combined with a box at [x] (features 1, 2) into feature 3. */
        fun combined(
            op: BooleanOperation,
            x: Double,
            boxFirst: Boolean = false,
            dy: Double = 30.0,
            dz: Double = 10.0,
        ): List<Feature> =
            listOf(
                ExtrudeFeature(rect, 10.0),
                BoxFeature(20.0, dy, dz),
                TranslateFeature(1, x, 0.0, 0.0),
                if (boxFirst) BooleanFeature(op, 2, 0) else BooleanFeature(op, 0, 2),
            )

        fun refused(sequence: List<Feature>): FeatureRebuildException {
            val failure = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(FeatureSequence(sequence)) }
            val message = failure.message.orEmpty()
            message shouldContain "was merged by feature[${sequence.size - 2}] (BooleanFeature)"
            message shouldContain "ADR-0160"
            return failure
        }

        /** The name must resolve to exactly what selecting the same edge on the result resolves to. */
        fun sameAsDirect(
            prefix: List<Feature>,
            name: EdgeReference,
            direct: EdgeSelector,
        ) {
            fun volume(edges: EdgeReference) =
                FeatureRebuilder
                    .rebuild(FeatureSequence(prefix + SelectedChamferFeature(prefix.lastIndex, edges, 1.0)))
                    .use { it.final.volume }
            volume(name) shouldBe (volume(SelectEdges(direct, expected = 1)) plusOrMinus 1e-6)
        }

        "a tracked edge that a flush union lengthens is refused, in both operand orders".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            listOf(false, true).forEach { boxFirst ->
                val prefix = combined(BooleanOperation.UNION, 40.0, boxFirst)
                val failure = refused(prefix + SelectedFilletFeature(3, tracked(0), 2.0))
                failure.selectionFailure!!.message!! shouldContain "tracked edge"
            }
        }

        "a generated edge that a flush union lengthens is refused".config(enabled = occt, timeout = 120.seconds) {
            val failure = refused(combined(BooleanOperation.UNION, 40.0) + SelectedChamferFeature(3, generated, 1.0))
            failure.namingFailure!!.message!! shouldContain "generated edge"
        }

        "following the short edge of an inner flush box is refused, it would become the long edge".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            // S3b: box [0,20] inside the block; its top front edge ends up as the block's 40 mm edge
            refused(combined(BooleanOperation.UNION, 0.0) + SelectedFilletFeature(3, tracked(2), 2.0))
        }

        "the long edge of the block survives a union with an inner flush box".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val prefix = combined(BooleanOperation.UNION, 0.0)
            sameAsDirect(prefix, tracked(0), topFront)
            sameAsDirect(prefix, generated, topFront)
        }

        "a common that only trims both coincident edges keeps the names".config(enabled = occt, timeout = 120.seconds) {
            val prefix = combined(BooleanOperation.COMMON, 0.0)
            sameAsDirect(prefix, tracked(0), topFront)
            sameAsDirect(prefix, generated, topFront)
            sameAsDirect(prefix, tracked(2), topFront)
        }

        "a boss away from the named edge and a cut with coincident tool edges keep the names".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val boss =
                listOf(
                    ExtrudeFeature(rect, 10.0),
                    BoxFeature(10.0, 10.0, 5.0),
                    TranslateFeature(1, 10.0, 10.0, 10.0),
                    BooleanFeature(BooleanOperation.UNION, 0, 2),
                )
            val cut = combined(BooleanOperation.CUT, 0.0)
            sameAsDirect(cut, tracked(0), topFront)
            sameAsDirect(cut, generated, topFront)
            FeatureRebuilder.rebuild(FeatureSequence(boss + SelectedChamferFeature(3, tracked(0), 1.0))).use { a ->
                // 45 degree chamfer of size 1 on the 40 mm edge removes 0.5 * 40; block plus boss is 12500
                a.final.volume shouldBe (12500.0 - 20.0 plusOrMinus 1e-6)
            }
            FeatureRebuilder.rebuild(FeatureSequence(boss + SelectedChamferFeature(3, generated, 1.0))).use { a ->
                a.final.volume shouldBe (12500.0 - 20.0 plusOrMinus 1e-6)
            }
        }

        "a circular edge that a union closes to a full circle is refused".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            fun halfDisc(sign: Double) =
                ExtrudeRegionFeature(
                    ProfileRegion(
                        ProfileLoop(
                            listOf(
                                ProfileSegment.Arc(
                                    ProfilePoint(30.0 * sign, 0.0),
                                    ProfilePoint(0.0, 30.0 * sign),
                                    ProfilePoint(-30.0 * sign, 0.0),
                                ),
                                ProfileSegment.Line(ProfilePoint(-30.0 * sign, 0.0), ProfilePoint(30.0 * sign, 0.0)),
                            ),
                        ),
                    ),
                    10.0,
                )
            val topArc = Edges.ofType(EdgeKind.CIRCLE, 30.0) and Edges.atMax(Direction3.Z)
            val sequence =
                listOf(
                    halfDisc(1.0),
                    halfDisc(-1.0),
                    BooleanFeature(BooleanOperation.UNION, 0, 1),
                    SelectedFilletFeature(2, TrackedEdges(0, topArc, expected = 1), 2.0),
                )
            val failure = shouldThrow<FeatureRebuildException> { FeatureRebuilder.rebuild(FeatureSequence(sequence)) }
            failure.selectionFailure!!.message!! shouldContain "was merged by feature[2] (BooleanFeature)"
        }

        "the script host reports a merged edge name as KSTEP-S-011".config(enabled = occt, timeout = 120.seconds) {
            val script =
                """
                import dev.kstep.geometry.feature.*

                val rect = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))
                val name = GeneratedEdges(0, listOf(ProfileEdge(0)), GeneratedRole.END, expected = 1)
                FeatureRebuilder.rebuild(
                    FeatureSequence(
                        listOf(
                            ExtrudeFeature(rect, 10.0),
                            BoxFeature(20.0, 30.0, 10.0),
                            TranslateFeature(1, 40.0, 0.0, 0.0),
                            BooleanFeature(BooleanOperation.UNION, 0, 2),
                            SelectedChamferFeature(3, name, 1.0),
                        ),
                    ),
                )
                """.trimIndent()
            val outcome = KStepScriptHost.eval(script) as KStepScriptOutcome.RuntimeError
            outcome.code shouldBe "KSTEP-S-011"
            outcome.message shouldContain "was merged by feature[3]"
        }

        "edge merge naming fails predictably when the native bridge is unavailable".config(enabled = !occt) {
            shouldThrow<OcctUnavailableException> {
                OcctKernel.extrudeProfileNamed(rect, 10.0, listOf(ProfileEdge(0)))
            }
        }
    })
