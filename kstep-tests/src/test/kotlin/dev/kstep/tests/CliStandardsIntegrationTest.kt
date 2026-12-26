package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

// ADR-0207: the whole chain in real processes. All numbers, names and texts here are invented.

class CliStandardsIntegrationTest :
    StringSpec({
        val limit = 180.seconds

        "new, export-template, fill in, import, verify: entered values are not passed".config(timeout = limit) {
            val root = Files.createTempDirectory("kstep-standards-it").toFile().canonicalFile
            val workDir = File(root, "project").apply { mkdirs() }
            val licensed = File(root, "licensed").apply { mkdirs() }
            val runner = CliProcessRunner(workDir)
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            File(workDir, "v.kstep.kts").writeText(
                "stepFile(fileName = \"v.step\") {\n" +
                    "    standards(\"DE\", \"machinery\") { $SKELETON_USE }\n" +
                    "    requirement(\"A\", \"t\") { volume() lessOrEqual ${skeletonCall()}.value }\n" +
                    "}\n",
            )
            val values = File(licensed, "secret-values.kstep-values.json")
            val csv = File(licensed, "secret-values.kstep-values.csv")

            val created =
                runner.run(
                    "standards",
                    "new",
                    "--skeleton",
                    SKELETON_FILE,
                    "--out",
                    values.path,
                    "--document",
                    "SECRETDOC",
                )
            created.exitCode shouldBe 0
            val template =
                runner.run(
                    "standards",
                    "export-template",
                    "--skeleton",
                    SKELETON_FILE,
                    "--table",
                    "demo-holes",
                    "--separator",
                    "semicolon",
                    "--out",
                    csv.path,
                )
            template.exitCode shouldBe 0
            val lines = csv.readText().split("\r\n")
            lines[0] shouldBe "size;fit;diameter [mm];angle [deg]"
            lines[1] shouldBe "A1;loose;;"
            csv.writeText(lines[0] + "\r\nA1;loose;73,125;\r\n")
            val imported =
                runner.run(
                    "standards",
                    "import",
                    csv.path,
                    "--skeleton",
                    SKELETON_FILE,
                    "--values",
                    values.path,
                    "--table",
                    "demo-holes",
                    "--separator",
                    "semicolon",
                    "--decimal",
                    "comma",
                    "--place",
                    "SECRETPLACE",
                    "--by",
                    "SECRETBY",
                )
            imported.exitCode shouldBe 0
            imported.stdout shouldContain "1 captured (entered, not verified)"

            val verified =
                runner.run(
                    "verify",
                    "v.kstep.kts",
                    "--as-of",
                    "2026-03-31",
                    "--standard-values",
                    values.path,
                    "--out",
                    "report.json",
                )
            verified.exitCode shouldBe 4
            val report = File(workDir, "report.json").readText()
            report shouldContain "kstep#missingStandardValue/1"
            for (result in listOf(created, template, imported, verified)) {
                for (shown in listOf(result.stdout, result.stderr, report)) {
                    requireNoValueLeak(shown)
                    shown shouldNotContain licensed.path
                }
            }

            val usage = runner.run("standards", "import", csv.path)
            usage.exitCode shouldBe 2
            usage.stderr shouldNotContain licensed.path
            val failed =
                runner.run(
                    "standards",
                    "new",
                    "--skeleton",
                    SKELETON_FILE,
                    "--out",
                    values.path,
                    "--document",
                    "d",
                )
            failed.exitCode shouldBe 1
            failed.stderr shouldContain "KSTEP-N-020"
            failed.stderr shouldNotContain licensed.path
            root.deleteRecursively()
        }
    })
