package dev.kstep.rules.report

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.time.LocalDate

class VerdictTest :
    FunSpec({
        val effective = Waiver("ok", "me", AS_OF.minusDays(5), AS_OF.plusDays(5))
        val expired = Waiver("ok", "me", AS_OF.minusDays(5), AS_OF.minusDays(1))
        val future = Waiver("ok", "me", AS_OF.plusDays(1))

        // name -> (result, contributes: open violation, not checked, checked, violated)
        val kinds: Map<String, RuleResult> =
            mapOf(
                "satisfied" to result(RuleStatus.SATISFIED),
                "not_applicable" to result(RuleStatus.NOT_APPLICABLE),
                "not_checked" to result(RuleStatus.NOT_CHECKED),
                "violated" to result(RuleStatus.VIOLATED),
                "violated-waived" to result(RuleStatus.VIOLATED, waiver = effective),
                "violated-expired" to result(RuleStatus.VIOLATED, waiver = expired),
                "violated-future" to result(RuleStatus.VIOLATED, waiver = future),
            )
        val open = setOf("violated", "violated-expired", "violated-future")

        test("every combination of result kinds follows the precedence table") {
            val names = kinds.keys.toList()
            for (mask in 0 until (1 shl names.size)) {
                val chosen = names.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
                val expected =
                    when {
                        chosen.any { it in open } -> Verdict.VIOLATED
                        "not_checked" in chosen -> Verdict.INCOMPLETE
                        "satisfied" !in chosen && "violated-waived" !in chosen -> Verdict.INCOMPLETE
                        "violated-waived" in chosen -> Verdict.PASSED_WITH_WAIVERS
                        else -> Verdict.PASSED
                    }
                val results = chosen.map { kinds.getValue(it) }
                Verdict.of(results, AS_OF) shouldBe expected
                Verdict.of(results.reversed(), AS_OF) shouldBe expected
                if ("not_checked" in chosen) {
                    Verdict.of(results, AS_OF) shouldNotBe Verdict.PASSED
                    Verdict.of(results, AS_OF) shouldNotBe Verdict.PASSED_WITH_WAIVERS
                }
            }
        }

        test("a waiver applies from 'on' to 'until', both included") {
            val day = LocalDate.of(2027, 3, 10)
            val waiver = Waiver("ok", "me", day, day.plusDays(2))
            waiver.isEffective(day.minusDays(1)) shouldBe false
            waiver.isEffective(day) shouldBe true
            waiver.isEffective(day.plusDays(2)) shouldBe true
            waiver.isEffective(day.plusDays(3)) shouldBe false
            Waiver("ok", "me", day).isEffective(day.plusYears(100)) shouldBe true
        }

        test("the status stays violated under a waiver, and the report computes the verdict") {
            val report = report(listOf(kinds.getValue("violated-waived")))
            report.results.single().status shouldBe RuleStatus.VIOLATED
            report.verdict shouldBe Verdict.PASSED_WITH_WAIVERS
        }
    })
