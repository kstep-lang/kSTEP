package dev.kstep.tests

import dev.kstep.rules.report.Attestation
import dev.kstep.rules.report.Evidence
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Subject
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.Waiver
import dev.kstep.script.RuleStatementEvaluator
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.LocalDate

/** ADR-0200 D3 to D5: what `waive` and `attest` do to evaluated results, without OCCT. */
class RuleStatementEvaluatorTest :
    FunSpec({
        val day = LocalDate.of(2026, 3, 1)
        val waiver = Waiver("REASON", "I. B.", day, day.plusDays(9))
        val attestation = Attestation("A. T.", day, Evidence("e.txt", "a".repeat(64)))
        val rule = "local#R"

        fun result(
            status: RuleStatus,
            id: String = rule,
        ) = RuleResult(
            id,
            "requirement",
            Subject("model", "R"),
            status,
            reason = if (status == RuleStatus.SATISFIED) null else "because",
        )

        fun waive(
            results: List<RuleResult>,
            manual: Set<String> = emptySet(),
        ) = RuleStatementEvaluator.apply(results, manual, mapOf(rule to waiver), emptyMap())

        fun attest(
            results: List<RuleResult>,
            manual: Set<String> = emptySet(),
        ) = RuleStatementEvaluator.apply(results, manual, emptyMap(), mapOf(rule to attestation))

        fun List<RuleResult>.summary() = map { it.rule to it.status }

        test("without statements the list comes back unchanged") {
            val results = listOf(result(RuleStatus.VIOLATED), result(RuleStatus.SATISFIED, "local#S"))
            RuleStatementEvaluator.apply(results, setOf(rule), emptyMap(), emptyMap()) shouldBe results
        }

        test("no target, or more than one, is not_checked for both statements") {
            val none = listOf(result(RuleStatus.VIOLATED, "local#S"))
            val twice = listOf(result(RuleStatus.VIOLATED), result(RuleStatus.NOT_CHECKED))
            for (results in listOf(none, twice)) {
                val waived = waive(results, setOf(rule))
                waived.dropLast(1) shouldBe results
                waived.last().rule shouldBe "kstep#unusedWaiver/1"
                waived.last().status shouldBe RuleStatus.NOT_CHECKED
                waived.last().subject shouldBe Subject("rule", rule)
                waived.last().domain shouldBe "model"
                val attested = attest(results, setOf(rule))
                attested.dropLast(1) shouldBe results
                attested.last().rule shouldBe "kstep#unusedAttestation/1"
                attested.last().status shouldBe RuleStatus.NOT_CHECKED
            }
        }

        test("violated: a waiver attaches, an attestation does not") {
            val violated = listOf(result(RuleStatus.VIOLATED))
            waive(violated) shouldBe listOf(violated.single().copy(waiver = waiver))
            val attested = attest(violated, setOf(rule))
            attested.summary() shouldBe
                listOf(rule to RuleStatus.VIOLATED, "kstep#unusedAttestation/1" to RuleStatus.NOT_CHECKED)
            attested.first() shouldBe violated.single()
            Verdict.of(attested, day) shouldBe Verdict.VIOLATED
        }

        test("an expired waiver stays on the result and leaves it violated") {
            val waived = waive(listOf(result(RuleStatus.VIOLATED)))
            waived.single().waiver shouldBe waiver
            Verdict.of(waived, day.plusDays(9)) shouldBe Verdict.PASSED_WITH_WAIVERS
            Verdict.of(waived, day.plusDays(10)) shouldBe Verdict.VIOLATED
            Verdict.of(waived, day.minusDays(1)) shouldBe Verdict.VIOLATED
        }

        test("satisfied and measured: both statements are visible as not needed") {
            val satisfied = listOf(result(RuleStatus.SATISFIED))
            for (out in listOf(waive(satisfied), attest(satisfied, setOf(rule)))) {
                out.first() shouldBe satisfied.single()
                out.last().status shouldBe RuleStatus.NOT_APPLICABLE
                out.last().reason!! shouldContain "not needed"
                Verdict.of(out, day) shouldBe Verdict.PASSED
            }
            waive(satisfied).last().reason!! shouldContain "reason: REASON"
        }

        test("not_checked with notMeasurable only: an attestation makes it satisfied, a waiver does nothing") {
            val open = listOf(result(RuleStatus.NOT_CHECKED))
            val attested = attest(open, setOf(rule)).single()
            attested.status shouldBe RuleStatus.SATISFIED
            attested.attestation shouldBe attestation
            attested.reason shouldBe "stated, not measured: because"
            Verdict.of(listOf(attested), day) shouldBe Verdict.PASSED
            waive(open, setOf(rule)).summary() shouldBe
                listOf(rule to RuleStatus.NOT_CHECKED, "kstep#unusedWaiver/1" to RuleStatus.NOT_CHECKED)
        }

        test("other not_checked results (empty, mixed, unknown) are never attested") {
            val open = listOf(result(RuleStatus.NOT_CHECKED))
            val out = attest(open, setOf("local#S"))
            out.summary() shouldBe
                listOf(rule to RuleStatus.NOT_CHECKED, "kstep#unusedAttestation/1" to RuleStatus.NOT_CHECKED)
            out.first() shouldBe open.single()
            waive(open).summary() shouldBe
                listOf(rule to RuleStatus.NOT_CHECKED, "kstep#unusedWaiver/1" to RuleStatus.NOT_CHECKED)
        }

        test("a waiver on an attested result is not needed; unused ones are numbered in declaration order") {
            val open = listOf(result(RuleStatus.NOT_CHECKED))
            val out =
                RuleStatementEvaluator.apply(
                    open,
                    setOf(rule),
                    linkedMapOf("local#X" to waiver, rule to waiver),
                    mapOf(rule to attestation),
                )
            out.first().waiver shouldBe null
            out.summary() shouldBe
                listOf(
                    rule to RuleStatus.SATISFIED,
                    "kstep#unusedWaiver/1" to RuleStatus.NOT_CHECKED,
                    "kstep#unusedWaiver/2" to RuleStatus.NOT_APPLICABLE,
                )
        }
    })
