package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.FileSystems
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private val PROFILE =
    """
    bed_shape = 0x0,200x0,200x200,0x200
    max_print_height = 200
    nozzle_diameter = 0.4
    filament_diameter = 1.75
    layer_height = 0.2
    gcode_flavor = marlin
    temperature = 210
    first_layer_temperature = 210
    bed_temperature = 60
    first_layer_bed_temperature = 60
    """.trimIndent()

// Stands in for the slicer: a few fixed lines of G-code, whatever the model is.
private val STAND_IN =
    """
    #!/bin/sh
    printf 'M140 S60\nM104 S210\nG90\nM83\nG1 X1 Y1 Z0.2\nG1 X5 Y1 E1\n' > job.gcode
    """.trimIndent()

/**
 * `print-job prepare` with the real geometry kernel and a shell script as the slicer (ADR-0222): one box gives a closed
 * STL with its size. The class name carries `Occt` for the CI skip gate.
 */
class OcctPrintJobTest :
    StringSpec({
        val workDir = Files.createTempDirectory("kstep-print-job-occt").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val available = OcctKernel.availability() is OcctAvailability.Available

        afterSpec { workDir.deleteRecursively() }

        val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

        if (posix) {
            "a box is prepared as a closed STL with its size".config(enabled = available, timeout = 180.seconds) {
                val name = "hello-box.kstep.kts"
                requireNotNull(OcctPrintJobTest::class.java.getResourceAsStream("/$name")).use { input ->
                    File(workDir, name).outputStream().use { input.copyTo(it) }
                }
                File(workDir, "profile.ini").writeText(PROFILE)
                File(workDir, "slicer").apply { writeText(STAND_IN) }.setExecutable(true)

                fun prepare(
                    out: String,
                    height: Int,
                ) = runner.run(
                    "print-job",
                    "prepare",
                    name,
                    "--slicer",
                    "slicer",
                    "--profile",
                    "profile.ini",
                    "--volume",
                    "0:200,0:200,0:$height",
                    "--max-nozzle",
                    "250",
                    "--max-bed",
                    "100",
                    "--out",
                    out,
                    timeoutSeconds = 170,
                )
                val result = prepare("job", 30)
                withClue(result.stderr) { result.exitCode shouldBe 0 }
                result.stdout shouldContain "size 10 x 20 x 30 mm"
                result.stdout shouldContain "the exported mesh is closed"
                val bytes = File(workDir, "job/model.stl").readBytes()
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(80) shouldBe 12
                // 30 mm do not fit into a room of 29 mm: the folder stays, the exit code says failed.
                prepare("low", 29).exitCode shouldBe 3
                File(workDir, "low/report.json").readText() shouldContain "\"verdict\": \"failed\""
            }
        } else {
            // The stand-in is a shell script, which Windows cannot start: the command has to say so (ADR-0244).
            "a slicer that cannot be started fails with KSTEP-J-005".config(
                enabled = available,
                timeout = 180.seconds,
            ) {
                val name = "hello-box.kstep.kts"
                requireNotNull(OcctPrintJobTest::class.java.getResourceAsStream("/$name")).use { input ->
                    File(workDir, name).outputStream().use { input.copyTo(it) }
                }
                File(workDir, "profile.ini").writeText(PROFILE)
                File(workDir, "slicer").writeText(STAND_IN)
                val result =
                    runner.run(
                        "print-job",
                        "prepare",
                        name,
                        "--slicer",
                        "slicer",
                        "--profile",
                        "profile.ini",
                        "--volume",
                        "0:200,0:200,0:30",
                        "--max-nozzle",
                        "250",
                        "--max-bed",
                        "100",
                        "--out",
                        "job",
                        timeoutSeconds = 170,
                    )
                result.exitCode shouldBe 1
                result.stderr shouldContain "KSTEP-J-005"
            }
        }
    })
