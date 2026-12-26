package dev.kstep.tests

import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.VerifyReport
import dev.kstep.script.KStepRequirementCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.RecordedEvaluation
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

private const val OPEN = """requirement("R", "t") { notMeasurable("manual") }"""

/** ADR-0200: `attest(...)` with a real evidence file next to the script, without OCCT. */
class AttestScriptTest :
    StringSpec({
        val limit = 180.seconds
        val folder = Files.createTempDirectory("kstep-attest").toFile()
        val content = "checked by eye\n"
        folder.resolve("evidence.txt").writeText(content)
        val hash =
            MessageDigest.getInstance("SHA-256").digest(content.toByteArray()).joinToString("") { "%02x".format(it) }

        fun script(body: String) = "stepFile(fileName = \"v.step\") {\n$body\n}\n"

        fun attest(
            path: String = "evidence.txt",
            sha256: String = hash,
            rule: String = "local#R",
        ) = """attest("$rule", "A. T.", "2026-01-31", "$path", "$sha256")"""

        fun eval(body: String): RecordedEvaluation = KStepScriptHost.evalRecording(script(body), "v.kstep.kts", folder)

        fun model(body: String) = eval(body).outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model

        fun failureCode(body: String) = eval(body).outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>().code

        "an attestation makes a notMeasurable requirement satisfied and records the file".config(timeout = limit) {
            val run = eval("$OPEN\n${attest()}")
            val result =
                run.outcome
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model.ruleResults
                    .single()
            result.status shouldBe RuleStatus.SATISFIED
            result.reason shouldBe "stated, not measured: manual"
            result.attestation!!.evidence.path shouldBe "evidence.txt"
            result.attestation!!.evidence.sha256 shouldBe hash
            run.dependencies shouldBe listOf("evidence.txt")
        }

        "an upper-case hash is accepted and stored in lower case".config(timeout = limit) {
            val result = model("$OPEN\n${attest(sha256 = hash.uppercase())}").ruleResults.single()
            result.attestation!!.evidence.sha256 shouldBe hash
        }

        "another hash is KSTEP-Q-004 and no name is quoted".config(timeout = limit) {
            val outcome =
                eval("$OPEN\n${attest(sha256 = "0".repeat(64))}")
                    .outcome
                    .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            outcome.code shouldBe KStepRequirementCodes.EVIDENCE_MISMATCH
            outcome.message shouldNotContain "A. T."
        }

        "a missing file and a refused path have their input codes".config(timeout = limit) {
            failureCode("$OPEN\n${attest("absent.txt")}") shouldBe KStepScriptOutcomeCodes.INPUT_FILE_UNREADABLE
            failureCode("$OPEN\n${attest("../x")}") shouldBe KStepScriptOutcomeCodes.INPUT_FILE_REFUSED
            failureCode("$OPEN\n${attest("/etc/hosts")}") shouldBe KStepScriptOutcomeCodes.INPUT_FILE_REFUSED
        }

        "inline source has no folder for evidence".config(timeout = limit) {
            KStepScriptHost
                .eval(script("$OPEN\n${attest()}"))
                .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                .code shouldBe KStepScriptOutcomeCodes.INPUT_FILE_REFUSED
        }

        "bad attest values are KSTEP-Q-002, twice is KSTEP-Q-001".config(timeout = limit) {
            failureCode(attest(rule = "local#expectShape/1/valid")) shouldBe KStepRequirementCodes.INVALID
            failureCode(attest(sha256 = "abc")) shouldBe KStepRequirementCodes.INVALID
            failureCode("""attest("local#R", "A", "2026-02-30", "evidence.txt", "$hash")""") shouldBe
                KStepRequirementCodes.INVALID
            failureCode("${attest()}\n${attest()}") shouldBe KStepRequirementCodes.DUPLICATE_ID
        }

        "a caught attest error cannot pass".config(timeout = limit) {
            val results = model("$OPEN\nrunCatching { ${attest("absent.txt")} }").ruleResults
            results.map { it.rule } shouldBe listOf("local#R", "kstep#rejectedDeclaration")
            results.first().status shouldBe RuleStatus.NOT_CHECKED
        }

        "an empty requirement, a mixed one and a lost one cannot be attested".config(timeout = limit) {
            val bodies =
                listOf(
                    """requirement("R", "t") {}""",
                    """requirement("R", "t") { notMeasurable("m"); volume() lessOrEqual 1.0 }""",
                    """runCatching { part("A", "A") { $OPEN } }""",
                )
            for (body in bodies) {
                val results = model("$body\n${attest()}").ruleResults
                results.none { it.status == RuleStatus.SATISFIED || it.attestation != null } shouldBe true
                results.count { it.rule == "kstep#unusedAttestation/1" } shouldBe 1
            }
        }

        "an attestation dated after asOf is refused by the report".config(timeout = limit) {
            val results = model("$OPEN\n${attest()}").ruleResults
            shouldThrow<IllegalArgumentException> {
                VerifyReport.of(ToolInfo("kstep", "test"), LocalDate.of(2026, 1, 30), results = results)
            }
        }
    })
