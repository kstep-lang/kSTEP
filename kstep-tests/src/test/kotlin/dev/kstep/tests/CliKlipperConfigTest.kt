package dev.kstep.tests

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private val PARTS =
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
    fun use(id: String) = nextAssemblyUsageOccurrence("U-" + id) { name = "U-" + id; relatingProductDefinition = asm; relatedProductDefinition = part(id) }.getOrThrow()
    val uBed = use("BED")
    val uRod = use("ROD")
    val uCar = use("CAR")
    stepFile(fileName = "m.step", timestamp = "2026-01-01T00:00:00") {
        roots(uBed, uRod, uCar)
        mechanism(of = asm, name = "X axis") {
            val g = ground(uBed)
            val r = link("spindle", uRod)
            val c = link("carriage", uCar)
            prismatic("slide", g, c, at = Vec3.ZERO, axis = Vec3.X, rangeMm = 0.0..200.0)
    """.trimIndent()

private val AXIS =
    """
    $PARTS
            val motor = revolute("spindle", g, r, at = Vec3.ZERO, axis = Vec3.X)
            screw("nut", r, c, at = Vec3.ZERO, axis = Vec3.X, pitchMm = 5.0)
            drive(motor)
        }
    }
    """.trimIndent()

// The rod is fixed to the ground by a second sliding joint, so the slide has no screw.
private val FREE =
    """
    $PARTS
            prismatic("other", g, r, at = Vec3.ZERO, axis = Vec3.X, rangeMm = 0.0..10.0)
        }
    }
    """.trimIndent()

/** `kstep klipper-config` in real processes, without geometry and without OCCT (ADR-0220). */
class CliKlipperConfigTest :
    StringSpec({
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-klipper-cli").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        File(workDir, "axis.kstep.kts").writeText(AXIS)

        afterSpec { workDir.deleteRecursively() }

        fun run(
            script: String,
            out: String,
        ) = runner.run("klipper-config", script, "--out", out, timeoutSeconds = 170)

        "a driven axis gives the same template on every run".config(timeout = limit) {
            val first = run("axis.kstep.kts", "a.cfg")
            withClue(first.stderr) { first.exitCode shouldBe 0 }
            first.stdout shouldContain "Klipper template written: a.cfg (13 open entries). Not tested on a machine"
            val text = File(workDir, "a.cfg").readText()
            text shouldContain "\nrotation_distance: 5\n"
            text shouldContain "\nposition_min: 0\n"
            text shouldContain "\nposition_max: 200\n"
            run("axis.kstep.kts", "b.cfg").exitCode shouldBe 0
            File(workDir, "b.cfg").readBytes().toList() shouldBe File(workDir, "a.cfg").readBytes().toList()
        }

        "an existing file is never replaced and the script does not run".config(timeout = limit) {
            File(workDir, "marker.kstep.kts").writeText("java.io.File(\"ran.marker\").writeText(\"x\")\n$AXIS")
            val target = File(workDir, "keep.cfg").apply { writeText("filled in by hand\n") }
            val result = run("marker.kstep.kts", "keep.cfg")
            result.exitCode shouldBe 1
            result.stderr shouldContain "KSTEP-G-004"
            target.readText() shouldBe "filled in by hand\n"
            File(workDir, "ran.marker").exists() shouldBe false
            // Control: with a new file the same script runs.
            run("marker.kstep.kts", "new.cfg").exitCode shouldBe 0
            File(workDir, "ran.marker").exists() shouldBe true
        }

        "the script itself and a missing folder are refused".config(timeout = limit) {
            val script = File(workDir, "input.cfg").apply { writeText(AXIS) }
            val self = run("input.cfg", "input.cfg")
            self.exitCode shouldBe 1
            self.stderr shouldContain "KSTEP-G-004"
            script.readText() shouldBe AXIS
            val missing = run("axis.kstep.kts", "no-folder/a.cfg")
            missing.exitCode shouldBe 1
            missing.stderr shouldContain "KSTEP-G-004"
            File(workDir, "no-folder").exists() shouldBe false
        }

        "a free sliding joint is refused and nothing is written".config(timeout = limit) {
            File(workDir, "free.kstep.kts").writeText(FREE)
            val result = run("free.kstep.kts", "free.cfg")
            withClue(result.stderr) { result.exitCode shouldBe 1 }
            result.stderr shouldContain "KSTEP-G-001"
            File(workDir, "free.cfg").exists() shouldBe false
        }

        "a script that ends the process gives no file and no success".config(timeout = limit) {
            File(workDir, "exit.kstep.kts").writeText("kotlin.system.exitProcess(0)\n")
            val result = run("exit.kstep.kts", "exit.cfg")
            result.exitCode shouldBe 1
            result.stderr shouldContain "no file was written"
            File(workDir, "exit.cfg").exists() shouldBe false
        }
    })
