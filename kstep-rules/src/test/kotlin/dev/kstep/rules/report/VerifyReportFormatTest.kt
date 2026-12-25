package dev.kstep.rules.report

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest
import java.time.LocalDate

private fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

class VerifyReportFormatTest :
    FunSpec({
        fun validFiles(): List<String> =
            Json
                .parseToJsonElement(resourceText("/verify-report/examples.json"))
                .jsonObject
                .getValue("valid")
                .jsonArray
                .map {
                    it.jsonObject
                        .getValue("file")
                        .jsonPrimitive.content
                }

        test("every valid example survives a round trip") {
            for (file in validFiles()) {
                val report = VerifyReportFormat.decode(resourceText("/verify-report/$file"))
                val written = VerifyReportFormat.encode(report)
                VerifyReportFormat.decode(written) shouldBe report
                VerifyReportFormat.encode(VerifyReportFormat.decode(written)) shouldBe written
            }
        }

        test("the golden example is written byte for byte") {
            val golden = resourceText("/verify-report/valid/full-passed-with-waivers.json")
            val written = VerifyReportFormat.encode(VerifyReportFormat.decode(golden))
            written shouldBe golden
            written shouldNotContain "\r"
            written shouldEndWith "}\n"
            written shouldNotContain "null"
        }

        test("a redacted measurement writes no value, limit or margin") {
            val redacted = result(RuleStatus.SATISFIED).copy(measurement = Measurement.Redacted("mm"))
            val text = VerifyReportFormat.encode(report(listOf(redacted)))
            text shouldContain "\"redacted\": true"
            for (key in listOf("\"value\"", "\"limit\"", "\"margin\"")) text shouldNotContain key
        }

        test("redacted false is read and not written") {
            val measured = result(RuleStatus.SATISFIED).copy(measurement = Measurement.Values(1.5))
            val text = VerifyReportFormat.encode(report(listOf(measured)))
            val withFlag = text.replace("\"value\": 1.5", "\"redacted\": false, \"value\": 1.5")
            VerifyReportFormat.encode(VerifyReportFormat.decode(withFlag)) shouldBe text
        }

        test("the report of the planned kUML use reads and writes") {
            val report =
                VerifyReport.of(
                    tool = ToolInfo("kuml", "0.60.0"),
                    asOf = LocalDate.of(2027, 1, 15),
                    inputs = listOf(ReportInput("model", "bracket.kuml.kts", sha256("model"))),
                    packages = listOf(RulePackageRef("werk-acme", "2026-03", sha256("p"), "Sections 3 and 4")),
                    results =
                        listOf(
                            RuleResult(
                                rule = "werk-acme@2026-03#min-wall",
                                domain = "geometry",
                                subject = Subject("part", "bracket", name = "Bracket"),
                                status = RuleStatus.VIOLATED,
                                reason = "Wall thickness below the limit",
                                requirement = RequirementRef("REQ-12", sha256("Wall at least 2 mm")),
                                measurement = Measurement.Values(1.6, limit = 2.0, unit = "mm"),
                                waiver =
                                    Waiver(
                                        "Cast part",
                                        "I. B.",
                                        LocalDate.of(2027, 1, 10),
                                        LocalDate.of(2027, 6, 30),
                                    ),
                            ),
                        ),
                )
            report.verdict shouldBe Verdict.PASSED_WITH_WAIVERS
            VerifyReportFormat.decode(VerifyReportFormat.encode(report)) shouldBe report
        }

        test("unknown fields are ignored on every level and not written again") {
            val golden = resourceText("/verify-report/valid/full-passed-with-waivers.json")
            // After every opening brace of an object, add one unknown field.
            val extended = golden.replace(Regex("\\{(?=\\s*\")"), "{\"zzz\": {\"y\": [null]}, ")
            val written = VerifyReportFormat.encode(VerifyReportFormat.decode(extended))
            written shouldBe golden
        }

        test("a report larger than the limit is not written") {
            val long = result(RuleStatus.VIOLATED, reason = "r".repeat(4096))
            val error =
                shouldThrow<VerifyReportFormatException> {
                    VerifyReportFormat.encode(report(List(2_100) { long }))
                }
            error.kind shouldBe VerifyReportErrorKind.TOO_LARGE
        }
    })
