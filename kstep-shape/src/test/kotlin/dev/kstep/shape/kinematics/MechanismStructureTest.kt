package dev.kstep.shape.kinematics

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.PlacementFixtures
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

private fun single(
    assembly: ProductDefinition,
    usage: NextAssemblyUsageOccurrence,
    name: String = "m",
): Mechanism = Mechanism(assembly, name, listOf(Link("ground", listOf(usage), true)), emptyList(), emptyList())

private fun refused(
    code: String,
    mechanisms: () -> List<Mechanism>,
    roots: List<Any>,
) {
    shouldThrow<KinematicsException> { MechanismStructure.validate(mechanisms(), roots) }.code shouldBe code
}

/** Mechanisms against the registered usages of a model (ADR-0218). */
class MechanismStructureTest :
    StringSpec({
        val asm = PlacementFixtures.pd("ASM")
        val other = PlacementFixtures.pd("OTHER")
        val part = PlacementFixtures.pd("P")
        val u1 = PlacementFixtures.usage("U1", asm, part)
        val u2 = PlacementFixtures.usage("U2", asm, part)

        "a complete declaration passes, also with one part used twice" {
            val g = Link("ground", listOf(u1), true)
            val a = Link("a", listOf(u2), false)
            val j = Joint("j", JointKind.PRISMATIC, g, a, dev.kstep.shape.Vec3.ZERO, dev.kstep.shape.Vec3.X, null, null)
            MechanismStructure.validate(
                listOf(Mechanism(asm, "m", listOf(g, a), listOf(j), emptyList())),
                listOf(u1, u2),
            )
        }

        "K-003: not in the assembly, not registered, in no link" {
            val foreign = PlacementFixtures.usage("F", other, part)
            refused("KSTEP-K-003", { listOf(single(asm, foreign)) }, listOf(u1, foreign))
            refused("KSTEP-K-003", { listOf(single(asm, u1)) }, emptyList())
            refused("KSTEP-K-003", { listOf(single(asm, u1)) }, listOf(u1, u2))
        }

        "K-002: a second mechanism of an assembly and a joint id in two mechanisms" {
            refused("KSTEP-K-002", { listOf(single(asm, u1), single(asm, u1, "n")) }, listOf(u1))
            val o1 = PlacementFixtures.usage("O1", other, part)
            val o2 = PlacementFixtures.usage("O2", other, part)

            fun mechanism(
                assembly: ProductDefinition,
                a: NextAssemblyUsageOccurrence,
                b: NextAssemblyUsageOccurrence,
            ): Mechanism {
                val g = Link("ground", listOf(a), true)
                val l = Link("l", listOf(b), false)
                val j =
                    Joint("j", JointKind.PRISMATIC, g, l, dev.kstep.shape.Vec3.ZERO, dev.kstep.shape.Vec3.X, null, null)
                return Mechanism(assembly, "m", listOf(g, l), listOf(j), emptyList())
            }
            refused(
                "KSTEP-K-002",
                { listOf(mechanism(asm, u1, u2), mechanism(other, o1, o2)) },
                listOf(u1, u2, o1, o2),
            )
        }

        "K-011: the assembly or a parent above it is used twice, or a cycle" {
            val top = PlacementFixtures.pd("TOP")
            val grand = PlacementFixtures.pd("GRAND")
            val a1 = PlacementFixtures.usage("A1", top, asm)
            val a2 = PlacementFixtures.usage("A2", top, asm)
            refused("KSTEP-K-011", { listOf(single(asm, u1)) }, listOf(u1, a1, a2))
            val t1 = PlacementFixtures.usage("T1", grand, top)
            val t2 = PlacementFixtures.usage("T2", grand, top)
            refused("KSTEP-K-011", { listOf(single(asm, u1)) }, listOf(u1, a1, t1, t2))
            val back = PlacementFixtures.usage("B", asm, top)
            refused("KSTEP-K-003", { listOf(single(asm, u1)) }, listOf(u1, a1, back))
            val g = {
                listOf(
                    Mechanism(asm, "m", listOf(Link("ground", listOf(u1, back), true)), emptyList(), emptyList()),
                )
            }
            refused("KSTEP-K-011", g, listOf(u1, a1, back))
            MechanismStructure.validate(listOf(single(asm, u1)), listOf(u1, a1))
        }

        "K-012: more than eight mechanisms" {
            refused("KSTEP-K-012", { (1..9).map { single(asm, u1, "m$it") } }, listOf(u1))
        }
    })
