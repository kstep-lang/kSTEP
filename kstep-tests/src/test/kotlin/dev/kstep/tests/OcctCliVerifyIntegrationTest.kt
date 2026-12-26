package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReportFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import kotlin.time.Duration.Companion.seconds

/** `kstep verify` (ADR-0198) with real geometry, in a real child process. */
class OcctCliVerifyIntegrationTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir =
            File("build/cli-verify-occt-test").apply {
                deleteRecursively()
                mkdirs()
            }
        val runner = CliProcessRunner(workDir)

        // Volume of the box: 6000 mm3.
        fun verify(
            body: String,
            asOf: String? = null,
        ): Pair<CliInvocationResult, Verdict> {
            File(workDir, "v.kstep.kts").writeText(
                "val box = OcctKernel.makeBox(10.0, 20.0, 30.0)\nstepFile(fileName = \"v.step\") {\n$body\n}\n",
            )
            val report = File(workDir, "report.json").apply { delete() }
            val day = asOf?.let { listOf("--as-of", it) }.orEmpty()
            val result = runner.run("verify", "v.kstep.kts", "--out", "report.json", *day.toTypedArray())
            return result to VerifyReportFormat.decode(report.readText()).verdict
        }

        val ok = """requirement("ok", "t", shape = box) { volume() lessOrEqual 7000.0 }"""
        val bad = """requirement("bad", "t", shape = box) { volume() lessOrEqual 1.0 }"""
        val open = """requirement("open", "t") { notMeasurable("manual") }"""

        "satisfied requirements pass".config(enabled = available, timeout = limit) {
            val (result, verdict) = verify(ok)
            result.exitCode shouldBe 0
            verdict shouldBe Verdict.PASSED
            result.stdout shouldContain "value 6000.0"
        }

        "a violated requirement ends with exit 3".config(enabled = available, timeout = limit) {
            val (result, verdict) = verify("$ok\n$bad")
            result.exitCode shouldBe 3
            verdict shouldBe Verdict.VIOLATED
        }

        "violated wins over not checked".config(enabled = available, timeout = limit) {
            verify("$bad\n$open").first.exitCode shouldBe 3
        }

        "a failed expectShape is a report and exit 3".config(enabled = available, timeout = limit) {
            val (result, verdict) = verify("expectShape(box, \"box\") { volumeBetween(1.0, 2.0) }")
            result.exitCode shouldBe 3
            verdict shouldBe Verdict.VIOLATED
            result.stderr shouldContain "volume_between"
        }

        // ADR-0200.
        fun waive(rule: String) = """waive("local#$rule", "why", "me", "2026-01-10", "2026-01-20")"""

        "a waived violation passes with waivers, both ends of the span included".config(
            enabled = available,
            timeout = limit,
        ) {
            for (day in listOf("2026-01-10", "2026-01-20")) {
                val (result, verdict) = verify("$bad\n${waive("bad")}", day)
                result.exitCode shouldBe 0
                verdict shouldBe Verdict.PASSED_WITH_WAIVERS
                result.stdout shouldContain "waived by me on 2026-01-10 until 2026-01-20: why"
                result.stdout shouldContain "1 waived"
            }
        }

        "an expired or not yet valid waiver stays violated".config(enabled = available, timeout = limit) {
            val (expired, verdict) = verify("$bad\n${waive("bad")}", "2026-01-21")
            expired.exitCode shouldBe 3
            verdict shouldBe Verdict.VIOLATED
            expired.stdout shouldContain "waiver EXPIRED on 2026-01-20"
            val (early, _) = verify("$bad\n${waive("bad")}", "2026-01-09")
            early.exitCode shouldBe 3
            early.stdout shouldContain "waiver NOT YET VALID before 2026-01-10"
        }

        "a waiver on a satisfied rule is visible, a second violation stays open".config(
            enabled = available,
            timeout = limit,
        ) {
            val (unused, verdict) = verify("$ok\n${waive("ok")}", "2026-01-15")
            unused.exitCode shouldBe 0
            verdict shouldBe Verdict.PASSED
            unused.stdout shouldContain "not_applicable kstep#unusedWaiver/1"
            val second = bad.replace("\"bad\"", "\"other\"")
            verify("$bad\n$second\n${waive("bad")}", "2026-01-15").first.exitCode shouldBe 3
        }

        // ADR-0202: a failed expectShape still reports the packages of the run.
        "a failed expectShape lists the rule package".config(enabled = available, timeout = limit) {
            File(workDir, "demo.kstep-rules.json").writeText(demoRulePackage())
            val use = """use("demo-works", "2026-03", "demo.kstep-rules.json")"""
            val body = standards(use) + "\nexpectShape(box, \"box\") { volumeBetween(1.0, 2.0) }"
            val (result, _) = verify(body, "2026-03-31")
            result.exitCode shouldBe 3
            val report = VerifyReportFormat.decode(File(workDir, "report.json").readText())
            report.packages.map { it.id } shouldBe listOf("demo-works")
        }

        "an impossible measurement is incomplete".config(enabled = available, timeout = limit) {
            val (result, verdict) = verify("box.close()\nrequirement(\"R\", \"t\", shape = box) { valid() }")
            result.exitCode shouldBe 4
            verdict shouldBe Verdict.INCOMPLETE
        }
    })
