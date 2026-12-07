package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File

private fun block(body: String) = "```kstep\n" + (VALIDATE_PRELUDE + body).trimIndent() + "\n```\n"

private const val VALID_BLOCK_BODY =
    """
    stepFile(fileName = "x.step") { root(usage("U1", pd("TOP"), pd("LEAF"))) }
    """

/** Subprocess-level coverage for `kstep asciidoc --validate` (ADR-0024, wave I1). No OCCT needed. */
class CliAsciidocValidateIntegrationTest :
    StringSpec({
        val workDir = File("build/cli-asciidoc-validate-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)

        "a cyclic block with --validate fails with file:line and writes nothing" {
            val input = File(workDir, "c1.adoc").apply { writeText("= T\n\n" + block(CYCLE_BODY)) }
            val output = File(workDir, "c1-out.adoc").apply { delete() }
            val image = File(workDir, "c1-1.svg").apply { delete() }
            val result = runner.run("asciidoc", "--input", input.name, "--output", output.name, "--validate")
            result.exitCode shouldBe 1
            result.stderr shouldContain "Model validation failed"
            result.stderr shouldContain "KSTEP-W-002"
            result.stderr shouldContain "c1.adoc:3"
            output.exists() shouldBe false
            image.exists() shouldBe false
        }

        "--on-error card does not turn a validation failure into a card" {
            val input = File(workDir, "c2.adoc").apply { writeText(block(CYCLE_BODY)) }
            val output = File(workDir, "c2-out.adoc").apply { delete() }
            val result =
                runner.run(
                    "asciidoc",
                    "--input",
                    input.name,
                    "--output",
                    output.name,
                    "--validate",
                    "--on-error",
                    "card",
                )
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-W-002"
            output.exists() shouldBe false
        }

        "a valid block with --validate renders" {
            val input = File(workDir, "ok.adoc").apply { writeText(block(VALID_BLOCK_BODY)) }
            val output = File(workDir, "ok-out.adoc").apply { delete() }
            val result = runner.run("asciidoc", "--input", input.name, "--output", output.name, "--validate")
            result.exitCode shouldBe 0
            output.readText() shouldContain "image::"
        }

        "regression: without --validate a cyclic block still renders" {
            val input = File(workDir, "c3.adoc").apply { writeText(block(CYCLE_BODY)) }
            val output = File(workDir, "c3-out.adoc").apply { delete() }
            val result = runner.run("asciidoc", "--input", input.name, "--output", output.name)
            result.exitCode shouldBe 0
            output.exists() shouldBe true
        }

        "tree mode reports the failing file and the invalid page produces no output" {
            val inputDir =
                File(workDir, "tree-in").apply {
                    deleteRecursively()
                    mkdirs()
                }
            val outputDir = File(workDir, "tree-out").apply { deleteRecursively() }
            File(inputDir, "bad.adoc").writeText(block(CYCLE_BODY))
            val result =
                runner.run(
                    "asciidoc",
                    "--input-dir",
                    inputDir.name,
                    "--output-dir",
                    outputDir.name,
                    "--validate",
                )
            result.exitCode shouldBe 1
            result.stderr shouldContain "bad.adoc"
            result.stderr shouldContain "KSTEP-W-002"
            File(outputDir, "bad.adoc").exists() shouldBe false
        }

        "a macro-referenced external script is validated too" {
            File(workDir, "ext-cycle.kstep.kts").writeText((VALIDATE_PRELUDE + CYCLE_BODY).trimIndent())
            val input = File(workDir, "m1.adoc").apply { writeText("kstep::ext-cycle.kstep.kts[]\n") }
            val output = File(workDir, "m1-out.adoc").apply { delete() }
            val result = runner.run("asciidoc", "--input", input.name, "--output", output.name, "--validate")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-W-002"
            output.exists() shouldBe false
        }
    })
