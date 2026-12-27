package dev.kstep.tests

import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import dev.kstep.script.KStepRequirementCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepStandardsCodes
import dev.kstep.script.StandardValueFiles
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

/** ADR-0206: a value that is not delivered leaves `not_checked` results in a judging run, without OCCT. */
class MissingStandardValueTest :
    StringSpec({
        val limit = 180.seconds
        val folder = Files.createTempDirectory("kstep-missing").toFile()
        File(folder, SKELETON_FILE).writeText(skeletonJson())
        val evidence = File(folder, "evidence.txt").apply { writeText("checked") }
        val evidenceHash =
            MessageDigest.getInstance("SHA-256").digest(evidence.readBytes()).joinToString("") { "%02x".format(it) }
        val valuesFile = tempValuesFile()
        val values = StandardValueFiles.load(listOf(valuesFile.toPath()))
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
            asOf: LocalDate? = inRange,
        ) = KStepScriptHost.evalRecording(source, "v.kstep.kts", folder, emptyMap(), asOf, files).outcome

        fun results(
            source: String,
            files: StandardValueFiles = values,
        ): List<RuleResult> = eval(source, files).shouldBeInstanceOf<KStepScriptOutcome.Success>().model.ruleResults

        fun failure(
            source: String,
            files: StandardValueFiles = values,
            asOf: LocalDate? = inRange,
        ): KStepScriptOutcome.RuntimeError =
            eval(source, files, asOf).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()

        fun report(results: List<RuleResult>) = VerifyReport.of(ToolInfo("kstep", "test"), inRange, results = results)

        fun required(
            call: String,
            id: String = "R",
        ) = "requirement(\"$id\", \"t\") { volume() lessOrEqual $call.value }"

        fun manual(id: String) = "requirement(\"$id\", \"t\") { notMeasurable(\"by eye\") }"

        fun attest(rule: String) = "attest(\"$rule\", \"me\", \"2026-05-01\", \"evidence.txt\", \"$evidenceHash\")"

        fun waive(rule: String) = "waive(\"$rule\", \"because\", \"me\", \"2026-05-01\")"

        fun missingRules(results: List<RuleResult>) =
            results.map { it.rule }.filter { it.startsWith("kstep#missingStandardValue/") }

        "every cell without a value leaves its requirement not_checked".config(timeout = limit) {
            val cases =
                listOf(
                    Triple("the cell is 'empty'", skeletonCall(fit = "tight", column = "angle", unit = "deg"), values),
                    Triple("the cell is 'draft'", skeletonCall(column = "angle", unit = "deg"), values),
                    Triple("the cell is 'entered'", skeletonCall(size = "B2"), values),
                    Triple("the cell is 'empty'", skeletonCall(size = "B2", column = "angle", unit = "deg"), values),
                    Triple("the cell is 'empty'", skeletonCall(table = "demo-absent"), values),
                    Triple("no values file was given", skeletonCall(), StandardValueFiles.NONE),
                )
            for ((status, call, files) in cases) {
                withClue(call) {
                    val results = results(script(required(call)), files)
                    val own = results.single { it.rule == "local#R" }
                    own.status shouldBe RuleStatus.NOT_CHECKED
                    own.domain shouldBe "requirement"
                    val missing = results.single { it.rule == "kstep#missingStandardValue/1" }
                    missing.status shouldBe RuleStatus.NOT_CHECKED
                    missing.domain shouldBe "model"
                    missing.subject.kind shouldBe "standardValue"
                    missing.subject.id shouldContain "demo-skel@2026-03#demo-"
                    missing.measurement.shouldBeNull()
                    for (reason in listOf(own.reason!!, missing.reason!!)) {
                        reason shouldContain status
                        reason shouldContain "demo-skel@2026-03, table 'demo-"
                        reason shouldContain "row size='"
                        reason shouldContain "fit='"
                        reason shouldContain "column '"
                    }
                    results.map { it.rule } shouldNotContain "kstep#rejectedDeclaration"
                    report(results).verdict shouldBe Verdict.INCOMPLETE
                    requireNoValueLeak(VerifyReportFormat.encode(report(results)))
                    requireNoValueLeak(results.toString())
                }
            }
        }

        "the rest of the script is still judged, the verdict is never passed".config(timeout = limit) {
            val body = required(skeletonCall(size = "B2")) + "\n" + manual("S") + "\n" + attest("local#S")
            val results = results(script(body))
            results.single { it.rule == "local#S" }.status shouldBe RuleStatus.SATISFIED
            report(results).verdict shouldBe Verdict.INCOMPLETE
        }

        "attest and waive never act on a requirement with a missing value".config(timeout = limit) {
            val bodies =
                listOf(
                    required(skeletonCall(size = "B2")),
                    "requirement(\"R\", \"t\") { notMeasurable(\"by eye\")\n" +
                        "volume() lessOrEqual ${skeletonCall(size = "B2")}.value }",
                )
            for (body in bodies) {
                val results = results(script(body + "\n" + attest("local#R") + "\n" + waive("local#R")))
                val own = results.single { it.rule == "local#R" }
                own.status shouldBe RuleStatus.NOT_CHECKED
                own.attestation.shouldBeNull()
                own.waiver.shouldBeNull()
                results.map { it.rule } shouldContain "kstep#unusedAttestation/1"
                results.map { it.rule } shouldContain "kstep#unusedWaiver/1"
                report(results).verdict shouldBe Verdict.INCOMPLETE
            }
        }

        "one result per cell, in the order of reading".config(timeout = limit) {
            val same = skeletonCall(size = "B2")
            val twice = results(script(required(same, "A") + "\n" + required(same, "B")))
            missingRules(twice) shouldBe listOf("kstep#missingStandardValue/1")
            val other = skeletonCall(column = "angle", unit = "deg")
            val two = results(script(required(same, "A") + "\n" + required(other, "B")))
            missingRules(two) shouldBe listOf("kstep#missingStandardValue/1", "kstep#missingStandardValue/2")
            two.single { it.rule == "kstep#missingStandardValue/1" }.reason!! shouldContain "'entered'"
            two.single { it.rule == "kstep#missingStandardValue/2" }.reason!! shouldContain "'draft'"
        }

        "a lookup outside a check ends the script with the results until then".config(timeout = limit) {
            val call = skeletonCall(size = "B2")
            val bodies =
                listOf(
                    manual("A") + "\n" + call + "\n" + manual("Z"),
                    manual("A") + "\npart(\"P\", \"p\") {\nval d by param($call, range = 1.0..100.0)\n}\n" +
                        manual("Z"),
                )
            for ((index, body) in bodies.withIndex()) {
                val error = failure(script(body))
                error.code shouldBe KStepStandardsCodes.NOT_VERIFIED
                error.message shouldContain "row size='B2', fit='loose', column 'diameter'"
                val results = error.ruleResults!!
                val rules = results.map { it.rule }
                rules shouldContain "local#A"
                rules shouldNotContain "local#Z"
                rules shouldContain "kstep#missingStandardValue/1"
                rules.last() shouldBe "kstep#scriptEnded"
                (("kstep#failedPart/1") in rules) shouldBe (index == 1)
                results.last().status shouldBe RuleStatus.NOT_CHECKED
                report(results).verdict shouldBe Verdict.INCOMPLETE
                requireNoValueLeak(results.toString() + error.message)
            }
        }

        "a wrapped or a self made error gives no results".config(timeout = limit) {
            val wrapped =
                "try { ${skeletonCall(size = "B2")} } catch (e: dev.kstep.script.StandardsException) {\n" +
                    "throw IllegalStateException(\"wrapped\", e) }"
            failure(script(wrapped)).ruleResults.shouldBeNull()
            val own = "throw dev.kstep.script.StandardsException(\"KSTEP-N-015\", \"x\")"
            for (body in listOf("requirement(\"R\", \"t\") { $own }", own)) {
                val error = failure(script(body))
                error.code shouldBe KStepStandardsCodes.NOT_VERIFIED
                error.ruleResults.shouldBeNull()
            }
        }

        "without a day to judge on the lookup still ends the run".config(timeout = limit) {
            for (body in listOf(required(skeletonCall(size = "B2")), skeletonCall(size = "B2"))) {
                val error = failure(script(body), asOf = null)
                error.code shouldBe KStepStandardsCodes.NOT_VERIFIED
                error.ruleResults.shouldBeNull()
            }
        }

        "a wrong table, row or unit is still a script error".config(timeout = limit) {
            val cases =
                listOf(
                    KStepStandardsCodes.LOOKUP to skeletonCall(size = "Z9"),
                    KStepStandardsCodes.UNIT to skeletonCall(unit = "deg"),
                )
            for ((code, call) in cases) {
                val error = failure(script(required(call)))
                error.code shouldBe code
                error.ruleResults.shouldBeNull()
            }
        }

        "the checks of the requirement itself still apply".config(timeout = limit) {
            val body = required(skeletonCall(size = "B2"), "expectShape/x")
            failure(script(body)).code shouldBe KStepRequirementCodes.INVALID
        }

        "a delivered value never shows up beside a missing one".config(timeout = limit) {
            val body =
                "val d = ${skeletonCall()}.value\n" +
                    required(skeletonCall(size = "B2")) + "\n" +
                    "requirement(\"S\", \"t \$d\") { notMeasurable(\"m \$d\")\n" +
                    "volume() lessOrEqual ${skeletonCall(size = "B2")}.value }"
            val results = results(script(body))
            requireNoValueLeak(VerifyReportFormat.encode(report(results)))
            requireNoValueLeak(results.toString())
            val aborted = failure(script("val d = ${skeletonCall()}.value\n" + skeletonCall(size = "B2")))
            aborted.ruleResults shouldNotBe null
            requireNoValueLeak(aborted.message + aborted.ruleResults.toString())
        }

        "a row key that equals a delivered value is withheld".config(timeout = limit) {
            val rows = """[["A1","loose"],["A1","tight"],["B2","loose"],["$SECRET_DIAMETER","loose"]]"""
            File(folder, "keys.json").writeText(
                skeletonJson().replace("""[["A1","loose"],["A1","tight"],["B2","loose"]]""", rows),
            )
            val body =
                "val d = ${skeletonCall()}.value\n" +
                    "requirement(\"R\", \"t\") { volume() lessOrEqual " +
                    "standard(\"demo-skel\", \"demo-holes\", \"size\" to \"\$d\", \"fit\" to \"loose\", " +
                    "column = \"diameter\", unit = \"mm\").value }"
            val results = results(script(body, """use("demo-skel", "2026-03", "keys.json")"""))
            results.single { it.rule == "kstep#missingStandardValue/1" }.reason!! shouldContain "(withheld)"
            requireNoValueLeak(results.toString())
        }

        "at most 256 missing cells are listed, the run stays incomplete".config(timeout = limit) {
            val rows = (0 until 260).joinToString(",", "[", "]") { """["R$it","loose"]""" }
            File(folder, "many.json").writeText(
                skeletonJson().replace("""[["A1","loose"],["A1","tight"],["B2","loose"]]""", rows),
            )
            val body =
                "repeat(260) { i -> runCatching { standard(\"demo-skel\", \"demo-holes\", " +
                    "\"size\" to \"R\$i\", \"fit\" to \"loose\", column = \"diameter\", unit = \"mm\") } }"
            // Without a values file: the one of the run belongs to the other rows.
            val results =
                results(script(body, """use("demo-skel", "2026-03", "many.json")"""), StandardValueFiles.NONE)
            missingRules(results).size shouldBe 256
            results.map { it.rule } shouldContain "kstep#rejectedDeclaration"
            report(results).verdict shouldBe Verdict.INCOMPLETE
        }

        // ADR-0214: a deviation that was not delivered never leads to a fulfilled fit.
        "a fit with a value that was not delivered is not_checked".config(timeout = limit) {
            val body =
                "requirement(\"R\", \"t\") { fit(1000.0, deviations(\"demo-A\", 0.0, ${skeletonCall(
                    size = "B2",
                )}.value), " +
                    "deviations(\"demo-b\", -0.04, -0.02), FitKind.CLEARANCE) }"
            val results = results(script(body))
            val own = results.single { it.rule == "local#R" }
            own.status shouldBe RuleStatus.NOT_CHECKED
            own.measurement.shouldBeNull()
            own.reason!! shouldContain "was not delivered"
            missingRules(results) shouldBe listOf("kstep#missingStandardValue/1")
            report(results).verdict shouldBe Verdict.INCOMPLETE
        }
    })
