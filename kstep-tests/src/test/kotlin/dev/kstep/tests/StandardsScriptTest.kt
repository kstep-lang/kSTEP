package dev.kstep.tests

import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.script.KStepRequirementCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.KStepStandardsCodes
import dev.kstep.script.RecordedEvaluation
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

private const val PACKAGE_FILE = "rules/demo.kstep-rules.json"
private const val TITLE_MARKER = "TITLEMARKER"
private const val COVERAGE_MARKER = "COVERAGEMARKER"

/** An invented package: valid 2026-03-01 to 2027-02-28, DE and AT, machinery. No value comes from a real standard. */
internal fun demoRulePackage(
    id: String = "demo-works",
    edition: String = "2026-03",
): String =
    """{"schema":"rule-package/0","id":"$id","edition":"$edition","title":"$TITLE_MARKER",""" +
        """"coverage":"$COVERAGE_MARKER","validFrom":"2026-03-01","validUntil":"2027-02-28",""" +
        """"jurisdictions":["DE","AT"],"sectors":["machinery"],"tables":[{"id":"demo-holes",""" +
        """"keys":["size"],"columns":[{"id":"diameter","unit":"mm"}],""" +
        """"rows":[{"size":"invented","diameter":12.5}]}]}""" + "\n"

internal fun standards(
    body: String = """use("demo-works", "2026-03", "$PACKAGE_FILE")""",
    jurisdiction: String = "DE",
    sector: String = "machinery",
): String = "standards(\"$jurisdiction\", \"$sector\") {\n$body\n}"

/** ADR-0202: `standards { use(...) }` with real package files next to the script, without OCCT. */
class StandardsScriptTest :
    StringSpec({
        val limit = 180.seconds
        val folder = Files.createTempDirectory("kstep-standards").toFile()
        val rules = File(folder, "rules").apply { mkdirs() }
        val packageFile = File(folder, PACKAGE_FILE).apply { writeText(demoRulePackage()) }
        File(rules, "other.json").writeText(demoRulePackage(id = "demo-other"))
        File(rules, "later.json").writeText(demoRulePackage(edition = "2026-04"))
        File(rules, "broken.json").writeText("{")
        val hash =
            MessageDigest.getInstance("SHA-256").digest(packageFile.readBytes()).joinToString("") { "%02x".format(it) }
        val inRange = LocalDate.of(2026, 6, 1)

        afterSpec { folder.deleteRecursively() }

        fun script(body: String) = "stepFile(fileName = \"v.step\") {\n$body\n}\n"

        fun eval(
            body: String,
            asOf: LocalDate? = inRange,
        ): RecordedEvaluation = KStepScriptHost.evalRecording(script(body), "v.kstep.kts", folder, asOf = asOf)

        fun results(
            body: String,
            asOf: LocalDate? = inRange,
        ): List<RuleResult> =
            eval(body, asOf)
                .outcome
                .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                .model
                .ruleResults

        fun failure(
            body: String,
            asOf: LocalDate? = inRange,
        ): KStepScriptOutcome.RuntimeError =
            eval(body, asOf).outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()

        fun use(
            id: String = "demo-works",
            edition: String = "2026-03",
            file: String = PACKAGE_FILE,
        ) = """use("$id", "$edition", ${'"'}${file.replace("\\", "\\\\")}${'"'})"""

        "a fitting package is loaded, listed and not applicable, never satisfied".config(timeout = limit) {
            val run = eval(standards())
            val result =
                run.outcome
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model.ruleResults
                    .single()
            result.rule shouldBe "kstep#rulePackage/1"
            result.domain shouldBe "model"
            result.subject.kind shouldBe "rulePackage"
            result.subject.id shouldBe "demo-works@2026-03"
            result.status shouldBe RuleStatus.NOT_APPLICABLE
            result.reason!! shouldContain "no rule from it was checked"
            run.dependencies shouldBe listOf(PACKAGE_FILE)
            val used = run.rulePackages.single()
            used.file shouldBe PACKAGE_FILE
            used.ref.id shouldBe "demo-works"
            used.ref.sha256 shouldBe hash
            used.applies shouldBe true
        }

        "several packages keep their declaration order and the path is normalised".config(timeout = limit) {
            val body = "${use("demo-other", file = "./rules/other.json")}\n${use()}"
            val run = eval(standards(body))
            run.rulePackages.map { it.file } shouldBe listOf("rules/other.json", PACKAGE_FILE)
            run.outcome
                .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                .model.ruleResults
                .map { it.rule to it.subject.id } shouldBe
                listOf(
                    "kstep#rulePackage/1" to "demo-other@2026-03",
                    "kstep#rulePackage/2" to "demo-works@2026-03",
                )
        }

        "a wrong jurisdiction or sector is not_checked and names every deviation".config(timeout = limit) {
            val cases =
                listOf(
                    Triple("CH", "machinery", listOf("jurisdiction CH")),
                    Triple("DE", "vehicles", listOf("sector vehicles")),
                    Triple("CH", "vehicles", listOf("jurisdiction CH", "sector vehicles")),
                )
            for ((jurisdiction, sector, expected) in cases) {
                withClue("$jurisdiction/$sector") {
                    val run = eval(standards(jurisdiction = jurisdiction, sector = sector))
                    val result =
                        run.outcome
                            .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                            .model.ruleResults
                            .single()
                    result.status shouldBe RuleStatus.NOT_CHECKED
                    expected.forEach { result.reason!! shouldContain it }
                    run.rulePackages.single().applies shouldBe false
                }
            }
        }

        "without a day the validity stays open: not_checked and no KSTEP-N-007".config(timeout = limit) {
            val run = eval(standards(), asOf = null)
            val result =
                run.outcome
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model.ruleResults
                    .single()
            result.status shouldBe RuleStatus.NOT_CHECKED
            result.reason!! shouldContain "validity was not checked"
            run.rulePackages.single().applies shouldBe false
        }

        "an expired or not yet valid package is KSTEP-N-007, the first and last day pass".config(timeout = limit) {
            for (day in listOf(LocalDate.of(2026, 2, 28), LocalDate.of(2027, 3, 1))) {
                val error = failure(standards(), day)
                error.code shouldBe KStepStandardsCodes.NOT_VALID
                error.message shouldContain day.toString()
                // Also for a package that does not fit the project anyway.
                failure(standards(sector = "vehicles"), day).code shouldBe KStepStandardsCodes.NOT_VALID
            }
            for (day in listOf(LocalDate.of(2026, 3, 1), LocalDate.of(2027, 2, 28))) {
                results(standards(), day).single().status shouldBe RuleStatus.NOT_APPLICABLE
            }
        }

        "the same id twice and a second block are KSTEP-N-008".config(timeout = limit) {
            val twice = "${use()}\n${use()}"
            failure(standards(twice)).code shouldBe KStepStandardsCodes.DUPLICATE
            val otherEdition = "${use()}\n${use(edition = "2026-04", file = "rules/later.json")}"
            failure(standards(otherEdition)).code shouldBe KStepStandardsCodes.DUPLICATE
            // Before the file is touched.
            failure(standards("${use()}\n${use(file = "rules/absent.json")}")).code shouldBe
                KStepStandardsCodes.DUPLICATE
            failure("${standards()}\n${standards()}").code shouldBe KStepStandardsCodes.DUPLICATE
            val afterFailed = "runCatching { ${standards(use(file = "rules/absent.json"))} }\n${standards()}"
            failure(afterFailed).code shouldBe KStepStandardsCodes.DUPLICATE
            failure(standards(standards())).code shouldBe KStepStandardsCodes.DUPLICATE
        }

        "another id or edition in the file is KSTEP-N-009".config(timeout = limit) {
            failure(standards(use(id = "demo-else"))).code shouldBe KStepStandardsCodes.IDENTITY
            failure(standards(use(edition = "2026-04"))).code shouldBe KStepStandardsCodes.IDENTITY
        }

        "an empty block, a bad project scope and a leaked scope are KSTEP-N-010".config(timeout = limit) {
            val bodies =
                listOf(
                    standards(""),
                    standards(jurisdiction = "de"),
                    standards(jurisdiction = "*"),
                    standards(sector = "*"),
                    standards(sector = ""),
                    "var leaked: StandardsScope? = null\n" +
                        standards("leaked = this\n${use()}") +
                        "\nleaked!!.${use("demo-other", file = "rules/other.json")}",
                )
            for (body in bodies) {
                withClue(body) { failure(body).code shouldBe KStepStandardsCodes.INVALID }
            }
        }

        "paths follow the input rules and then the loader rules".config(timeout = limit) {
            val cases =
                listOf(
                    "../x.json" to KStepScriptOutcomeCodes.INPUT_FILE_REFUSED,
                    "/x.json" to KStepScriptOutcomeCodes.INPUT_FILE_REFUSED,
                    "rules\\demo.kstep-rules.json" to KStepScriptOutcomeCodes.INPUT_FILE_REFUSED,
                    "rules" to KStepScriptOutcomeCodes.INPUT_FILE_REFUSED,
                    "rules/NUL.json" to "KSTEP-N-001",
                    "rules/x." to "KSTEP-N-001",
                    "rules/absent.json" to "KSTEP-N-002",
                    "rules/broken.json" to "KSTEP-N-004",
                )
            for ((path, code) in cases) {
                withClue(path) { failure(standards(use(file = path))).code shouldBe code }
            }
        }

        "a symbolic link is refused".config(timeout = limit) {
            val link = File(rules, "link.json").toPath()
            // Without the right to create links (Windows) there is nothing to test.
            if (runCatching { Files.createSymbolicLink(link, packageFile.toPath()) }.isSuccess) {
                failure(standards(use(file = "rules/link.json"))).code shouldBe
                    KStepScriptOutcomeCodes.INPUT_FILE_REFUSED
            }
        }

        "inline source and a foreign thread have no folder".config(timeout = limit) {
            KStepScriptHost
                .eval(script(standards()))
                .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                .code shouldBe KStepScriptOutcomeCodes.INPUT_FILE_REFUSED
            val foreign =
                standards(
                    "var error: Throwable? = null\n" +
                        "kotlin.concurrent.thread { error = runCatching { ${use()} }.exceptionOrNull() }.join()\n" +
                        "throw error!!",
                )
            failure(foreign).code shouldBe KStepScriptOutcomeCodes.INPUT_FILE_REFUSED
        }

        "a caught error leaves kstep#rejectedDeclaration".config(timeout = limit) {
            val bodies =
                listOf(
                    standards("runCatching { ${use(file = "rules/absent.json")} }"),
                    standards("runCatching { ${use(id = "demo-else")} }"),
                    "runCatching { ${standards(use(file = "rules/absent.json"))} }",
                    "runCatching { ${standards("")} }",
                    "runCatching { ${standards(jurisdiction = "de")} }",
                )
            for (body in bodies) {
                withClue(body) {
                    val found = results(body)
                    found.map { it.rule } shouldBe listOf("kstep#rejectedDeclaration")
                    found.single().status shouldBe RuleStatus.NOT_CHECKED
                    found.single().reason!! shouldContain "standards"
                }
            }
        }

        "a failed use after a good one keeps both traces".config(timeout = limit) {
            val body = standards("${use()}\nrunCatching { ${use("demo-other", file = "rules/absent.json")} }")
            results(body).map { it.rule } shouldBe listOf("kstep#rulePackage/1", "kstep#rejectedDeclaration")
        }

        "messages hold no folder, title or coverage".config(timeout = limit) {
            val messages =
                listOf(
                    failure(standards(), LocalDate.of(2030, 1, 1)),
                    failure(standards(use(id = "demo-else"))),
                    failure(standards(use(file = "rules/absent.json"))),
                    failure(standards(use(file = "rules/broken.json"))),
                    failure(standards(use(file = "../x.json"))),
                ).map { it.message }
            for (message in messages) {
                message shouldNotContain folder.name
                message shouldNotContain TITLE_MARKER
                message shouldNotContain COVERAGE_MARKER
            }
        }

        "waive and attest cannot act on a package result".config(timeout = limit) {
            val waive = """waive("kstep#rulePackage/1", "why", "me", "2026-01-01")"""
            failure("${standards()}\n$waive").code shouldBe KStepRequirementCodes.INVALID
            val attest = """attest("kstep#rulePackage/1", "me", "2026-01-01", "$PACKAGE_FILE", "$hash")"""
            failure("${standards()}\n$attest").code shouldBe KStepRequirementCodes.INVALID
        }

        "standards is reachable inside part and Closeable.use still works in the block".config(timeout = limit) {
            val path = packageFile.absolutePath.replace('\\', '/')
            val body = "java.io.File(\"$path\").inputStream().use { it.read() }\n${use()}"
            results(standards(body)).single().status shouldBe RuleStatus.NOT_APPLICABLE
            val inPart = "runCatching { part(\"A\", \"A\") {\n${standards()}\n} }"
            results(inPart).map { it.rule }.first() shouldBe "kstep#rulePackage/1"
        }

        "a script without standards records no package".config(timeout = limit) {
            eval("").rulePackages.shouldBeEmpty()
        }
    })
