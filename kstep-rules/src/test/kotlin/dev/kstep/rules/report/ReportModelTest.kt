package dev.kstep.rules.report

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class ReportModelTest :
    FunSpec({
        val waiver = Waiver("ok", "me", AS_OF)
        val attestation = Attestation("me", AS_OF, Evidence("e.pdf", HASH))

        test("a reason is mandatory and not blank unless the status is satisfied") {
            for (status in RuleStatus.entries - RuleStatus.SATISFIED) {
                shouldThrow<IllegalArgumentException> { result(status, reason = null) }
                shouldThrow<IllegalArgumentException> { result(status, reason = " \u00a0 ") }
                result(status, reason = "because\n\tof this")
            }
            result(RuleStatus.SATISFIED, reason = null)
            shouldThrow<IllegalArgumentException> { result(RuleStatus.SATISFIED, reason = "") }
        }

        test("waiver only on violated, attestation only on satisfied or violated") {
            for (status in RuleStatus.entries - RuleStatus.VIOLATED) {
                shouldThrow<IllegalArgumentException> { result(status, waiver = waiver) }
            }
            for (status in listOf(RuleStatus.NOT_APPLICABLE, RuleStatus.NOT_CHECKED)) {
                shouldThrow<IllegalArgumentException> { result(status, attestation = attestation) }
            }
            result(RuleStatus.VIOLATED, waiver = waiver, attestation = attestation)
            result(RuleStatus.SATISFIED, attestation = attestation)
        }

        test("copy checks as well") {
            shouldThrow<IllegalArgumentException> {
                result(RuleStatus.VIOLATED, waiver = waiver).copy(status = RuleStatus.SATISFIED)
            }
            shouldThrow<IllegalArgumentException> { result(RuleStatus.SATISFIED).copy(status = RuleStatus.VIOLATED) }
        }

        test("until must not be before on, and attestations are not dated after asOf") {
            shouldThrow<IllegalArgumentException> { Waiver("ok", "me", AS_OF, AS_OF.minusDays(1)) }
            Waiver("ok", "me", AS_OF, AS_OF)
            shouldThrow<IllegalArgumentException> {
                report(listOf(result(RuleStatus.SATISFIED, attestation = attestation.copy(on = AS_OF.plusDays(1)))))
            }
            shouldThrow<IllegalArgumentException> { Waiver("ok", "me", AS_OF.withYear(10_000)) }
        }

        test("numbers are finite") {
            for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
                shouldThrow<IllegalArgumentException> { Measurement.Values(bad) }
                shouldThrow<IllegalArgumentException> { Measurement.Values(1.0, limit = bad) }
                shouldThrow<IllegalArgumentException> { Measurement.Values(1.0, margin = bad) }
            }
        }

        test("line needs a file and starts at 1") {
            shouldThrow<IllegalArgumentException> { Subject("part", "a", line = 3) }
            shouldThrow<IllegalArgumentException> { Subject("part", "a", file = "a.kts", line = 0) }
            Subject("part", "a", file = "a.kts", line = 1)
        }

        test("length limits: exactly the limit passes, one more does not") {
            Subject("k".repeat(128), "i".repeat(256), name = "n".repeat(256), path = "p".repeat(1024))
            shouldThrow<IllegalArgumentException> { Subject("k".repeat(129), "i") }
            shouldThrow<IllegalArgumentException> { Subject("k", "i".repeat(257)) }
            shouldThrow<IllegalArgumentException> { Subject("k", "i", name = "n".repeat(257)) }
            shouldThrow<IllegalArgumentException> { Subject("k", "i", path = "p".repeat(1025)) }
            Measurement.Redacted("u".repeat(32))
            shouldThrow<IllegalArgumentException> { Measurement.Redacted("u".repeat(33)) }
            result(RuleStatus.VIOLATED, reason = "r".repeat(4096))
            shouldThrow<IllegalArgumentException> { result(RuleStatus.VIOLATED, reason = "r".repeat(4097)) }
            result(RuleStatus.SATISFIED).copy(domain = "d".repeat(128))
            shouldThrow<IllegalArgumentException> { result(RuleStatus.SATISFIED).copy(domain = "d".repeat(129)) }
        }

        test("domain and hash formats") {
            for (bad in listOf("Geometry", "1a", "a..b", "a.", ".a", "a b", "")) {
                shouldThrow<IllegalArgumentException> { result(RuleStatus.SATISFIED).copy(domain = bad) }
            }
            for (bad in listOf("A".repeat(64), "a".repeat(63), "a".repeat(65), "a".repeat(64) + "\n")) {
                shouldThrow<IllegalArgumentException> { RequirementRef("r", bad) }
            }
        }

        test("control, format and unpaired surrogate characters are refused without quoting the value") {
            val bad = listOf("\u0000", "\r", "\u202e", "\u200b", "\u2028", "\u2029", "\ud800", "\udc00")
            for (c in bad) {
                val error = shouldThrow<IllegalArgumentException> { ToolInfo("secretname$c", "1") }
                error.message!! shouldNotContain "secretname"
            }
            shouldThrow<IllegalArgumentException> { ToolInfo("a\nb", "1") }
            ToolInfo("Werkzeug \ud83d\ude00 \u00e4", "1")
        }

        test("list limits") {
            val one = result(RuleStatus.SATISFIED)
            report(List(10_000) { one }).results.size shouldBe 10_000
            shouldThrow<IllegalArgumentException> { report(List(10_001) { one }) }
            val input = ReportInput("script", "a.kts", HASH)
            shouldThrow<IllegalArgumentException> {
                VerifyReport.of(TOOL, AS_OF, inputs = List(1_001) { input }, results = emptyList())
            }
            val pack = RulePackageRef("p", "1", HASH, "all")
            shouldThrow<IllegalArgumentException> {
                VerifyReport.of(TOOL, AS_OF, packages = List(257) { pack }, results = emptyList())
            }
            val oos = OutOfScopeRule("r", "model", "no")
            shouldThrow<IllegalArgumentException> {
                VerifyReport.of(TOOL, AS_OF, results = emptyList(), outOfScope = List(10_001) { oos })
            }
        }

        test("changing the passed list later has no effect") {
            val results = mutableListOf(result(RuleStatus.SATISFIED))
            val report = report(results)
            results.add(result(RuleStatus.VIOLATED))
            report.results.size shouldBe 1
            report.verdict shouldBe Verdict.PASSED
            shouldThrow<UnsupportedOperationException> {
                (report.results as MutableList<RuleResult>).add(result(RuleStatus.VIOLATED))
            }
        }

        test("a redacted measurement holds no number") {
            Measurement.Redacted("mm").toString() shouldBe "Redacted(unit=mm)"
        }
    })
