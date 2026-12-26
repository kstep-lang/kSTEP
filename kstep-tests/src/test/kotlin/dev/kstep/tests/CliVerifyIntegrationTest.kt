package dev.kstep.tests

import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

private const val OPEN = """requirement("R", "t") { notMeasurable("manual") }"""

private fun script(body: String) = "stepFile(fileName = \"v.step\") {\n$body\n}\n"

private fun sha256(file: File) =
    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

/** `kstep verify` (ADR-0198) in a real child process, without OCCT. */
class CliVerifyIntegrationTest :
    StringSpec({
        val limit = 180.seconds
        val workDir =
            File("build/cli-verify-test").apply {
                deleteRecursively()
                mkdirs()
            }
        val runner = CliProcessRunner(workDir)

        fun file(
            name: String,
            content: String,
        ) = File(workDir, name).apply { writeText(content) }

        fun decode(name: String): VerifyReport = VerifyReportFormat.decode(File(workDir, name).readText())

        fun verify(
            content: String,
            vararg options: String,
        ): CliInvocationResult {
            file("v.kstep.kts", content)
            return runner.run("verify", "v.kstep.kts", *options)
        }

        "an open requirement is incomplete and written as a report".config(timeout = limit) {
            val result = verify(script(OPEN), "--as-of", "2026-01-31", "--out", "report.json")
            result.exitCode shouldBe 4
            result.stdout shouldContain "kstep verify: v.kstep.kts (asOf 2026-01-31)\n"
            result.stdout shouldContain "  not_checked  local#R [model R]: manual\n"
            result.stdout shouldContain "Results: 0 satisfied, 0 violated, 1 not checked, 0 not applicable\n"
            result.stdout shouldContain "Verdict: incomplete\n"
            result.stdout shouldContain "Report written: report.json\n"
            val report = decode("report.json")
            report.verdict shouldBe Verdict.INCOMPLETE
            report.asOf shouldBe LocalDate.of(2026, 1, 31)
            report.tool.name shouldBe "kstep"
            val input = report.inputs.single()
            input.role shouldBe "script"
            input.path shouldBe "v.kstep.kts"
            input.sha256 shouldBe sha256(File(workDir, "v.kstep.kts"))
            val text = File(workDir, "report.json").readText()
            text shouldNotContain workDir.absolutePath
            text shouldNotContain workDir.absolutePath.replace("\\", "\\\\")
            verify(script(OPEN), "--as-of", "2026-01-31", "--out", "again.json").exitCode shouldBe 4
            File(workDir, "again.json").readText() shouldBe text
        }

        "a script without requirements is incomplete".config(timeout = limit) {
            val result = verify(script(""))
            result.exitCode shouldBe 4
            result.stdout shouldContain "  no requirement and no check was declared\n"
        }

        "errors end with exit 1 and no report".config(timeout = limit) {
            val bad =
                listOf(
                    "stepFile(fileName = \"v.step\") { nonsense( }\n",
                    "error(\"boom\")\n$OPEN\n",
                    script("""requirement("expectShape/1", "t") {}"""),
                    "1 + 1\n",
                )
            for (content in bad) {
                val result = verify(content, "--out", "none.json")
                result.exitCode shouldBe 1
                result.stderr shouldContain "no report was written; an existing report file was left unchanged"
                File(workDir, "none.json").exists() shouldBe false
            }
            val old = file("old.json", "keep")
            verify(bad[1], "--out", "old.json").exitCode shouldBe 1
            old.readText() shouldBe "keep"
            val missing = runner.run("verify", "missing.kstep.kts", "--out", "none.json")
            missing.exitCode shouldBe 1
            missing.stderr shouldContain "KSTEP-R-001"
            File(workDir, "none.json").exists() shouldBe false
        }

        "a script that ends the process cannot report success".config(timeout = limit) {
            val result = verify("kotlin.system.exitProcess(0)\n" + script(OPEN), "--out", "exit.json")
            result.exitCode shouldBe 1
            File(workDir, "exit.json").exists() shouldBe false
        }

        "a caught part failure is incomplete".config(timeout = limit) {
            val result =
                verify(script("""runCatching { part("A", "A") { requirement("R", "t") {} } }"""), "--out", "p.json")
            result.exitCode shouldBe 4
            decode("p.json").results.map { it.status } shouldBe List(2) { RuleStatus.NOT_CHECKED }
        }

        "more than one stepFile call ends with exit 1, so no result can get lost".config(timeout = limit) {
            val second = script(OPEN.replace("\"R\"", "\"S\""))
            val bad =
                listOf(
                    script(OPEN) + second,
                    "runCatching { " + script("error(\"boom\")") + " }\n" + second,
                    "kotlin.concurrent.thread { " + script(OPEN) + " }.join()\n" + second,
                )
            for (content in bad) {
                val result = verify(content, "--out", "two.json")
                result.exitCode shouldBe 1
                result.stderr shouldContain "KSTEP-R-002: the script calls stepFile 2 times"
                File(workDir, "two.json").exists() shouldBe false
            }
        }

        "a usage error ends with exit 2 and an empty stdout".config(timeout = limit) {
            val result = runner.run("verify", "v.kstep.kts", "--set", "a.b=1")
            result.exitCode shouldBe 2
            result.stdout shouldBe ""
        }

        "CRLF and a byte order mark are accepted and hashed as they are".config(timeout = limit) {
            val result = verify("\uFEFF" + script(OPEN).replace("\n", "\r\n"), "--out", "crlf.json")
            result.exitCode shouldBe 4
            decode("crlf.json").inputs.single().sha256 shouldBe sha256(File(workDir, "v.kstep.kts"))
        }

        "a file read by the script is an input and never overwritten".config(timeout = limit) {
            val data = file("data.json", "{}\n")
            val content = "val data = readInput(\"data.json\")\n" + script(OPEN)
            verify(content, "--out", "inputs.json").exitCode shouldBe 4
            val inputs = decode("inputs.json").inputs
            inputs.map { it.role to it.path } shouldBe listOf("script" to "v.kstep.kts", "input" to "data.json")
            inputs.last().sha256 shouldBe sha256(data)

            val refused = verify(content, "--out", "data.json")
            refused.exitCode shouldBe 1
            refused.stderr shouldContain "KSTEP-R-003"
            data.readText() shouldBe "{}\n"
        }

        "a link followed by .. in the report path cannot overwrite an input".config(timeout = limit) {
            val data = file("data.json", "{}\n")
            val elsewhere = File(workDir, "elsewhere/inner").apply { mkdirs() }
            val link = File(workDir, "sub").toPath()
            // Without the right to create links (Windows) there is nothing to test.
            if (runCatching { Files.createSymbolicLink(link, elsewhere.toPath().toAbsolutePath()) }.isSuccess) {
                val content = "val data = readInput(\"data.json\")\n" + script(OPEN)
                val refused = verify(content, "--out", "sub/../data.json")
                refused.exitCode shouldBe 1
                refused.stderr shouldContain "KSTEP-R-003"
                data.readText() shouldBe "{}\n"
            }
        }

        "a missing input file ends with exit 1".config(timeout = limit) {
            val result = verify("inputFile(\"absent.txt\")\n" + script(OPEN))
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-R-001"
        }

        // ADR-0200.
        fun attestScript(on: String = "2026-01-10"): String {
            val evidence = file("evidence.txt", "checked\n")
            val call = """attest("local#R", "A. T.", "$on", "evidence.txt", "${sha256(evidence)}")"""
            return script("$OPEN\n$call")
        }

        "an attested requirement passes and says so".config(timeout = limit) {
            val result = verify(attestScript(), "--as-of", "2026-01-31", "--out", "attest.json")
            result.exitCode shouldBe 0
            result.stdout shouldContain "  satisfied    local#R [model R]: stated, not measured: manual\n"
            result.stdout shouldContain "attested by A. T. on 2026-01-10, evidence evidence.txt sha256 "
            result.stdout shouldContain
                "Statements (not checked by kSTEP): 0 waived, 0 waivers not effective, 1 attested\n"
            result.stdout shouldContain "Verdict: passed\n"
            decode("attest.json").inputs.map { it.path } shouldBe listOf("v.kstep.kts", "evidence.txt")
        }

        "an attestation dated after as-of ends with exit 1 and no report".config(timeout = limit) {
            val result = verify(attestScript("2026-02-01"), "--as-of", "2026-01-31", "--out", "late.json")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-R-002"
            File(workDir, "late.json").exists() shouldBe false
        }

        "evidence changed after attest ends with exit 1".config(timeout = limit) {
            val path = File(workDir, "evidence.txt").absolutePath.replace('\\', '/')
            // Before the last expression, which has to stay the stepFile call.
            val overwrite = "java.io.File(\"$path\").writeText(\"other\")\n"
            val content = attestScript().replace("\n}\n", "\n$overwrite}\n")
            val result = verify(content, "--out", "changed.json")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-R-001: an evidence file changed during the run"
            File(workDir, "changed.json").exists() shouldBe false
        }

        "a waiver for an unknown rule is incomplete".config(timeout = limit) {
            val result = verify(script("waive(\"local#gone\", \"why\", \"me\", \"2026-01-01\")"))
            result.exitCode shouldBe 4
            result.stdout shouldContain "kstep#unusedWaiver/1"
        }

        "a report path in a missing folder ends with exit 1".config(timeout = limit) {
            val result = verify(script(OPEN), "--out", "no/such/r.json")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-R-003"
            File(workDir, "no").exists() shouldBe false
        }

        "a directory as report path ends with exit 1".config(timeout = limit) {
            File(workDir, "dir.json").mkdirs()
            val result = verify(script(OPEN), "--out", "dir.json")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-R-003"
        }
    })
