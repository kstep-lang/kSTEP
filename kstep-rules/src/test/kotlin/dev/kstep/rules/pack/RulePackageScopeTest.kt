package dev.kstep.rules.pack

import dev.kstep.rules.pack.RulePackageValidity.EXPIRED
import dev.kstep.rules.pack.RulePackageValidity.NOT_YET_VALID
import dev.kstep.rules.pack.RulePackageValidity.VALID
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate

class RulePackageScopeTest :
    FunSpec({
        // Invented package: valid 2026-03-01 to 2027-02-28, DE and AT, machinery.
        val rulePackage = decode(document())

        fun day(text: String) = LocalDate.parse(text)

        test("both ends of the validity are inclusive") {
            rulePackage.validityOn(day("2026-02-28")) shouldBe NOT_YET_VALID
            rulePackage.validityOn(day("2026-03-01")) shouldBe VALID
            rulePackage.validityOn(day("2026-03-02")) shouldBe VALID
            rulePackage.validityOn(day("2027-02-27")) shouldBe VALID
            rulePackage.validityOn(day("2027-02-28")) shouldBe VALID
            rulePackage.validityOn(day("2027-03-01")) shouldBe EXPIRED
        }

        test("without validUntil a package does not expire") {
            val open = decode(document("validUntil" to null))
            open.validityOn(day("2026-02-28")) shouldBe NOT_YET_VALID
            open.validityOn(day("9999-12-31")) shouldBe VALID
        }

        test("jurisdiction and sector are compared exactly") {
            val scope = RulePackageScope("DE", "machinery")
            scope.coversJurisdiction(rulePackage) shouldBe true
            scope.coversSector(rulePackage) shouldBe true
            val other = RulePackageScope("CH", "vehicles")
            other.coversJurisdiction(rulePackage) shouldBe false
            other.coversSector(rulePackage) shouldBe false
        }

        test("'*' in a package covers every value, 'EU' does not cover 'DE' and the other way round") {
            val any = decode(document("jurisdictions" to """["*"]""", "sectors" to """["*"]"""))
            RulePackageScope("CH", "vehicles").coversJurisdiction(any) shouldBe true
            RulePackageScope("CH", "vehicles").coversSector(any) shouldBe true
            val eu = decode(document("jurisdictions" to """["EU"]"""))
            RulePackageScope("DE", "machinery").coversJurisdiction(eu) shouldBe false
            RulePackageScope("EU", "machinery").coversJurisdiction(rulePackage) shouldBe false
        }

        test("a project names exactly one jurisdiction and one sector") {
            val bad =
                listOf(
                    "*" to "machinery",
                    "de" to "machinery",
                    "" to "machinery",
                    "DEU" to "machinery",
                    "DE" to "*",
                    "DE" to "",
                    "DE" to "Machinery",
                )
            for ((jurisdiction, sector) in bad) {
                withClue("$jurisdiction/$sector") {
                    shouldThrow<IllegalArgumentException> { RulePackageScope(jurisdiction, sector) }
                }
            }
        }

        // ADR-0205: a skeleton is judged exactly like a package.
        test("validity and scope of a skeleton") {
            val skeleton = RuleSkeletonFormat.decode(skeletonDocument().toByteArray())
            skeleton.validityOn(day("2026-02-28")) shouldBe NOT_YET_VALID
            skeleton.validityOn(day("2026-03-01")) shouldBe VALID
            skeleton.validityOn(day("2027-03-01")) shouldBe EXPIRED
            RulePackageScope("DE", "machinery").coversJurisdiction(skeleton) shouldBe true
            RulePackageScope("CH", "vehicles").coversSector(skeleton) shouldBe false
        }
    })
