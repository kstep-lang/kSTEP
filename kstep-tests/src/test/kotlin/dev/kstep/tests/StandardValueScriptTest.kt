package dev.kstep.tests

import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReport
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepRequirementCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepStandardsCodes
import dev.kstep.script.RecordedEvaluation
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

/** ADR-0203: `standard(...)` and `param(standard(...))` in real scripts, without OCCT. */
class StandardValueScriptTest :
    StringSpec({
        val limit = 180.seconds
        val folder = Files.createTempDirectory("kstep-values").toFile()
        File(folder, "rules").mkdirs()
        val packageFile = File(folder, VALUES_FILE).apply { writeText(valuesRulePackage()) }
        val hash =
            MessageDigest.getInstance("SHA-256").digest(packageFile.readBytes()).joinToString("") { "%02x".format(it) }
        val inRange = LocalDate.of(2026, 6, 1)

        afterSpec { folder.deleteRecursively() }

        fun script(
            body: String,
            jurisdiction: String = "DE",
            sector: String = "machinery",
        ) = "stepFile(fileName = \"v.step\") {\n" +
            standards(VALUES_USE, jurisdiction, sector) + "\n$body\n}\n"

        fun eval(
            source: String,
            asOf: LocalDate? = inRange,
            parameters: Map<String, Double> = emptyMap(),
        ): RecordedEvaluation = KStepScriptHost.evalRecording(source, "v.kstep.kts", folder, parameters, asOf)

        fun model(
            source: String,
            asOf: LocalDate? = inRange,
        ) = eval(source, asOf)
            .outcome
            .shouldBeInstanceOf<KStepScriptOutcome.Success>()
            .model

        // The results without the leading kstep#rulePackage result.
        fun results(
            source: String,
            asOf: LocalDate? = inRange,
        ): List<RuleResult> = model(source, asOf).ruleResults.filterNot { it.rule.startsWith("kstep#rulePackage/") }

        fun failure(
            source: String,
            parameters: Map<String, Double> = emptyMap(),
        ): KStepScriptOutcome.RuntimeError =
            eval(source, inRange, parameters).outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()

        fun verdictOf(results: List<RuleResult>) =
            VerifyReport.of(ToolInfo("kstep", "test"), inRange, results = results).verdict

        fun inPart(body: String) = script("part(\"PLT-001\", \"plate\") {\n$body\n}")

        "a hit gives value, unit and provenance; the result is not_applicable".config(timeout = limit) {
            val model = model(script(standardCall()))
            val value = model.standardValues.single()
            value.value shouldBe 12.5
            value.unit shouldBe "mm"
            value.packageId shouldBe "demo-values"
            value.edition shouldBe "2026-03"
            value.packageSha256 shouldBe hash
            value.table shouldBe "demo-holes"
            value.row shouldBe mapOf("size" to "A1", "fit" to "loose")
            value.column shouldBe "diameter"
            value.applies shouldBe true
            val result = model.ruleResults.last()
            result.rule shouldBe "kstep#standardValue/1"
            result.domain shouldBe "model"
            result.subject.kind shouldBe "standardValue"
            result.subject.id shouldBe "demo-values@2026-03#demo-holes"
            result.status shouldBe RuleStatus.NOT_APPLICABLE
            result.reason!! shouldContain "size='A1', fit='loose'"
            result.reason!! shouldContain "no rule was checked"
            result.measurement shouldBe Measurement.Values(value = 12.5, unit = "mm")
            verdictOf(model.ruleResults) shouldBe Verdict.INCOMPLETE
        }

        "the order of the key pairs does not matter".config(timeout = limit) {
            val swapped =
                """standard("demo-values", "demo-holes", "fit" to "tight", "size" to "A1", """ +
                    """column = "diameter", unit = "mm")"""
            val both = script("$swapped\n${standardCall(fit = "tight")}")
            val model = model(both)
            val value = model.standardValues.single()
            value.value shouldBe 11.25
            value.row.keys.toList() shouldBe listOf("size", "fit")
            model.ruleResults.last().reason!! shouldContain "row size='A1', fit='tight'"
        }

        "KSTEP-N-011: everything that does not name exactly one cell".config(timeout = limit) {
            fun call(
                packageId: String = "demo-values",
                table: String = "demo-holes",
                pairs: String = """"size" to "A1", "fit" to "loose",""",
                column: String = "diameter",
            ) = """standard("$packageId", "$table", $pairs column = "$column", unit = "mm")"""
            val cases =
                mapOf(
                    "no standards" to "stepFile(fileName = \"v.step\") {\n${call()}\n}\n",
                    "before standards" to
                        "stepFile(fileName = \"v.step\") {\n${call()}\n${standards(VALUES_USE)}\n}\n",
                    "package" to script(call(packageId = "demo-else")),
                    "table" to script(call(table = "demo-else")),
                    "column" to script(call(column = "else")),
                    "row" to script(call(pairs = """"size" to "Z9", "fit" to "loose",""")),
                    "case" to script(call(pairs = """"size" to "a1", "fit" to "loose",""")),
                    "key case" to script(call(pairs = """"Size" to "A1", "fit" to "loose",""")),
                    "missing key" to script(call(pairs = """"size" to "A1",""")),
                    "foreign key" to script(call(pairs = """"size" to "A1", "other" to "loose",""")),
                    "extra key" to script(call(pairs = """"size" to "A1", "fit" to "loose", "x" to "y",""")),
                    "double key" to script(call(pairs = """"size" to "A1", "size" to "A1",""")),
                    "no key" to script(call(pairs = "")),
                    "line break" to script(call(pairs = """"size" to "A1\n", "fit" to "loose",""")),
                )
            for ((name, source) in cases) {
                withClue(name) { failure(source).code shouldBe KStepStandardsCodes.LOOKUP }
            }
        }

        "KSTEP-N-012: a unit other than the one of the column".config(timeout = limit) {
            for (unit in listOf("deg", "inch", "", "MM", " mm")) {
                withClue("'$unit'") {
                    val error = failure(script(standardCall(unit = unit)))
                    error.code shouldBe KStepStandardsCodes.UNIT
                    error.message shouldContain "'mm'"
                }
            }
            results(script(standardCall(column = "angle", unit = "deg"))).single().status shouldBe
                RuleStatus.NOT_APPLICABLE
        }

        "KSTEP-N-013: 256 different lookups pass, the 257th does not".config(timeout = limit) {
            fun many(count: Int) =
                script(
                    "for (i in 1..$count) standard(\"demo-values\", \"demo-many\", \"n\" to \"r${'$'}i\", " +
                        "column = \"length\", unit = \"mm\")",
                )
            results(many(256)).size shouldBe 256
            failure(many(257)).code shouldBe KStepStandardsCodes.LIMIT
        }

        "the same lookup is one value and one result".config(timeout = limit) {
            val model =
                model(script("repeat(1000) { ${standardCall()} }\ncheck(${standardCall()} === ${standardCall()})"))
            model.standardValues.size shouldBe 1
            model.ruleResults.map { it.rule } shouldBe listOf("kstep#rulePackage/1", "kstep#standardValue/1")
        }

        "a wrong jurisdiction, sector or no day is not_checked with every reason".config(timeout = limit) {
            val cases =
                listOf(
                    Triple("CH" to "machinery", inRange, listOf("jurisdiction CH")),
                    Triple("DE" to "vehicles", inRange, listOf("sector vehicles")),
                    Triple("CH" to "vehicles", null, listOf("jurisdiction CH", "sector vehicles", "validity")),
                )
            for ((project, day, expected) in cases) {
                withClue("$project $day") {
                    val model = model(script(standardCall(), project.first, project.second), day)
                    model.standardValues.single().applies shouldBe false
                    val result = model.ruleResults.last()
                    result.status shouldBe RuleStatus.NOT_CHECKED
                    expected.forEach { result.reason!! shouldContain it }
                }
            }
        }

        "a caught error leaves kstep#rejectedDeclaration".config(timeout = limit) {
            val body = "val d = runCatching { ${standardCall(size = "Z9")}.value }.getOrDefault(9.0)\ncheck(d == 9.0)"
            val found = results(script(body))
            found.map { it.rule } shouldBe listOf("kstep#rejectedDeclaration")
            found.single().reason!! shouldContain "standard"

            val caughtParameter =
                "runCatching { part(\"PLT-001\", \"plate\") {\n" +
                    "runCatching { val d by param(${standardCall()}, range = 1.0..2.0) }\n} }"
            results(script(caughtParameter)).map { it.rule } shouldContain "kstep#rejectedDeclaration"
            // Without the parameter the failed part alone does not reject anything.
            results(script("runCatching { part(\"PLT-001\", \"plate\") { } }")).map { it.rule } shouldBe
                listOf("kstep#failedPart/1")
        }

        "messages hold no title, coverage, folder or cell value".config(timeout = limit) {
            val messages =
                listOf(
                    failure(script(standardCall(size = "Z9"))),
                    failure(script(standardCall(unit = "deg"))),
                    failure(script(standardCall(column = "else"))),
                    failure(script("""standard("demo-values", "else", "a" to "b", column = "c", unit = "mm")""")),
                    failure(script("""standard("demo-values", "demo-holes", column = "diameter", unit = "mm")""")),
                ).map { it.message }
            for (message in messages) {
                for (hidden in listOf(folder.name, VALUES_TITLE, VALUES_COVERAGE, "12.5", "7777", "B2", "tight")) {
                    message shouldNotContain hidden
                }
            }
        }

        "waive and attest cannot act on a standard result".config(timeout = limit) {
            for (rule in listOf("kstep#standardValue/1", "kstep#standardDeviation/1")) {
                val waive = """waive("$rule", "why", "me", "2026-01-01")"""
                failure(script("${standardCall()}\n$waive")).code shouldBe KStepRequirementCodes.INVALID
                val attest = """attest("$rule", "me", "2026-01-01", "$VALUES_FILE", "$hash")"""
                failure(script("${standardCall()}\n$attest")).code shouldBe KStepRequirementCodes.INVALID
            }
        }

        "param takes the standard value as default, an override replaces it".config(timeout = limit) {
            val observe =
                inPart("val d by param(${standardCall()}, range = 5.0..20.0)\nerror(\"d=${'$'}d\")")
            failure(observe).message shouldBe "d=12.5"
            failure(observe, mapOf("PLT-001.d" to 13.0)).message shouldBe "d=13.0"
            failure(observe, mapOf("PLT-001.d" to 25.0)).code shouldBe KStepPartCodes.PARAMETER_RANGE
            val outside = inPart("val d by param(${standardCall()}, range = 1.0..2.0)")
            failure(outside).code shouldBe KStepPartCodes.PARAMETER_DECLARATION
        }
    })
