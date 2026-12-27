package dev.kstep.tests

import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.Verdict
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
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

        // ADR-0202.
        fun packageFile() = file("demo.kstep-rules.json", demoRulePackage())

        fun standardsScript(
            sector: String = "machinery",
            extra: String = "",
        ): String {
            val use = """use("demo-works", "2026-03", "demo.kstep-rules.json")"""
            return script(standards(use, sector = sector) + "\n" + extra)
        }

        fun attested(sector: String = "machinery"): String {
            packageFile()
            val attest = attestScript().removePrefix("stepFile(fileName = \"v.step\") {\n").removeSuffix("\n}\n")
            return standardsScript(sector, attest)
        }

        "a fitting rule package is listed with the hash of its input and does not change the verdict".config(
            timeout = limit,
        ) {
            val result = verify(attested(), "--as-of", "2026-03-31", "--out", "pack.json")
            result.exitCode shouldBe 0
            result.stdout shouldContain "not_applicable kstep#rulePackage/1 [rulePackage demo-works@2026-03]: "
            val report = decode("pack.json")
            val used = report.packages.single()
            used.id shouldBe "demo-works"
            used.edition shouldBe "2026-03"
            used.sha256 shouldBe sha256(File(workDir, "demo.kstep-rules.json"))
            report.inputs.single { it.path == "demo.kstep-rules.json" }.sha256 shouldBe used.sha256
        }

        "a package of another sector is incomplete, an input but not a used package".config(timeout = limit) {
            val result = verify(attested("vehicles"), "--as-of", "2026-03-31", "--out", "sector.json")
            result.exitCode shouldBe 4
            val report = decode("sector.json")
            report.packages shouldBe emptyList()
            report.inputs.map { it.path } shouldContain "demo.kstep-rules.json"
        }

        "an expired package ends with exit 1, no report, and an old report file stays".config(timeout = limit) {
            packageFile()
            val old = file("expired.json", "keep")
            val result = verify(standardsScript(), "--as-of", "2027-03-01", "--out", "expired.json")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-N-007"
            old.readText() shouldBe "keep"
        }

        "a caught use error and a script with only standards are incomplete".config(timeout = limit) {
            packageFile()
            val wrongId = """runCatching { use("demo-else", "2026-03", "demo.kstep-rules.json") }"""
            verify(script(standards(wrongId)), "--as-of", "2026-03-31").exitCode shouldBe 4
            // A missing file stays a named input: caught or not, the run ends without a report (ADR-0198 D5).
            val absent = """runCatching { use("demo-works", "2026-03", "absent.json") }"""
            val missing = verify(script(standards(absent)), "--as-of", "2026-03-31")
            missing.exitCode shouldBe 1
            missing.stderr shouldContain "KSTEP-R-001"
            val only = verify(standardsScript(), "--as-of", "2026-03-31")
            only.exitCode shouldBe 4
            only.stdout shouldContain "Verdict: incomplete\n"
        }

        "the report never overwrites a rule package".config(timeout = limit) {
            val pack = packageFile()
            val result = verify(standardsScript(), "--as-of", "2026-03-31", "--out", "demo.kstep-rules.json")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-R-003"
            pack.readText() shouldBe demoRulePackage()
        }

        "a rule package changed after use ends with exit 1".config(timeout = limit) {
            val path = packageFile().absolutePath.replace('\\', '/')
            val overwrite = "java.io.File(\"$path\").appendText(\" \")"
            val result = verify(standardsScript(extra = overwrite), "--as-of", "2026-03-31", "--out", "swap.json")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-R-001: a rule package changed during the run"
            File(workDir, "swap.json").exists() shouldBe false
        }

        // ADR-0203.
        fun valuesScript(
            body: String,
            sector: String = "machinery",
        ): String {
            File(workDir, "rules").mkdirs()
            File(workDir, VALUES_FILE).writeText(valuesRulePackage())
            return script(standards(VALUES_USE, sector = sector) + "\n" + body)
        }

        fun attestedBody(): String =
            attestScript().removePrefix("stepFile(fileName = \"v.step\") {\n").removeSuffix("\n}\n")

        "a read standard value is listed with its provenance in text and report".config(timeout = limit) {
            val content = valuesScript(standardCall() + "\n" + attestedBody())
            val result = verify(content, "--as-of", "2026-03-31", "--out", "values.json")
            result.exitCode shouldBe 0
            result.stdout shouldContain
                "not_applicable kstep#standardValue/1 [standardValue demo-values@2026-03#demo-holes]: "
            result.stdout shouldContain "row size='A1', fit='loose', column 'diameter', value 12.5 mm"
            val read = decode("values.json").results.single { it.rule == "kstep#standardValue/1" }
            read.subject.id shouldBe "demo-values@2026-03#demo-holes"
            read.measurement shouldBe
                dev.kstep.rules.report.Measurement
                    .Values(value = 12.5, unit = "mm")
        }

        "another sector and a caught standard error are incomplete".config(timeout = limit) {
            val other = valuesScript(standardCall() + "\n" + attestedBody(), sector = "vehicles")
            verify(other, "--as-of", "2026-03-31").exitCode shouldBe 4
            val caught = "runCatching { ${standardCall(size = "Z9")} }\n" + attestedBody()
            val result = verify(valuesScript(caught), "--as-of", "2026-03-31")
            result.exitCode shouldBe 4
            result.stdout shouldContain "kstep#rejectedDeclaration"
        }

        "a failed lookup or unit ends with exit 1, no report, and an old report file stays".config(timeout = limit) {
            val cases = listOf(standardCall(size = "Z9") to "KSTEP-N-011", standardCall(unit = "deg") to "KSTEP-N-012")
            for ((call, code) in cases) {
                val old = file("lookup.json", "keep")
                val result = verify(valuesScript(call), "--as-of", "2026-03-31", "--out", "lookup.json")
                result.exitCode shouldBe 1
                result.stderr shouldContain code
                old.readText() shouldBe "keep"
            }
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

        // ADR-0205.
        fun skeletonVerifyScript(extra: String = ""): String {
            file(SKELETON_FILE, skeletonJson())
            return script(standards(SKELETON_USE) + "\n" + skeletonCall() + "\n" + extra)
        }

        "a skeleton report names the skeleton hash and nothing of the values file".config(timeout = limit) {
            val values = tempValuesFile()
            try {
                val result =
                    verify(
                        skeletonVerifyScript(),
                        "--as-of",
                        "2026-03-31",
                        "--standard-values",
                        values.absolutePath,
                        "--out",
                        "skeleton.json",
                    )
                result.exitCode shouldBe 4
                result.stderr shouldNotContain "KSTEP-N-017"
                val report = decode("skeleton.json")
                val used = report.packages.single()
                used.sha256 shouldBe sha256(File(workDir, SKELETON_FILE))
                report.inputs.map { it.path } shouldBe listOf("v.kstep.kts", SKELETON_FILE)
                val text = File(workDir, "skeleton.json").readText()
                for (shown in listOf(text, result.stdout, result.stderr)) {
                    requireNoValueLeak(shown)
                    shown shouldNotContain sha256(values)
                    shown shouldNotContain values.parentFile.name
                    shown shouldNotContain values.name
                }
                result.stdout shouldContain "value withheld"

                val before = values.readText()
                val onto =
                    verify(
                        skeletonVerifyScript(),
                        "--as-of",
                        "2026-03-31",
                        "--standard-values",
                        values.absolutePath,
                        "--out",
                        values.absolutePath,
                    )
                onto.exitCode shouldBe 1
                onto.stderr shouldContain "KSTEP-R-003"
                values.readText() shouldBe before
            } finally {
                values.parentFile.deleteRecursively()
            }
        }

        "a values file in the project is a warning, the exit code stays".config(timeout = limit) {
            file("inside.json", valuesJson())
            val result =
                verify(skeletonVerifyScript(), "--as-of", "2026-03-31", "--standard-values", "inside.json")
            result.exitCode shouldBe 4
            result.stderr shouldContain "KSTEP-N-017 warning: values file 1"
            result.stderr shouldNotContain "inside.json"
            result.stderr shouldNotContain workDir.name
        }

        "a values file is never an input file of a report".config(timeout = limit) {
            file("secret-values.kstep-values.json", valuesJson())
            file("renamed.json", valuesJson())
            val attempts =
                listOf(
                    "inputFile(\"secret-values.kstep-values.json\")",
                    "inputFile(\"renamed.json\")",
                    "readInput(\"renamed.json\")",
                    "runCatching { standards(\"DE\", \"machinery\") { use(\"a\", \"1\", \"renamed.json\") } }",
                )
            for (attempt in attempts) {
                File(workDir, "leak.json").delete()
                val result = verify(script(OPEN + "\n" + attempt), "--out", "leak.json")
                withClue(attempt) {
                    result.exitCode shouldBe 1
                    result.stderr shouldContain "KSTEP-R-001"
                    result.stderr shouldContain "a values file must not be an input file"
                    File(workDir, "leak.json").exists() shouldBe false
                    requireNoValueLeak(result.stdout)
                }
            }
        }

        // ADR-0206: the B2 cell of the fixture is entered, not verified.
        "a requirement with a value that is not verified is not_checked, the rest is judged".config(timeout = limit) {
            file(SKELETON_FILE, skeletonJson())
            val values = tempValuesFile()
            try {
                val body =
                    standards(SKELETON_USE) + "\n" +
                        "requirement(\"A\", \"t\") { volume() lessOrEqual ${skeletonCall(size = "B2")}.value }\n" +
                        "requirement(\"B\", \"t\") { notMeasurable(\"manual\") }"
                val result =
                    verify(
                        script(body),
                        "--as-of",
                        "2026-03-31",
                        "--standard-values",
                        values.absolutePath,
                        "--out",
                        "missing.json",
                    )
                result.exitCode shouldBe 4
                val rules = decode("missing.json").results.map { it.rule }
                rules shouldContain "local#A"
                rules shouldContain "local#B"
                rules shouldContain "kstep#missingStandardValue/1"
                val text = File(workDir, "missing.json").readText()
                for (shown in listOf(text, result.stdout, result.stderr)) {
                    requireNoValueLeak(shown)
                    shown shouldNotContain values.name
                    shown shouldNotContain values.parentFile.name
                    shown shouldNotContain sha256(values)
                }
            } finally {
                values.parentFile.deleteRecursively()
            }
        }

        "a value that is not delivered outside a check ends the script with a partial report".config(timeout = limit) {
            file(SKELETON_FILE, skeletonJson())
            val values = tempValuesFile()
            try {
                val body =
                    standards(SKELETON_USE) + "\n" +
                        "requirement(\"A\", \"t\") { notMeasurable(\"manual\") }\n" +
                        "val d = ${skeletonCall()}.value\n" +
                        "${skeletonCall(size = "B2")}\n" +
                        "requirement(\"Z\", \"t\") { notMeasurable(\"manual\") }"
                val result =
                    verify(
                        script(body),
                        "--as-of",
                        "2026-03-31",
                        "--standard-values",
                        values.absolutePath,
                        "--out",
                        "ended.json",
                    )
                result.exitCode shouldBe 4
                result.stderr shouldContain "KSTEP-N-015"
                result.stderr shouldContain "row size='B2', fit='loose', column 'diameter'"
                result.stderr shouldContain "the script ended at this point"
                result.stdout shouldContain "Report written: ended.json"
                val rules = decode("ended.json").results.map { it.rule }
                rules shouldContain "local#A"
                rules shouldContain "kstep#scriptEnded"
                (("local#Z") in rules) shouldBe false
                for (shown in listOf(File(workDir, "ended.json").readText(), result.stdout, result.stderr)) {
                    requireNoValueLeak(shown)
                    shown shouldNotContain values.name
                    shown shouldNotContain sha256(values)
                }
            } finally {
                values.parentFile.deleteRecursively()
            }
        }

        "an unusable values file ends verify with its code before the script runs".config(timeout = limit) {
            val result = verify("error(\"ran\")\n", "--standard-values", "absent-values.json")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-N-002"
            result.stderr shouldNotContain "absent-values"
            result.stderr shouldNotContain "ran\n"
        }

        // ADR-0214.
        fun fitScript(required: String) =
            script(
                """requirement("FIT-1", "t") {
                    fit(
                        nominal = 20.0,
                        hole = deviations("demo-A", lower = 0.010, upper = 0.030),
                        shaft = deviations("demo-b", lower = -0.040, upper = -0.020),
                        required = FitKind.$required,
                    )
                }""",
            )

        "a fulfilled fit passes and shows its clearance".config(timeout = limit) {
            val result = verify(fitScript("CLEARANCE"), "--as-of", "2026-01-31")
            result.exitCode shouldBe 0
            result.stdout shouldContain
                "  satisfied    local#FIT-1 [model FIT-1]: clearance fit, clearance 0.03 to 0.07 mm; "
            result.stdout shouldContain "hole 'demo-A', shaft 'demo-b' as stated, not checked against a standard\n"
        }

        "a violated fit ends with exit 3".config(timeout = limit) {
            val result = verify(fitScript("INTERFERENCE"), "--as-of", "2026-01-31")
            result.exitCode shouldBe 3
            result.stdout shouldContain "an interference fit is required, but it is a clearance fit"
        }
    })
