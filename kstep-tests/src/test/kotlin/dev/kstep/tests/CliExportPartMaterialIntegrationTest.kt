package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.time.Duration.Companion.seconds

private fun partScript(material: Boolean): String {
    val line = if (material) """material("Steel S235", 7850.0)""" else ""
    return """
        stepFile(fileName = "p.step") {
            part("PLT-001", "plate") {
                $line
                result(OcctKernel.makeBox(100.0, 50.0, 10.0))
            }
        }
        """.trimIndent()
}

/** Material and mass in the output of `kstep export` (ADR-0194), with a real child process. */
class CliExportPartMaterialIntegrationTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 240.seconds
        val workDir = File("build/cli-part-material-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)

        fun export(
            material: Boolean,
            vararg options: String,
        ): CliInvocationResult {
            val name = if (material) "with" else "without"
            File(workDir, "$name.kstep.kts").writeText(partScript(material))
            val result = runner.run("export", "$name.kstep.kts", *options)
            result.exitCode shouldBe 0
            return result
        }

        "export prints the material and the mass".config(enabled = available, timeout = limit) {
            export(material = true).stdout shouldContain
                "Part PLT-001: material 'Steel S235' (7850 kg/m3), mass 0.3925 kg"

            val json = Json.parseToJsonElement(export(true, "--output", "json").stdout.trim()).jsonObject
            json["partsOmitted"]!!.jsonPrimitive.int shouldBe 0
            val part = json["parts"]!!.jsonArray.single().jsonObject
            part["id"]!!.jsonPrimitive.content shouldBe "PLT-001"
            part["massKg"]!!.jsonPrimitive.double shouldBe (0.3925 plusOrMinus 1e-9)
            part["material"]!!.jsonObject["inStep"]!!.jsonPrimitive.content shouldBe "false"
        }

        "export without a material is unchanged".config(enabled = available, timeout = limit) {
            export(material = false).stdout shouldNotContain "Part "
            val json = Json.parseToJsonElement(export(false, "--output", "json").stdout.trim()).jsonObject
            json.containsKey("parts") shouldBe false
            json.containsKey("partsOmitted") shouldBe false
        }
    })
