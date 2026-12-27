package dev.kstep.tests

import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.RequirementText
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepStandardsCodes
import dev.kstep.script.ModelValidationOutcome
import dev.kstep.script.ParamInfo
import dev.kstep.script.ParamType
import dev.kstep.script.RecordedEvaluation
import dev.kstep.script.StandardValueFiles
import dev.kstep.script.failureText
import dev.kstep.script.validateModel
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

/** ADR-0205: a rule skeleton with a values file in real scripts, without OCCT. */
class SkeletonValuesScriptTest :
    StringSpec({
        val limit = 180.seconds
        val folder = Files.createTempDirectory("kstep-skeleton").toFile()
        val skeletonFile = File(folder, SKELETON_FILE).apply { writeText(skeletonJson()) }
        File(folder, "rules.json").writeText(skeletonJson(withRules = true))
        val valuesFile = tempValuesFile()
        val values = StandardValueFiles.load(listOf(valuesFile.toPath()))
        val hash =
            MessageDigest.getInstance("SHA-256").digest(skeletonFile.readBytes()).joinToString("") { "%02x".format(it) }
        val inRange = LocalDate.of(2026, 6, 1)

        afterSpec {
            folder.deleteRecursively()
            valuesFile.parentFile.deleteRecursively()
        }

        fun script(
            body: String,
            use: String = SKELETON_USE,
        ) = "stepFile(fileName = \"v.step\") {\n" + standards(use) + "\n$body\n}\n"

        fun eval(
            source: String,
            files: StandardValueFiles = values,
            parameters: Map<String, Double> = emptyMap(),
        ): RecordedEvaluation = KStepScriptHost.evalRecording(source, "v.kstep.kts", folder, parameters, inRange, files)

        fun model(
            source: String,
            files: StandardValueFiles = values,
        ) = eval(source, files)
            .outcome
            .shouldBeInstanceOf<KStepScriptOutcome.Success>()
            .model

        fun failure(
            source: String,
            files: StandardValueFiles = values,
        ): KStepScriptOutcome.RuntimeError =
            eval(source, files).outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()

        fun report(results: List<RuleResult>) = VerifyReport.of(ToolInfo("kstep", "test"), inRange, results = results)

        fun inPart(body: String) = script("part(\"PLT-001\", \"plate\") {\n$body\n}")

        "a verified value is delivered and withheld from the report".config(timeout = limit) {
            val recorded = eval(script(skeletonCall()))
            val model = recorded.outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model
            val value = model.standardValues.single()
            value.value shouldBe SECRET_DIAMETER.toDouble()
            value.withheld shouldBe true
            value.verification shouldBe "double-entry"
            value.packageSha256 shouldBe hash
            value.applies shouldBe true

            val used = recorded.rulePackages.single()
            used.ref.sha256 shouldBe hash
            used.applies shouldBe true
            val results = model.ruleResults
            val pack = results.single { it.rule == "kstep#rulePackage/1" }
            pack.status shouldBe RuleStatus.NOT_APPLICABLE
            pack.reason!! shouldContain "2 of 12 cells verified"
            pack.reason!! shouldContain "no hash of the values file is reported"
            val read = results.single { it.rule == "kstep#standardValue/1" }
            read.measurement shouldBe Measurement.Redacted("mm")
            read.reason!! shouldContain "value withheld, verified by double-entry"
            val encoded = VerifyReportFormat.encode(report(results))
            requireNoValueLeak(encoded)
            requireNoValueLeak(results.toString())
            requireNoValueLeak(model.ruleResults.joinToString { it.reason.orEmpty() })
        }

        "every other state is KSTEP-N-015".config(timeout = limit) {
            val cases =
                listOf(
                    "empty" to skeletonCall(fit = "tight", column = "angle", unit = "deg"),
                    "draft" to skeletonCall(column = "angle", unit = "deg"),
                    "entered" to skeletonCall(size = "B2"),
                    "empty" to skeletonCall(table = "demo-absent"),
                )
            for ((status, call) in cases) {
                withClue(call) {
                    val error = failure(script(call))
                    error.code shouldBe KStepStandardsCodes.NOT_VERIFIED
                    error.message shouldContain "the cell is '$status'; only verified values are used"
                    error.message shouldContain "row size='"
                    error.message shouldContain "column '"
                    requireNoValueLeak(error.message)
                }
            }
        }

        "without a file, or with a file of another edition, KSTEP-N-015".config(timeout = limit) {
            val other = tempValuesFile(valuesJson("2027-01"))
            try {
                for (files in listOf(StandardValueFiles.NONE, StandardValueFiles.load(listOf(other.toPath())))) {
                    val error = failure(script(skeletonCall()), files)
                    error.code shouldBe KStepStandardsCodes.NOT_VERIFIED
                    error.message shouldContain "no values file was given for this skeleton and edition"
                    error.message shouldContain "MCP and the desktop load none"
                }
            } finally {
                other.parentFile.deleteRecursively()
            }
            val recorded = eval(script(""), StandardValueFiles.NONE)
            recorded.rulePackages.single().applies shouldBe false
            val result =
                recorded.outcome
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model
                    .ruleResults
                    .single()
            result.status shouldBe RuleStatus.NOT_CHECKED
            result.reason!! shouldContain "no values file was given"
            result.reason!! shouldContain "0 of 12 cells verified"
        }

        "a values file that does not fit the skeleton is KSTEP-N-014".config(timeout = limit) {
            val wrong = tempValuesFile(valuesJson().replace(""""unit":"deg"""", """"unit":"mm""""))
            try {
                val error = failure(script(""), StandardValueFiles.load(listOf(wrong.toPath())))
                error.code shouldBe "KSTEP-N-014"
                requireNoValueLeak(error.message)
            } finally {
                wrong.parentFile.deleteRecursively()
            }
        }

        "a caught lookup error leaves the run incomplete".config(timeout = limit) {
            val results = model(script("runCatching { ${skeletonCall(size = "B2")} }")).ruleResults
            results.map { it.rule } shouldBe listOf("kstep#rulePackage/1", "kstep#missingStandardValue/1")
            report(results).verdict shouldBe Verdict.INCOMPLETE
        }

        "a value entered twice by the same person is delivered but not_checked".config(timeout = limit) {
            val model = model(script(skeletonCall(fit = "tight")))
            val value = model.standardValues.single()
            value.value shouldBe SECRET_SAME_PERSON.toDouble()
            value.applies shouldBe false
            value.openPoints shouldBe listOf("the value was entered twice by the same person")
            model.ruleResults.single { it.rule == "kstep#standardValue/1" }.status shouldBe RuleStatus.NOT_CHECKED
        }

        "a skeleton that names rules is not_checked".config(timeout = limit) {
            val use = """use("demo-skel", "2026-03", "rules.json")"""
            val result = model(script("", use)).ruleResults.single()
            result.status shouldBe RuleStatus.NOT_CHECKED
            result.reason!! shouldContain "1 rule named, it was not checked"
        }

        "a script cannot load its own values file".config(timeout = limit) {
            val path = valuesFile.absolutePath.replace('\\', '/')
            val load = "dev.kstep.script.StandardValueFiles.load(listOf(java.nio.file.Path.of(\"$path\")))"
            val direct = failure(script(load), StandardValueFiles.NONE)
            direct.code shouldBe KStepStandardsCodes.INVALID
            val threaded =
                "var seen: Throwable? = null\n" +
                    "kotlin.concurrent.thread { seen = runCatching { $load }.exceptionOrNull() }.join()\n" +
                    "error(seen?.message ?: \"loaded\")"
            val fromThread = failure(script(threaded), StandardValueFiles.NONE)
            fromThread.message shouldContain "values files cannot be loaded while a script is evaluated"
            fromThread.message shouldNotContain "loaded\n"
            // Outside an evaluation it works again.
            StandardValueFiles.load(listOf(valuesFile.toPath())).size shouldBe 1
        }

        "no number in a range error or in a runtime error; codes stay readable".config(timeout = limit) {
            val range = failure(inPart("val d by param(${skeletonCall()}, range = 1.0..2.0)"))
            range.code shouldBe KStepPartCodes.PARAMETER_DECLARATION
            range.message shouldContain "the standard value is outside 1.0..2.0"
            range.message shouldContain KStepPartCodes.PARAMETER_DECLARATION
            requireNoValueLeak(range.message)

            val thrown = failure(script("val d = ${skeletonCall()}.value\nerror(\"radius \$d mm, \${-d}\")"))
            thrown.message shouldContain "radius (withheld) mm, (withheld)"
            requireNoValueLeak(thrown.message)

            val code = failure(script("val d = ${skeletonCall()}.value\nerror(\"KSTEP-P-007 at 1..\$d\")"))
            code.message shouldContain "KSTEP-P-007 at 1..(withheld)"
        }

        // ADR-0210. A part needs geometry, so the parameter bound to the value is built here as the host would.
        "toString of a value, a bound parameter and the model results shows no number".config(timeout = limit) {
            val model = model(script("val s = ${skeletonCall()}"))
            val value = model.standardValues.single()
            val info =
                ParamInfo("P", "d", ParamType.DOUBLE, value.value, value.value, value.value, 100.0, "mm", false, value)
            // Control: the value was delivered.
            value.value shouldBe SECRET_DIAMETER.toDouble()

            value.toString() shouldContain "column diameter: value withheld"
            info.toString() shouldContain "withheld"
            info.toString() shouldNotContain "100.0"
            for (shown in listOf(value, info, model.standardValues, model.ruleResults, model)) {
                requireNoValueLeak(shown.toString())
            }
        }

        "statements and the requirement source are withheld, with and without effect".config(timeout = limit) {
            val evidence = File(folder, "evidence.txt").apply { writeText("checked") }
            val sha = MessageDigest.getInstance("SHA-256").digest(evidence.readBytes())
            val hex = sha.joinToString("") { "%02x".format(it) }

            fun attest(rule: String) = "attest(\"$rule\", \"me \$d\", \"2026-05-01\", \"evidence.txt\", \"$hex\")"

            fun waive(rule: String) = "waive(\"$rule\", \"because \$d\", \"me \$d\", \"2026-05-01\")"
            val results =
                model(
                    script(
                        "val d = ${skeletonCall()}.value\n" +
                            "requirement(\"R\", \"seen\", source = \"table \$d\") { notMeasurable(\"by eye\") }\n" +
                            "${attest("local#R")}\n${waive("local#R")}\n${attest("local#gone \$d")}",
                    ),
                ).ruleResults
            val attested = results.single { it.rule == "local#R" }
            attested.attestation!!.by shouldBe "me (withheld)"
            attested.requirement!!.source shouldBe "table (withheld)"
            val waiver = results.single { it.rule == "kstep#unusedWaiver/1" }
            waiver.reason!! shouldContain "by me (withheld) on"
            waiver.reason!! shouldContain "reason: because (withheld)"
            val attestation = results.single { it.rule == "kstep#unusedAttestation/1" }
            attestation.subject.id shouldBe "local#gone (withheld)"
            requireNoValueLeak(VerifyReportFormat.encode(report(results)))
            requireNoValueLeak(results.toString())
        }

        "the hash of a requirement text does not cover a value".config(timeout = limit) {
            val body =
                "val d = ${skeletonCall()}.value\n" +
                    "requirement(\"R\", \"volume \$d\") { notMeasurable(\"by eye\") }\n" +
                    "requirement(\"S\", \"no number\") { notMeasurable(\"by eye\") }"
            val results = model(script(body)).ruleResults
            val hashes = results.mapNotNull { it.requirement }.associate { it.id to it.textHash }
            hashes["R"] shouldBe RequirementText.hash("volume (withheld)")
            hashes["R"] shouldNotBe RequirementText.hash("volume $SECRET_DIAMETER")
            hashes["S"] shouldBe RequirementText.hash("no number")
        }

        "a value right after letters is withheld".config(timeout = limit) {
            val body =
                "val d = ${skeletonCall()}.value\n" +
                    "waive(\"local#gone\", \"thread M\$d, D-\$d, no.\$d\", \"me\", \"2026-05-01\")"
            val results = model(script(body)).ruleResults
            val waiver = results.single { it.rule == "kstep#unusedWaiver/1" }
            waiver.reason!! shouldContain "thread M(withheld), D-(withheld), no.(withheld)"
            requireNoValueLeak(results.toString())
        }

        "validation messages that quote a value are cleaned".config(timeout = limit) {
            val source =
                "val app = applicationContext { application = \"a\" }.getOrThrow()\n" +
                    "val ctx = productContext { name = \"e\"; frameOfReference = app; " +
                    "disciplineType = \"m\" }.getOrThrow()\n" +
                    "val item = product(\"P\") { name = \"n\"; frameOfReference = setOf(ctx) }.getOrThrow()\n" +
                    script(
                        "val d = ${skeletonCall()}.value\n" +
                            "root(productDefinitionFormation(\"v \$d\") { ofProduct = item })\n" +
                            "root(productDefinitionFormation(\"v \$d\") { ofProduct = item })\n",
                    )
            val model = model(source)

            model.display.toString() shouldBe "DisplayText"

            val checked = model.validateModel().shouldBeInstanceOf<ModelValidationOutcome.Checked>()
            checked.result.isValid shouldBe false
            checked.result.failureText() shouldContain "(withheld)"
            requireNoValueLeak(checked.result.failureText())
        }

        "an open package keeps its numbers in messages".config(timeout = limit) {
            File(folder, "open.json").writeText(valuesRulePackage())
            val source =
                "stepFile(fileName = \"v.step\") {\n" +
                    standards("""use("demo-values", "2026-03", "open.json")""") +
                    "\nval d = ${standardCall()}.value\nerror(\"radius \$d\")\n}\n"
            failure(source).message shouldContain "radius 12.5"
        }

        // ADR-0214: a fit must not give away a deviation that came from the values file, also not by its clearances.
        "a fit with a delivered value shows its kind and no number".config(timeout = limit) {
            val computed = listOf("2.6875", "4.4375", "75.8125", "77.5625")
            val source =
                script(
                    "val d = ${skeletonCall()}\n" +
                        """requirement("FIT-1", "t") {
                            fit(1000.0, deviations("demo-A", 0.0, d.value), deviations("demo-b", -4.4375, -2.6875), FitKind.CLEARANCE)
                        }""",
                )
            val model = model(source)
            model.standardValues.single().value shouldBe SECRET_DIAMETER.toDouble()
            val own = model.ruleResults.single { it.rule == "local#FIT-1" }
            own.status shouldBe RuleStatus.SATISFIED
            own.reason shouldBe
                "clearance fit, numbers withheld; hole 'demo-A', shaft 'demo-b' as stated, " +
                "not checked against a standard"
            own.measurement shouldBe Measurement.Redacted("mm")
            val encoded = VerifyReportFormat.encode(report(model.ruleResults))
            requireNoValueLeak(encoded)
            requireNoValueLeak(model.ruleResults.toString())
            for (number in computed) {
                own.reason!! shouldNotContain number
                encoded shouldNotContain number
                own.toString() shouldNotContain number
            }
        }

        "a fit with a number derived from a delivered value shows no number".config(timeout = limit) {
            val source =
                script(
                    "val d = ${skeletonCall()}\n" +
                        """requirement("FIT-1", "t") {
                            fit(1000.0, deviations("demo-A", 0.0, d.value / 1000), deviations("demo-b", -0.04, -0.02), FitKind.INTERFERENCE)
                        }""",
                )
            val model = model(source)
            val own = model.ruleResults.single { it.rule == "local#FIT-1" }
            own.status shouldBe RuleStatus.VIOLATED
            own.reason!! shouldContain "an interference fit is required, but it is a clearance fit, numbers withheld"
            own.measurement shouldBe Measurement.Redacted("mm")
            val encoded = VerifyReportFormat.encode(report(model.ruleResults))
            requireNoValueLeak(encoded)
            for (number in listOf("0.073125", "0.113125", "0.02", "0.04")) {
                own.reason!! shouldNotContain number
                own.toString() shouldNotContain number
            }
        }

        "a transition fit with a delivered value has no measurement".config(timeout = limit) {
            val source =
                script(
                    "val d = ${skeletonCall()}\n" +
                        """requirement("FIT-1", "t") {
                            fit(1000.0, deviations("demo-A", 0.0, d.value), deviations("demo-b", -4.4375, 2.6875), FitKind.TRANSITION)
                        }""",
                )
            val own = model(source).ruleResults.single { it.rule == "local#FIT-1" }
            own.status shouldBe RuleStatus.SATISFIED
            own.measurement.shouldBeNull()
            own.reason!! shouldContain "transition fit, numbers withheld"
        }

        "a wrong fit with a delivered value fails without a number".config(timeout = limit) {
            val source =
                script(
                    "val d = ${skeletonCall()}\n" +
                        """requirement("FIT-1", "t") {
                            fit(1000.0, deviations("demo-A", d.value, 0.0), deviations("demo-b", -0.04, -0.02), FitKind.CLEARANCE)
                        }""",
                )
            val error = failure(source)
            error.code shouldBe "KSTEP-Q-002"
            error.message shouldContain "hole 'demo-A': the lower deviation must be below the upper one"
            requireNoValueLeak(error.message)
        }

        "a fit without a delivered value shows its numbers".config(timeout = limit) {
            val source =
                script(
                    """requirement("FIT-1", "t") {
                        fit(20.0, deviations("demo-A", 0.010, 0.030), deviations("demo-b", -0.040, -0.020), FitKind.CLEARANCE)
                    }""",
                )
            val own = model(source).ruleResults.single { it.rule == "local#FIT-1" }
            own.reason!! shouldContain "clearance 0.03 to 0.07 mm"
            own.measurement shouldBe Measurement.Values(value = 0.03, limit = 0.0, margin = 0.03, unit = "mm")
        }
    })
