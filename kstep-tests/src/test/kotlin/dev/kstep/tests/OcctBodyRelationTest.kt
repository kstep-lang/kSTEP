package dev.kstep.tests

import dev.kstep.geometry.BodyRelation
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.Placement
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.UndeterminedReason
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

/** [OcctKernel.bodyRelation] (ADR-0216) on bodies with known results. */
class OcctBodyRelationTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 120.seconds

        fun box(
            x: Double,
            y: Double = 0.0,
            z: Double = 0.0,
            dx: Double = 10.0,
            dy: Double = 10.0,
            dz: Double = 10.0,
        ): OcctShape = OcctKernel.makeBox(dx, dy, dz).use { OcctKernel.translate(it, x, y, z) }

        /** Both orders, twice each: the result must not depend on either. */
        fun relation(
            a: OcctShape,
            b: OcctShape,
        ): BodyRelation {
            val first = OcctKernel.bodyRelation(a, b)
            for (again in listOf(OcctKernel.bodyRelation(b, a), OcctKernel.bodyRelation(a, b))) {
                again::class shouldBe first::class
                if (first is BodyRelation.Overlap) {
                    (again as BodyRelation.Overlap).volumeMm3!! shouldBe (first.volumeMm3!! plusOrMinus 1e-6)
                }
                if (first is BodyRelation.Separate) {
                    (again as BodyRelation.Separate).distanceMm shouldBe (first.distanceMm plusOrMinus 1e-9)
                }
            }
            return first
        }

        fun related(
            a: OcctShape,
            b: OcctShape,
        ): BodyRelation = a.use { b.use { relation(a, b) } }

        fun volume(r: BodyRelation): Double = r.shouldBeInstanceOf<BodyRelation.Overlap>().volumeMm3.shouldNotBeNull()

        fun distance(r: BodyRelation): Double = r.shouldBeInstanceOf<BodyRelation.Separate>().distanceMm

        "overlap, the three kinds of contact and two distances".config(enabled = available, timeout = limit) {
            volume(related(box(0.0), box(5.0))) shouldBe (500.0 plusOrMinus 1e-6)
            related(box(0.0), box(10.0)) shouldBe BodyRelation.Contact
            related(box(0.0), box(10.0, 10.0)) shouldBe BodyRelation.Contact
            related(box(0.0), box(10.0, 10.0, 10.0)) shouldBe BodyRelation.Contact
            distance(related(box(0.0), box(11.0))) shouldBe (1.0 plusOrMinus 1e-9)
            distance(related(box(0.0), box(13.0, 14.0))) shouldBe (5.0 plusOrMinus 1e-9)
        }

        "a body inside another and identical bodies".config(enabled = available, timeout = limit) {
            volume(related(box(0.0), box(4.0, 4.0, 4.0, 2.0, 2.0, 2.0))) shouldBe (8.0 plusOrMinus 1e-6)
            volume(related(box(0.0), box(0.0))) shouldBe (1000.0 plusOrMinus 1e-6)
        }

        "thin overlaps down to 0.001 mm are found, 1e-6 mm is a contact".config(enabled = available, timeout = limit) {
            for (t in listOf(0.01, 0.001)) {
                volume(related(box(0.0), box(10.0 - t))) shouldBe (100.0 * t plusOrMinus 1e-6)
                val turn = Placement.rotationZ(33.0).then(Placement.rotationX(17.0))
                val turned =
                    box(0.0).use { a ->
                        box(10.0 - t).use { b ->
                            OcctKernel.transformed(a, turn) to OcctKernel.transformed(b, turn)
                        }
                    }
                volume(related(turned.first, turned.second)) shouldBe (100.0 * t plusOrMinus 1e-5)
            }
            related(box(0.0), box(10.0 - 1e-6)) shouldBe BodyRelation.Contact
        }

        "a pin in a bore touches, keeps a gap or penetrates".config(enabled = available, timeout = limit) {
            fun plate(): OcctShape =
                box(-10.0, -10.0, 0.0, 20.0, 20.0, 10.0).use { block ->
                    OcctKernel.makeCylinder(3.0, 10.0).use { bore -> OcctKernel.cut(block, bore) }
                }

            related(plate(), OcctKernel.makeCylinder(3.0, 10.0)) shouldBe BodyRelation.Contact
            distance(related(plate(), OcctKernel.makeCylinder(2.99, 10.0))) shouldBe (0.01 plusOrMinus 1e-7)
            volume(related(plate(), OcctKernel.makeCylinder(3.01, 10.0))) shouldBe (0.0601 * PI * 10 plusOrMinus 1e-3)
        }

        "a rod through a fork has two common bodies".config(enabled = available, timeout = limit) {
            val fork =
                box(0.0, 0.0, 0.0, 30.0, 10.0, 30.0).use { block ->
                    box(10.0, -1.0, 10.0, 10.0, 12.0, 21.0).use { slot -> OcctKernel.cut(block, slot) }
                }
            volume(related(fork, box(-5.0, 3.0, 18.0, 40.0, 4.0, 4.0))) shouldBe (320.0 plusOrMinus 1e-6)
        }

        "a solid of a compound inside another body is found".config(enabled = available, timeout = limit) {
            val compound =
                box(100.0, 0.0, 0.0, 1.0, 1.0, 1.0).use { far ->
                    box(2.0, 2.0, 2.0, 2.0, 2.0, 2.0).use { inner -> OcctKernel.compound(listOf(far, inner)) }
                }
            volume(related(box(0.0), compound)) shouldBe (8.0 plusOrMinus 1e-6)
        }

        "a body in the cavity of a hollow body keeps its distance".config(enabled = available, timeout = limit) {
            // A cup: a cube with one face opened and walls of 2 mm.
            val hollow = box(0.0, 0.0, 0.0, 20.0, 20.0, 20.0).use { outer -> OcctKernel.shell(outer, listOf(0), 2.0) }
            distance(related(hollow, box(9.0, 9.0, 9.0, 2.0, 2.0, 2.0))) shouldBe (7.0 plusOrMinus 1e-9)
        }

        "too many faces or solid pairs and a shape without a solid are undetermined"
            .config(enabled = available, timeout = limit) {
                fun row(
                    count: Int,
                    offsetY: Double = 0.0,
                ): OcctShape {
                    val parts = List(count) { box(it * 20.0, offsetY) }
                    return try {
                        OcctKernel.compound(parts)
                    } finally {
                        parts.forEach { it.close() }
                    }
                }

                // Two prisms with 500 sides are 1004 faces.
                fun prism(x: Double): OcctShape =
                    OcctKernel.extrudeProfile(
                        List(500) { i ->
                            val angle = 2.0 * PI * i / 500
                            ProfilePoint(x + 50.0 * cos(angle), 50.0 * sin(angle))
                        },
                        10.0,
                    )
                val large =
                    prism(0.0).use { a -> prism(200.0).use { b -> OcctKernel.compound(listOf(a, b)) } }
                related(large, box(0.0)) shouldBe BodyRelation.Undetermined(UndeterminedReason.TOO_MANY_FACES)
                related(row(17), row(17)) shouldBe BodyRelation.Undetermined(UndeterminedReason.TOO_MANY_SOLIDS)
                related(OcctKernel.makeHelix(3.0, 2.0, 4.0), box(0.0)) shouldBe
                    BodyRelation.Undetermined(UndeterminedReason.NO_SOLID)
            }

        "the outer box contains the shape, and a shape is not related to itself"
            .config(enabled = available, timeout = limit) {
                OcctKernel.makeCylinder(3.0, 10.0).use { pin ->
                    val outer = OcctKernel.outerBox(pin).shouldNotBeNull()
                    val exact = pin.boundingBox.shouldNotBeNull()
                    (outer.minX <= exact.minX && outer.maxX >= exact.maxX && outer.maxZ >= exact.maxZ) shouldBe true
                    shouldThrow<IllegalArgumentException> { OcctKernel.bodyRelation(pin, pin) }
                }
            }
    })
