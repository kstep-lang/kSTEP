package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.PreviewRequest
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.RenderFormat
import dev.kstep.shape.kinematics.JointPosition
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

/** The example of ADR-0218 with real geometry: positions, pictures, interference and export. */
class OcctLinearAxisTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-linear-axis").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        val text = OcctLinearAxisTest::class.java.getResource("/linear-axis.kstep.kts")!!.readText()
        val script = File(workDir, "axis.kstep.kts").apply { writeText(text) }

        afterSpec { workDir.deleteRecursively() }

        fun rendered(
            format: RenderFormat,
            at: JointPosition?,
        ): PreviewOutcome.Rendered =
            PreviewRenderer
                .render(PreviewRequest(PreviewSource.ScriptFile(script), format, at = at))
                .shouldBeInstanceOf<PreviewOutcome.Rendered>()

        // The x translation of the only part at y = 10, z = 21: the carriage.
        fun carriageX(outcome: PreviewOutcome.Rendered): Double =
            outcome.parts!!
                .map { it.placement.rowMajor3x4() }
                .single { abs(it[7] - 10.0) < 1e-9 && abs(it[11] - 21.0) < 1e-9 }[3]

        "the carriage of the GLB follows the position".config(enabled = available, timeout = limit) {
            carriageX(rendered(RenderFormat.GLB, null)) shouldBe (20.0 plusOrMinus 1e-9)
            val moved = rendered(RenderFormat.GLB, JointPosition("slide", 250.0))
            carriageX(moved) shouldBe (270.0 plusOrMinus 1e-9)
            moved.position!!.values.getValue("spindle") shouldBe -18000.0
            moved.positionMechanism shouldBe "X axis"
        }

        "the picture at 0 is that without --at, at 250 it differs".config(enabled = available, timeout = limit) {
            fun svg(at: JointPosition?) = rendered(RenderFormat.SVG, at).bytes.toString(Charsets.UTF_8)
            val plain = svg(null)
            svg(JointPosition("slide", 0.0)) shouldBe plain
            svg(JointPosition("slide", 250.0)) shouldNotBe plain
        }

        "interference finds the stop block only at the end of the travel".config(enabled = available, timeout = limit) {
            fun check(vararg at: String): Pair<Int, JsonObject> {
                val result =
                    runner.run(
                        "interference",
                        script.absolutePath,
                        "--format",
                        "json",
                        *at,
                        timeoutSeconds = 170,
                    )
                return result.exitCode to Json.parseToJsonElement(result.stdout).jsonObject
            }

            fun JsonObject.pairs(state: String) =
                this["pairs"]!!.jsonArray.map { it.jsonObject }.filter {
                    it["state"]!!.jsonPrimitive.content == state
                }
            val (zeroCode, zero) = check()
            zeroCode shouldBe 0
            zero.pairs("overlap") shouldBe emptyList()
            zero.pairs("contact").size shouldBe 1
            zero
                .pairs("separate")
                .map { it["distanceMm"]!!.jsonPrimitive.content.toDouble() }
                .any { abs(it - 1.0) < 1e-6 } shouldBe true
            val (endCode, end) = check("--at", "slide=250")
            endCode shouldBe 3
            end
                .pairs("overlap")
                .single()["volumeMm3"]!!
                .jsonPrimitive.content
                .toDouble() shouldBe (1900.0 plusOrMinus 1e-3)
            end["position"]!!.jsonObject["joint"]!!.jsonPrimitive.content shouldBe "slide"
            val (spindleCode, bySpindle) = check("--at", "spindle=-18000")
            spindleCode shouldBe 3
            bySpindle["pairs"] shouldBe end["pairs"]
        }

        "a position outside the range ends without a report".config(enabled = available, timeout = limit) {
            val result =
                runner.run("interference", script.absolutePath, "--at", "slide=251", timeoutSeconds = 170)
            result.exitCode shouldBe 1
            result.stdout shouldBe ""
            result.stderr shouldContain "KSTEP-K-010"
        }

        "STEP bytes are the same with and without the mechanism".config(enabled = available, timeout = limit) {
            val without =
                text.substringBefore("    // --- mechanism ---") + text.substringAfter("// --- end mechanism ---\n")
            without shouldNotContain "mechanism(of"
            val plain = File(workDir, "plain.kstep.kts").apply { writeText(without) }

            fun export(
                source: File,
                out: String,
            ): Pair<ByteArray, String> {
                val target = File(workDir, out)
                val result =
                    runner.run(
                        "export",
                        source.absolutePath,
                        "--out",
                        target.absolutePath,
                        timeoutSeconds = 170,
                    )
                result.exitCode shouldBe 0
                return target.readBytes() to result.stderr
            }
            val (a, noteA) = export(script, "a.step")
            val (b, noteB) = export(plain, "b.step")
            a.toList() shouldBe b.toList()
            noteA shouldContain "declares 1 mechanism(s)"
            noteB shouldNotContain "mechanism"
        }
    })
