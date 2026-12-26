package dev.kstep.rules.report

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate

class StatementTextTest :
    FunSpec({
        val on = LocalDate.of(2026, 2, 1)
        val until = LocalDate.of(2026, 2, 10)
        val limited = Waiver("why", "I. B.", on, until)
        val endless = Waiver("why", "I. B.", on)

        test("the state follows the days, both ends included") {
            limited.stateOn(on.minusDays(1)) shouldBe WaiverState.NOT_YET_VALID
            limited.stateOn(on) shouldBe WaiverState.EFFECTIVE
            limited.stateOn(until) shouldBe WaiverState.EFFECTIVE
            limited.stateOn(until.plusDays(1)) shouldBe WaiverState.EXPIRED
            endless.stateOn(LocalDate.of(9999, 1, 1)) shouldBe WaiverState.EFFECTIVE
            for (waiver in listOf(limited, endless)) {
                for (offset in -2L..12L) {
                    val day = on.plusDays(offset)
                    waiver.isEffective(day) shouldBe (waiver.stateOn(day) == WaiverState.EFFECTIVE)
                }
            }
        }

        test("the lines of a waiver") {
            fun line(
                waiver: Waiver,
                day: LocalDate,
            ) = result(RuleStatus.VIOLATED, waiver = waiver).statementLines(day)

            line(limited, on) shouldBe listOf("waived by I. B. on 2026-02-01 until 2026-02-10: why")
            line(endless, on) shouldBe listOf("waived by I. B. on 2026-02-01, no end date: why")
            line(limited, until.plusDays(1)) shouldBe
                listOf("waiver EXPIRED on 2026-02-10, by I. B. on 2026-02-01: why")
            line(limited, on.minusDays(1)) shouldBe
                listOf("waiver NOT YET VALID before 2026-02-01, by I. B., until 2026-02-10: why")
            result(RuleStatus.SATISFIED).statementLines(on) shouldBe emptyList()
        }

        test("the line of an attestation and the counts") {
            val hash = "a".repeat(64)
            val attested =
                result(RuleStatus.SATISFIED)
                    .copy(attestation = Attestation("A. T.", on, Evidence("e/x.pdf", hash)))
            attested.statementLines(on) shouldBe
                listOf("attested by A. T. on 2026-02-01, evidence e/x.pdf sha256 $hash")
            val report =
                VerifyReport.of(
                    tool = ToolInfo("kstep", "test"),
                    asOf = until,
                    results =
                        listOf(
                            attested,
                            result(RuleStatus.VIOLATED, waiver = limited),
                            result(RuleStatus.VIOLATED, waiver = Waiver("w", "x", on, on)),
                        ),
                )
            report.statementCounts() shouldBe StatementCounts(waived = 1, waiversNotEffective = 1, attested = 1)
            report.statementCounts().text() shouldBe
                "Statements (not checked by kSTEP): 1 waived, 1 waivers not effective, 1 attested"
            StatementCounts(0, 0, 0).isEmpty shouldBe true
        }
    })
