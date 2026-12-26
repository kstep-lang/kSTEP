package dev.kstep.tests

import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.ParamInfo
import dev.kstep.script.ParamType
import dev.kstep.script.StandardValue
import dev.kstep.script.StandardValueEvaluator
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

/** ADR-0203: the pure evaluator of parameters bound to a standard value. */
class StandardValueEvaluatorTest :
    StringSpec({
        val limit = 180.seconds
        val folder = Files.createTempDirectory("kstep-evaluator").toFile()
        File(folder, "rules").mkdirs()
        File(folder, VALUES_FILE).writeText(valuesRulePackage())
        val day = LocalDate.of(2026, 6, 1)

        afterSpec { folder.deleteRecursively() }

        fun value(sector: String = "machinery"): StandardValue {
            val source =
                "stepFile(fileName = \"v.step\") {\n${standards(VALUES_USE, sector = sector)}\n${standardCall()}\n}\n"
            return KStepScriptHost
                .evalRecording(source, "v.kstep.kts", folder, asOf = day)
                .outcome
                .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                .model
                .standardValues
                .single()
        }

        fun parameter(
            standard: StandardValue?,
            used: Double,
            partId: String = "PLT-001",
        ) = ParamInfo(partId, "d", ParamType.DOUBLE, used, 12.5, null, null, "mm", used != 12.5, standard)

        "the same value and an unbound parameter give no result".config(timeout = limit) {
            StandardValueEvaluator.deviationResult(1, parameter(value(), 12.5)).shouldBeNull()
            StandardValueEvaluator.deviationResult(1, parameter(null, 13.0)).shouldBeNull()
            parameter(value(), 12.5).deviates shouldBe false
        }

        "another value is violated if the package applies".config(timeout = limit) {
            val result = StandardValueEvaluator.deviationResult(3, parameter(value(), 13.0))!!
            result.rule shouldBe "kstep#standardDeviation/3"
            result.subject.kind shouldBe "parameter"
            result.subject.id shouldBe "PLT-001.d"
            result.status shouldBe RuleStatus.VIOLATED
            result.measurement shouldBe Measurement.Values(value = 13.0, limit = 12.5, unit = "mm")
            result.reason!! shouldContain "13.0 mm"
            result.reason!! shouldContain "12.5 mm"
            val report = VerifyReport.of(ToolInfo("kstep", "test"), day, results = listOf(result))
            report.verdict shouldBe Verdict.VIOLATED
            VerifyReportFormat.decode(VerifyReportFormat.encode(report)) shouldBe report
        }

        "another value is not_checked with the reasons if the package does not apply".config(timeout = limit) {
            val result = StandardValueEvaluator.deviationResult(1, parameter(value("vehicles"), 13.0))!!
            result.status shouldBe RuleStatus.NOT_CHECKED
            result.reason!! shouldContain "sector vehicles"
            val report = VerifyReport.of(ToolInfo("kstep", "test"), day, results = listOf(result))
            report.verdict shouldBe Verdict.INCOMPLETE
        }

        "control and bidi characters of a part id do not reach the report".config(timeout = limit) {
            val result =
                StandardValueEvaluator.deviationResult(1, parameter(value(), 13.0, partId = "P\u202E\u0007\nX"))!!
            result.subject.id shouldBe "PX.d"
            result.reason!! shouldNotContain "\u202E"
        }
    })
