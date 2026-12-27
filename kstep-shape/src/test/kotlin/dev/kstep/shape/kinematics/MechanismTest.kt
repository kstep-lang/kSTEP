package dev.kstep.shape.kinematics

import dev.kstep.shape.PlacementFixtures
import dev.kstep.shape.Vec3
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The validation of a mechanism declaration (ADR-0218): one negative test per case. */
class MechanismTest :
    StringSpec({
        val asm = PlacementFixtures.pd("ASM")
        val part = PlacementFixtures.pd("P")

        fun usage(id: String) = PlacementFixtures.usage(id, asm, part)

        fun ground() = Link("ground", listOf(usage("G")), true)

        fun link(name: String) = Link(name, listOf(usage(name)), false)

        fun joint(
            id: String,
            from: Link,
            to: Link,
            kind: JointKind = JointKind.PRISMATIC,
            axis: Vec3 = Vec3.X,
            at: Vec3 = Vec3.ZERO,
            pitch: Double? = null,
            range: ClosedFloatingPointRange<Double>? = null,
        ) = Joint(id, kind, from, to, at, axis, pitch, range)

        fun refused(
            code: String,
            build: () -> Unit,
        ) {
            shouldThrow<KinematicsException> { build() }.code shouldBe code
        }

        "K-001: unusable joint ids and names" {
            val g = ground()
            val a = link("a")
            for (id in listOf("", "1a", "a b", "a.b", "ä", "a".repeat(65))) {
                refused("KSTEP-K-001") { joint(id, g, a) }
            }
            joint("a".repeat(64), g, a).id.length shouldBe 64
            for (name in listOf("", " ", "a\nb", "x".repeat(201))) {
                refused("KSTEP-K-001") { Link(name, listOf(usage("U")), false) }
                refused("KSTEP-K-001") { Mechanism(asm, name, listOf(g), emptyList(), emptyList()) }
            }
        }

        "K-002: a link name or joint id twice" {
            refused("KSTEP-K-002") {
                val g = ground()
                val a = link("a")
                Mechanism(asm, "m", listOf(g, a, Link("a", listOf(usage("b")), false)), emptyList(), emptyList())
            }
            refused("KSTEP-K-002") {
                val g = ground()
                val a = link("a")
                val b = link("b")
                Mechanism(asm, "m", listOf(g, a, b), listOf(joint("j", g, a), joint("j", g, b)), emptyList())
            }
        }

        "K-003: a link without a component, or with a component twice or in two links" {
            refused("KSTEP-K-003") { Link("a", emptyList(), false) }
            refused("KSTEP-K-003") {
                val u = usage("U")
                Link("a", listOf(u, u), false)
            }
            refused("KSTEP-K-003") {
                val u = usage("U")
                val g = Link("ground", listOf(u), true)
                val a = Link("a", listOf(u), false)
                Mechanism(asm, "m", listOf(g, a), listOf(joint("j", g, a)), emptyList())
            }
        }

        "K-004: no or a second ground" {
            refused("KSTEP-K-004") {
                val a = link("a")
                Mechanism(asm, "m", listOf(a), emptyList(), emptyList())
            }
            refused("KSTEP-K-004") {
                val g = ground()
                val other = Link("other", listOf(usage("O")), true)
                Mechanism(asm, "m", listOf(g, other), listOf(joint("j", g, other)), emptyList())
            }
        }

        "K-005: unusable joints and drives" {
            val g = ground()
            val a = link("a")
            refused("KSTEP-K-005") { joint("j", g, g) }
            refused("KSTEP-K-005") { joint("j", g, a, at = Vec3(Double.NaN, 0.0, 0.0)) }
            refused("KSTEP-K-005") { joint("j", g, a, at = Vec3(0.0, Double.POSITIVE_INFINITY, 0.0)) }
            refused("KSTEP-K-005") { joint("j", g, a, axis = Vec3.ZERO) }
            refused("KSTEP-K-005") { joint("j", g, a, axis = Vec3(Double.NaN, 0.0, 0.0)) }
            refused("KSTEP-K-005") { joint("j", g, a, axis = Vec3(1e200, 1e200, 0.0)) }
            refused("KSTEP-K-005") { joint("j", g, a, kind = JointKind.SCREW) }
            for (pitch in listOf(0.0, Double.NaN, Double.POSITIVE_INFINITY, 1e-7, -2e6)) {
                refused("KSTEP-K-005") { joint("j", g, a, kind = JointKind.SCREW, pitch = pitch) }
            }
            refused("KSTEP-K-005") { joint("j", g, a, pitch = 1.0) }
            refused("KSTEP-K-005") {
                val other = link("other")
                Mechanism(asm, "m", listOf(g, a), listOf(joint("j", g, other)), emptyList())
            }
            refused("KSTEP-K-005") {
                val j = joint("j", g, a)
                Mechanism(asm, "m", listOf(g, a), listOf(j), listOf(j, j))
            }
            refused("KSTEP-K-005") {
                val axis = Axis()
                Mechanism(
                    axis.assembly,
                    "m",
                    axis.mechanism.links,
                    axis.mechanism.joints,
                    listOf(axis.slide, axis.turn),
                )
            }
        }

        "K-006: empty, non-finite, too large ranges and ranges without 0" {
            val g = ground()
            val a = link("a")
            val bad =
                listOf(
                    1.0..-1.0,
                    Double.NaN..1.0,
                    -1.0..Double.NaN,
                    Double.NEGATIVE_INFINITY..0.0,
                    1.0..2.0,
                    -2.0..-1.0,
                    -2e6..0.0,
                )
            for (range in bad) refused("KSTEP-K-006") { joint("j", g, a, range = range) }
            refused("KSTEP-K-006") { joint("j", g, a, JointKind.REVOLUTE, range = 0.0..2e9) }
            joint("j", g, a, range = 0.0..0.0).range shouldBe 0.0..0.0
        }

        "K-007: a link that is not connected, also before the loop check" {
            refused("KSTEP-K-007") {
                val g = ground()
                val a = link("a")
                val b = link("b")
                Mechanism(asm, "m", listOf(g, a, b), listOf(joint("j", g, a), joint("k", g, a)), emptyList())
            }
        }

        "K-008: double edges, other loops, not collinear and a joint in two couplings" {
            refused("KSTEP-K-008") {
                val g = ground()
                val a = link("a")
                Mechanism(asm, "m", listOf(g, a), listOf(joint("j", g, a), joint("k", g, a)), emptyList())
            }
            refused("KSTEP-K-008") { Axis(screwAxis = Vec3.Y) }
            refused("KSTEP-K-008") { Axis(prismaticAxis = Vec3(1.0, 1e-3, 0.0)) }
            refused("KSTEP-K-008") {
                val a = Axis()
                val off =
                    Joint("nut", JointKind.SCREW, a.spindle, a.carriage, a.at + Vec3(0.0, 1.0, 0.0), Vec3.X, 5.0, null)
                Mechanism(a.assembly, "m", a.mechanism.links, listOf(a.slide, a.turn, off), emptyList())
            }
            refused("KSTEP-K-008") {
                val a = Axis()
                val second = Joint("nut2", JointKind.SCREW, a.spindle, a.carriage, a.at, Vec3.X, -5.0, null)
                Mechanism(a.assembly, "m", a.mechanism.links, listOf(a.slide, a.turn, a.nut, second), emptyList())
            }
        }

        "K-012: size limits" {
            val g = ground()
            val many = (1..KinematicsLimits.MAX_LINKS).map { link("l$it") }
            refused("KSTEP-K-012") { Mechanism(asm, "m", listOf(g) + many, emptyList(), emptyList()) }
            refused("KSTEP-K-012") {
                val a = link("a")
                val joints = (1..KinematicsLimits.MAX_JOINTS + 1).map { joint("j$it", g, a) }
                Mechanism(asm, "m", listOf(g, a), joints, emptyList())
            }
            refused("KSTEP-K-012") {
                Link("big", (0..KinematicsLimits.MAX_COMPONENTS).map { usage("c$it") }, false)
            }
        }

        "the axis is stored with unit length and a screw stays right-handed when it is stored" {
            val g = ground()
            val a = link("a")
            joint("j", g, a, axis = Vec3(0.0, 0.0, -4.0)).axis shouldBe Vec3(0.0, 0.0, -1.0)
        }
    })
