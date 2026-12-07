package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

private const val VALID_BODY =
    """
    stepFile(fileName = "x.step") { root(usage("U1", pd("TOP"), pd("LEAF"))) }
    """

private const val CYCLE_WITH_BOX_BODY =
    """
    val a = pd("A")
    val b = pd("B")
    val box = OcctKernel.makeBox(10.0, 20.0, 30.0)
    stepFile(fileName = "x.step") {
        root(usage("U1", a, b))
        root(usage("U2", b, a))
        shape(a, box)
    }
    """

/**
 * Subprocess-level coverage for `kstep render --validate` (ADR-0024, wave I1). The text-card paths
 * need neither OCCT nor PlaneGCS; the one geometry case is gated on the native bridge.
 */
class CliRenderValidateIntegrationTest :
    StringSpec({
        val workDir = File("build/cli-render-validate-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun script(
            name: String,
            body: String,
        ): File {
            File(workDir, name.removeSuffix(".kstep.kts") + ".out").delete()
            return File(workDir, name).apply { writeText(VALIDATE_PRELUDE + body.trimIndent()) }
        }

        fun outFile(name: String) = File(workDir, name).apply { delete() }

        "a usage cycle with --validate fails with KSTEP-W-002 and writes no file" {
            val s = script("rcycle.kstep.kts", CYCLE_BODY)
            val out = outFile("rcycle.svg")
            val result = runner.run("render", s.name, "-o", out.name, "--validate")
            result.exitCode shouldBe 1
            result.stdout shouldContain "Model validation failed"
            result.stdout shouldContain "KSTEP-W-002"
            result.stdout shouldContain "Nothing was written."
            out.exists() shouldBe false
        }

        "a pre-existing output file is left untouched by a failed validation" {
            val s = script("rkeep.kstep.kts", CYCLE_BODY)
            val out = File(workDir, "rkeep.svg").apply { writeText("previous content") }
            val result = runner.run("render", s.name, "-o", out.name, "--validate")
            result.exitCode shouldBe 1
            out.readText() shouldBe "previous content"
        }

        "--output json --validate on a cycle reports command render" {
            val s = script("rjson.kstep.kts", CYCLE_BODY)
            val out = outFile("rjson.svg")
            val result = runner.run("render", "--output", "json", "--validate", "-o", out.name, s.name)
            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "error"
            json["errorKind"]?.jsonPrimitive?.content shouldBe "model_validation_failed"
            json["command"]?.jsonPrimitive?.content shouldBe "render"
            out.exists() shouldBe false
        }

        "a valid assembly with --validate renders and reports that validation passed" {
            val s = script("rok.kstep.kts", VALID_BODY)
            val out = outFile("rok.svg")
            val result = runner.run("render", s.name, "-o", out.name, "--validate")
            result.exitCode shouldBe 0
            result.stdout shouldContain "Wrote ${out.name}"
            result.stdout shouldContain "Model validation passed"
            out.exists() shouldBe true
        }

        "--output json --validate on a valid model adds the validation object" {
            val s = script("rokjson.kstep.kts", VALID_BODY)
            val out = outFile("rokjson.svg")
            val result = runner.run("render", "--output", "json", "--validate", "-o", out.name, s.name)
            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "success"
            json["validation"]!!.jsonObject["valid"]?.jsonPrimitive?.boolean shouldBe true
        }

        "regression: without --validate a cyclic script still renders and the output has no validation" {
            val s = script("rnoflag.kstep.kts", CYCLE_BODY)
            val out = outFile("rnoflag.svg")
            val text = runner.run("render", s.name, "-o", out.name)
            text.exitCode shouldBe 0
            text.stdout shouldBe "Wrote ${out.name}\n"
            val json = runner.run("render", "--output", "json", "-o", out.name, s.name)
            json.exitCode shouldBe 0
            json.stdout shouldNotContain "validation"
        }

        "a pathologically deep usage chain makes render --validate fail closed with KSTEP-S-005" {
            val s =
                script(
                    "rdeep.kstep.kts",
                    """
                    val defs = (0..300).map { pd("D" + it) }
                    stepFile(fileName = "x.step") {
                        for (i in 0 until 300) root(usage("U" + i, defs[i], defs[i + 1]))
                    }
                    """,
                )
            val out = outFile("rdeep.svg")
            val result =
                runner.run(
                    "render",
                    "--output",
                    "json",
                    "--validate",
                    "-o",
                    out.name,
                    s.name,
                    timeoutSeconds = 300,
                )
            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["errorKind"]?.jsonPrimitive?.content shouldBe "model_validation_unavailable"
            json["code"]?.jsonPrimitive?.content shouldBe "KSTEP-S-005"
            json["command"]?.jsonPrimitive?.content shouldBe "render"
            out.exists() shouldBe false
        }

        "mesh and glb targets also fail before any file is written" {
            val s = script("rmesh.kstep.kts", CYCLE_BODY)
            for (format in listOf("stl", "glb")) {
                val out = outFile("rmesh.$format")
                val result = runner.run("render", s.name, "-f", format, "-o", out.name, "--validate")
                result.exitCode shouldBe 1
                result.stdout shouldContain "KSTEP-W-002"
                out.exists() shouldBe false
            }
        }

        "a real shape with a cyclic structure fails with --validate and renders without".config(enabled = available) {
            val s = script("rbox.kstep.kts", CYCLE_WITH_BOX_BODY)
            val out = outFile("rbox.glb")
            val failed = runner.run("render", s.name, "-f", "glb", "-o", out.name, "--validate")
            failed.exitCode shouldBe 1
            failed.stdout shouldContain "KSTEP-W-002"
            out.exists() shouldBe false
            val plain = runner.run("render", s.name, "-f", "glb", "-o", out.name)
            plain.exitCode shouldBe 0
            out.exists() shouldBe true
        }
    })
