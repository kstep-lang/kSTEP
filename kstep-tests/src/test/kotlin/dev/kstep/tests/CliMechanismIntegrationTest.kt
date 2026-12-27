package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private val PLAIN =
    """
    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    fun part(id: String): ProductDefinition {
        val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val f = productDefinitionFormation(id + "-F") { ofProduct = p }.getOrThrow()
        return productDefinition(id + "-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
    val asm = part("ASM")
    val car = part("CAR")
    val uCar = nextAssemblyUsageOccurrence("U-CAR") { name = "U-CAR"; relatingProductDefinition = asm; relatedProductDefinition = car }.getOrThrow()
    val bed = part("BED")
    val uBed = nextAssemblyUsageOccurrence("U-BED") { name = "U-BED"; relatingProductDefinition = asm; relatedProductDefinition = bed }.getOrThrow()
    stepFile(fileName = "m.step", timestamp = "2026-01-01T00:00:00") {
        roots(uBed, uCar)
    """.trimIndent()

private val MECHANISM =
    """
    mechanism(of = asm, name = "X axis") {
        val g = ground(uBed)
        val c = link("carriage", uCar)
        prismatic("slide", g, c, at = Vec3.ZERO, axis = Vec3.X)
    }
    """.trimIndent()

/** The CLI with a mechanism, without geometry and without OCCT (ADR-0218). */
class CliMechanismIntegrationTest :
    StringSpec({
        val workDir = Files.createTempDirectory("kstep-mechanism-cli").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val with = File(workDir, "with.kstep.kts").apply { writeText("$PLAIN\n$MECHANISM\n}\n") }
        val without = File(workDir, "without.kstep.kts").apply { writeText("$PLAIN\n}\n") }

        afterSpec { workDir.deleteRecursively() }

        "export writes the same bytes and notes the mechanism only when there is one".config(timeout = 180.seconds) {
            fun export(
                script: File,
                out: String,
            ): Pair<ByteArray, String> {
                val target = File(workDir, out)
                val result =
                    runner.run(
                        "export",
                        script.absolutePath,
                        "--out",
                        target.absolutePath,
                        timeoutSeconds = 170,
                    )
                result.exitCode shouldBe 0
                return target.readBytes() to result.stderr
            }
            val (a, noteA) = export(with, "a.step")
            val (b, noteB) = export(without, "b.step")
            a.toList() shouldBe b.toList()
            noteA shouldContain "the model declares 1 mechanism(s)"
            noteB shouldNotContain "mechanism"
        }

        "render --at with an unknown joint and without geometry writes nothing".config(timeout = 180.seconds) {
            for ((at, expected) in listOf("nope=1" to "KSTEP-K-009", "slide=1" to "KSTEP-K-013", "slide=0" to "--at")) {
                val out = File(workDir, "picture.svg")
                val result =
                    runner.run("render", with.absolutePath, "--at", at, "-o", out.absolutePath, timeoutSeconds = 170)
                result.exitCode shouldBe 1
                result.stderr shouldContain expected
                out.exists() shouldBe false
            }
            val json =
                runner.run("render", with.absolutePath, "--at", "nope=1", "--output", "json", timeoutSeconds = 170)
            json.exitCode shouldBe 1
            json.stdout shouldContain "\"errorKind\":\"position_failed\""
        }

        // ADR-0221: every refusal comes before anything is written, and needs no OCCT.
        "export --kinematics without geometry or without a mechanism writes nothing".config(timeout = 180.seconds) {
            for ((script, expected) in listOf(with to "KSTEP-S-", without to "KSTEP-K-009")) {
                val out = File(workDir, "kinematics.step")
                val result =
                    runner.run(
                        "export",
                        script.absolutePath,
                        "--kinematics",
                        "--out",
                        out.absolutePath,
                        "--output",
                        "json",
                        timeoutSeconds = 170,
                    )
                result.exitCode shouldBe 1
                result.stdout shouldContain expected
                out.exists() shouldBe false
            }
        }

        "export --kinematics needs a step target".config(timeout = 180.seconds) {
            val script =
                File(workDir, "targets.kstep.kts").apply {
                    writeText("$PLAIN\n$MECHANISM\nexport { stl(\"a.stl\") }\n}\n")
                }
            val result =
                runner.run("export", script.absolutePath, "--all-targets", "--kinematics", timeoutSeconds = 170)
            result.exitCode shouldBe 1
            (result.stdout + result.stderr) shouldContain "--kinematics applies only to a step target"
            File(workDir, "a.stl").exists() shouldBe false
        }

        "render and drawing have no --kinematics".config(timeout = 180.seconds) {
            for (command in listOf("render", "drawing")) {
                val result = runner.run(command, with.absolutePath, "--kinematics", timeoutSeconds = 170)
                result.exitCode shouldBe 2
                result.stderr shouldContain "--kinematics"
            }
        }

        "export and drawing have no --at".config(timeout = 180.seconds) {
            for (command in listOf("export", "drawing")) {
                val result = runner.run(command, with.absolutePath, "--at", "slide=1", timeoutSeconds = 170)
                result.exitCode shouldBe 2
                result.stderr shouldContain "--at"
            }
        }
    })
