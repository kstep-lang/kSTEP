package dev.kstep.tests

import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptOutcome
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private const val FAMILY = """val family = productConcept("PC-1", "Pumps", "industrial")"""

private fun declared(calls: String) = structureScript("$FAMILY\n$calls")

/** `productConcept` / `configurationItem` and `KSTEP-P-029` (ADR-0238). */
class ProductConfigurationDslTest :
    StringSpec({
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-configuration-dsl").toFile().canonicalFile

        afterSpec { workDir.deleteRecursively() }

        "items are kept in order, designs are copied, root afterwards is allowed".config(timeout = limit) {
            val script =
                declared(
                    """
                    val designs = mutableListOf(plate)
                    configurationItem(family, "CI-2", "B", designs)
                    designs.add(unit)
                    configurationItem(family, "CI-1", "A", listOf(plate, unit), description = "d", purpose = "p")
                    val uSlider = usage("U-SLIDER", unit, slider)
                    configurationItem(family, "CI-3", "C", listOf(slider))
                    root(uSlider)
                    """,
                )
            val model = modelOf(workDir, "ok.kstep.kts", script)
            model.configurations.map { it.id } shouldBe listOf("CI-2", "CI-1", "CI-3")
            model.configurations[0].designs.size shouldBe 1
            model.configurations[1].purpose shouldBe "p"
            model.configurations[0].concept.marketSegment shouldBe "industrial"
        }

        "every unacceptable call is KSTEP-P-029".config(timeout = limit) {
            val item = "configurationItem(family, \"I\", \"N\", listOf(plate))"
            val cases =
                mapOf(
                    "blank id" to "configurationItem(family, \"  \", \"N\", listOf(plate))",
                    "long id" to "configurationItem(family, \"x\".repeat(65), \"N\", listOf(plate))",
                    "long name" to "configurationItem(family, \"I\", \"x\".repeat(257), listOf(plate))",
                    "control name" to "configurationItem(family, \"I\", \"a\\u0007\", listOf(plate))",
                    "empty description" to
                        "configurationItem(family, \"I\", \"N\", listOf(plate), description = \"\")",
                    "format purpose" to
                        "configurationItem(family, \"I\", \"N\", listOf(plate), purpose = \"a\\u202e\")",
                    "no design" to "configurationItem(family, \"I\", \"N\", emptyList())",
                    "design twice" to "configurationItem(family, \"I\", \"N\", listOf(plate, plate))",
                    "item twice" to "$item\n$item",
                    "1001 designs" to
                        "configurationItem(family, \"I\", \"N\", List(1001) { plate })",
                    "unreachable design" to "configurationItem(family, \"I\", \"N\", listOf(part(\"LOOSE\")))",
                    "concept without item" to "",
                    "second concept without item" to "$item\nproductConcept(\"PC-2\", \"N\", \"s\")",
                    "concept twice" to "$item\nproductConcept(\"PC-1\", \"N\", \"s\")",
                    "concept blank segment" to "$item\nproductConcept(\"PC-2\", \"N\", \" \")",
                    "concept long segment" to "$item\nproductConcept(\"PC-2\", \"N\", \"x\".repeat(65))",
                    "concept long id" to "$item\nproductConcept(\"x\".repeat(65), \"N\", \"s\")",
                    "concept surrogate name" to "$item\nproductConcept(\"PC-2\", \"a\\ud800\", \"s\")",
                    "concept of another stepFile" to
                        "var foreign: dev.kstep.shape.ProductConcept? = null\n" +
                        "stepFile(fileName = \"o.step\", timestamp = \"2026-01-01T00:00:00\") {\n" +
                        "    foreign = productConcept(\"PC-9\", \"N\", \"s\")\n" +
                        "    configurationItem(foreign!!, \"Z\", \"N\", listOf(part(\"Q\").also { root(it) }))\n" +
                        "}\n" +
                        "configurationItem(foreign!!, \"I\", \"N\", listOf(plate))",
                )
            for ((name, calls) in cases) {
                withClue(name) {
                    val outcome =
                        evaluateScript(workDir, "${name.replace(' ', '-')}.kstep.kts", declared(calls))
                            .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                    outcome.code shouldBe KStepPartCodes.INVALID_CONFIGURATION
                }
            }
        }

        "a message shows the id, cleaned".config(timeout = limit) {
            val outcome =
                evaluateScript(
                    workDir,
                    "shown.kstep.kts",
                    declared("configurationItem(family, \"Zq-\\u00e4\", \"N\", emptyList())"),
                ).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            outcome.message shouldContain "Zq-?"
        }
    })
