package dev.kstep.tests

import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.FeatureHistory
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Point3
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.tan
import kotlin.time.Duration.Companion.seconds

/**
 * Welle L7 (ADR-0138): persistent FACE names through a draft. The 40x30 block (height 10) is drafted on its lateral face
 * x = 40 by 5 degrees about z = 0: V = 30 * (40 * 10 - tan(5) * 10^2 / 2) = 11868.8. The shell then opens the END cap
 * that is named at the extrusion and followed through the draft.
 */
class OcctDraftFaceNamingTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val neutral = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z)
        val t5 = tan(5.0 * PI / 180.0)

        fun rect(w: Double) =
            listOf(ProfilePoint(0.0, 0.0), ProfilePoint(w, 0.0), ProfilePoint(w, 30.0), ProfilePoint(0.0, 30.0))

        fun sequence(w: Double) =
            FeatureSequence(
                listOf(
                    ExtrudeFeature(rect(w), 10.0),
                    DraftFeature(0, GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.SIDE, 1), 5.0, neutral),
                    ShellFeature(1, GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.END, 1), 2.0),
                ),
            )

        "a face named at the extrusion is followed through the draft into the shell".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            FeatureRebuilder.rebuild(sequence(40.0)).use { rebuilt ->
                val shape = rebuilt.final
                shape.topology.faces shouldBe 11
                // opened plate: the open rim lies at z = 10 and looks up
                shape.faces.count {
                    it.normal != null &&
                        abs(it.normal!!.z - 1.0) < 1e-9 &&
                        abs(it.centroid.z - 10.0) < 1e-5
                } shouldBe
                    1
                val drafted = 30.0 * (40.0 * 10.0 - t5 * 50.0)
                (shape.volume < drafted) shouldBe true
                (shape.volume > 0.0) shouldBe true
            }
        }

        "the name holds when the width changes and the history is rebuilt".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val h = FeatureHistory(sequence(40.0))
            h.rebuild().use { it.final.topology.faces shouldBe 11 }
            h.update(0) { (it as ExtrudeFeature).copy(profile = rect(30.0)) }
            h.rebuild().use { rebuilt ->
                rebuilt.final.topology.faces shouldBe 11
                rebuilt.final.faces.count {
                    it.normal != null &&
                        abs(it.normal!!.z - 1.0) < 1e-9 &&
                        abs(it.centroid.z - 10.0) < 1e-5
                } shouldBe
                    1
            }
        }

        "the draft alone is still the hand-computed wedge when a name reaches it directly".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val seq = FeatureSequence(sequence(40.0).features.take(2))
            FeatureRebuilder.rebuild(seq).use { it.final.volume shouldBe (30.0 * (400.0 - t5 * 50.0) plusOrMinus 1e-6) }
        }

        "thicken and recess record one face fate per input face (ADR-0139)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeBox(20.0, 20.0, 10.0).use { box ->
                val top = box.faces.single { it.normal != null && abs(it.normal!!.z - 1.0) < 1e-9 }.index
                OcctKernel.thickenWithHistory(box, listOf(top), 1.0).use {
                    it.history.faceOperands!!
                        .single()
                        .size shouldBe 6
                    it.history.operands shouldNotBe null
                }
                OcctKernel.recessWithHistory(box, listOf(top), 1.0).use {
                    it.history.faceOperands!!
                        .single()
                        .size shouldBe 6
                }
            }
        }

        "a draft of a box records one face fate per input face".config(enabled = occt, timeout = 120.seconds) {
            OcctKernel.makeBox(20.0, 20.0, 10.0).use { box ->
                val side = box.faces.single { it.normal != null && abs(it.normal!!.x - 1.0) < 1e-9 }.index
                OcctKernel.draftWithHistory(box, listOf(side), 5.0, neutral).use { tracked ->
                    val faces = tracked.history.faceOperands!!.single()
                    faces.size shouldBe 6
                    faces.flatMap { it.resultEdges }.toSet().size shouldBe 6
                }
            }
        }
    })
