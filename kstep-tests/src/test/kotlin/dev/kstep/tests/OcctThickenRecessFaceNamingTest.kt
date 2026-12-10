package dev.kstep.tests

import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.RecessFeature
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.feature.ThickenFeature
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

/**
 * Welle L8 (ADR-0139): face history through thicken and recess, and the message for a negative thicken distance.
 * The 40x30 block (height 10) is thickened or recessed on its lateral face x = 40.
 */
class OcctThickenRecessFaceNamingTest :
    StringSpec({
        val occt = OcctKernel.availability() is OcctAvailability.Available

        fun rect() =
            listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))

        val side = GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.SIDE, 1)
        val endCap = GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.END, 1)

        fun sequence(
            derived: (GeneratedFaces) -> dev.kstep.geometry.feature.DerivedFeature,
            shellThickness: Double,
        ) = FeatureSequence(
            listOf(
                ExtrudeFeature(rect(), 10.0),
                derived(side),
                ShellFeature(1, endCap, shellThickness),
            ),
        )

        "a box records six distinct face images through thicken and recess".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeBox(20.0, 20.0, 10.0).use { box ->
                val top = box.faces.single { it.normal != null && kotlin.math.abs(it.normal!!.z - 1.0) < 1e-9 }.index
                for (op in listOf<(Int) -> dev.kstep.geometry.TrackedShape>(
                    { OcctKernel.thickenWithHistory(box, listOf(it), 2.0) },
                    { OcctKernel.recessWithHistory(box, listOf(it), 2.0) },
                )) {
                    op(top).use { tracked ->
                        val faces = tracked.history.faceOperands!!.single()
                        faces.size shouldBe 6
                        faces.flatMap { it.resultEdges }.size shouldBe 6
                    }
                }
            }
        }

        "a face named at the extrusion is followed through a thicken into the shell".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val seq = sequence({ ThickenFeature(0, it, 2.0) }, 1.0)
            FeatureRebuilder.rebuild(seq).use { it.final.topology.faces shouldBe 11 }
            // changing the distance rebuilds and the name still resolves
            FeatureRebuilder.rebuild(sequence({ ThickenFeature(0, it, 3.0) }, 1.0)).use {
                it.final.topology.faces shouldBe
                    11
            }
        }

        "a face named at the extrusion is followed through a recess into the shell".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            FeatureRebuilder.rebuild(sequence({ RecessFeature(0, it, 2.0) }, 1.0)).use {
                it.final.topology.faces shouldBe
                    11
            }
            FeatureRebuilder.rebuild(sequence({ RecessFeature(0, it, 3.0) }, 1.0)).use {
                it.final.topology.faces shouldBe
                    11
            }
        }

        "a negative thicken distance names recess in its message (ADR-0139)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeBox(20.0, 20.0, 10.0).use { box ->
                val top = box.faces.single { it.normal != null && kotlin.math.abs(it.normal!!.z - 1.0) < 1e-9 }.index
                val e = shouldThrow<IllegalArgumentException> { OcctKernel.thicken(box, listOf(top), -2.0) }
                e.message!! shouldContain "recess"
                e.message!! shouldContain "ADR-0139"
            }
        }

        "thicken of a cylinder mantle stays refused while recess takes it (ADR-0140)".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            OcctKernel.makeCylinder(10.0, 20.0).use { c ->
                val mantle = c.faces.single { it.kind == dev.kstep.geometry.select.FaceKind.CYLINDER }.index
                shouldThrow<IllegalArgumentException> { OcctKernel.thicken(c, listOf(mantle), 2.0) }
                    .message!! shouldContain "planar"
                OcctKernel.recessWithHistory(c, listOf(mantle), 2.0).use {
                    it.history.faceOperands!!
                        .single()
                        .size shouldBe 3
                }
            }
        }
    })
