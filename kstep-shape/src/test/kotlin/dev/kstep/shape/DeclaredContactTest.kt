package dev.kstep.shape

import dev.kstep.shape.PlacementFixtures.pd
import dev.kstep.shape.PlacementFixtures.usage
import dev.kstep.shape.kinematics.KinematicsException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** `contact(a, b)` (ADR-0219). */
class DeclaredContactTest :
    StringSpec({
        val asm = pd("ASM")
        val unit = pd("UNIT")
        val a = usage("U-A", asm, pd("A"))
        val sub = usage("U-SUB", asm, unit)
        val inner = usage("U-INNER", unit, pd("I"))
        val roots: List<Any> = listOf(a, sub, inner)

        "a declared contact holds for both orders and for what is inside a sub-assembly" {
            val rules = ContactRules(listOf(DeclaredContact(a, sub)))
            rules.allows(listOf(a), listOf(sub, inner)) shouldBe true
            rules.allows(listOf(sub, inner), listOf(a)) shouldBe true
            rules.allows(listOf(sub), listOf(sub, inner)) shouldBe false
            rules.allows(listOf(a), listOf(inner)) shouldBe false
            ContactRules(emptyList()).allows(listOf(a), listOf(sub)) shouldBe false
        }

        "a contact inside a sub-assembly used twice holds within each use only" {
            val top = pd("TOP")
            val module = pd("MODULE")
            val pair = pd("PAIR")
            val carrier = pd("CARRIER")
            val u1 = usage("U1", top, pair)
            val u2 = usage("U2", top, pair)
            val nut = usage("U-NUT", pair, pd("NUT"))
            val bolt = usage("U-BOLT", pair, pd("BOLT"))
            val rules = ContactRules(listOf(DeclaredContact(nut, bolt)))
            for (unitUsage in listOf(u1, u2)) {
                rules.allows(listOf(unitUsage, nut), listOf(unitUsage, bolt)) shouldBe true
                rules.allows(listOf(unitUsage, bolt), listOf(unitUsage, nut)) shouldBe true
            }
            rules.allows(listOf(u1, nut), listOf(u2, bolt)) shouldBe false
            rules.allows(listOf(u2, bolt), listOf(u1, nut)) shouldBe false
            rules.allows(listOf(u1, bolt), listOf(u2, nut)) shouldBe false
            rules.allows(listOf(u2, nut), listOf(u1, bolt)) shouldBe false

            // Nested: the screw sits one level below the assembly that holds the nut.
            val inPair = usage("U-CARRIER", pair, carrier)
            val screw = usage("U-SCREW", carrier, pd("SCREW"))
            val nested = ContactRules(listOf(DeclaredContact(nut, screw)))
            nested.allows(listOf(u1, nut), listOf(u1, inPair, screw)) shouldBe true
            nested.allows(listOf(u1, inPair, screw), listOf(u1, nut)) shouldBe true
            nested.allows(listOf(u1, nut), listOf(u2, inPair, screw)) shouldBe false
            nested.allows(listOf(u2, inPair, screw), listOf(u1, nut)) shouldBe false

            // Two different units in a module that is used twice: the module has to be the same one.
            val m1 = usage("M1", top, module)
            val m2 = usage("M2", top, module)
            val left = usage("U-LEFT", module, pair)
            val right = usage("U-RIGHT", module, carrier)
            val across = ContactRules(listOf(DeclaredContact(nut, screw)))
            across.allows(listOf(m1, left, nut), listOf(m1, right, screw)) shouldBe true
            across.allows(listOf(m1, right, screw), listOf(m1, left, nut)) shouldBe true
            across.allows(listOf(m1, left, nut), listOf(m2, right, screw)) shouldBe false
            across.allows(listOf(m2, right, screw), listOf(m1, left, nut)) shouldBe false
        }

        "self, twice, swapped twice, unregistered and too many are KSTEP-K-014" {
            val other = usage("U-X", asm, pd("X"))
            val many = List(ContactStructure.MAX_CONTACTS + 1) { DeclaredContact(a, sub) }
            val cases =
                listOf(
                    listOf(DeclaredContact(a, a)),
                    listOf(DeclaredContact(a, sub), DeclaredContact(a, sub)),
                    listOf(DeclaredContact(a, sub), DeclaredContact(sub, a)),
                    listOf(DeclaredContact(a, other)),
                    many,
                )
            for (contacts in cases) {
                shouldThrow<KinematicsException> { ContactStructure.validate(contacts, roots) }.code shouldBe
                    "KSTEP-K-014"
            }
            ContactStructure.validate(listOf(DeclaredContact(a, inner), DeclaredContact(a, sub)), roots)
        }
    })
