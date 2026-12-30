package dev.kstep.tests

import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.shape.EffectivityRange
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

// structure only, so these run without OCCT
private fun structure(calls: String) =
    EFFECTIVITY_HEADER.trimIndent() + "\n" +
        """
        stepFile(fileName = "e.step", timestamp = "2026-01-01T00:00:00") {
            val uPlate = usage("U-PLATE", unit, plate)
            $calls
        }
        """.trimIndent()

/** `effectivity(usage, id)` and its `KSTEP-P-028` (ADR-0237). */
class UsageEffectivityDslTest :
    StringSpec({
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-effectivity-dsl").toFile().canonicalFile

        afterSpec { workDir.deleteRecursively() }

        fun code(
            name: String,
            calls: String,
        ): String? =
            evaluateScript(workDir, "$name.kstep.kts", structure(calls))
                .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                .code

        "ids are kept in the order of the calls, per usage".config(timeout = limit) {
            val model =
                modelOf(
                    workDir,
                    "ok.kstep.kts",
                    structure(
                        """
                        root(uPlate)
                        effectivity(uPlate, "E-2")
                        effectivity(uPlate, "E-1")
                        val other = usage("U-SLIDER", unit, slider)
                        root(other)
                        effectivity(other, "E-2")
                        """,
                    ),
                )
            model.usageEffectivities.map { it.usage.id to it.id } shouldBe
                listOf("U-PLATE" to "E-2", "U-PLATE" to "E-1", "U-SLIDER" to "E-2")
        }

        "root after the call is allowed".config(timeout = limit) {
            val model = modelOf(workDir, "late.kstep.kts", structure("effectivity(uPlate, \"E\")\nroot(uPlate)"))
            model.usageEffectivities.single().id shouldBe "E"
        }

        "every unacceptable call is KSTEP-P-028".config(timeout = limit) {
            val many = (1..65).joinToString("\n") { "effectivity(uPlate, \"E$it\")" }
            val cases =
                mapOf(
                    "blank" to "root(uPlate)\neffectivity(uPlate, \"  \")",
                    "empty" to "root(uPlate)\neffectivity(uPlate, \"\")",
                    "long" to "root(uPlate)\neffectivity(uPlate, \"x\".repeat(65))",
                    "control" to "root(uPlate)\neffectivity(uPlate, \"a\\u0007\")",
                    "format" to "root(uPlate)\neffectivity(uPlate, \"a\\u202e\")",
                    "separator" to "root(uPlate)\neffectivity(uPlate, \"a\\u2028\")",
                    "surrogate" to "root(uPlate)\neffectivity(uPlate, \"a\\ud800\")",
                    "twice" to "root(uPlate)\neffectivity(uPlate, \"E\")\neffectivity(uPlate, \"E\")",
                    "65" to "root(uPlate)\n$many",
                    "not a root" to "effectivity(uPlate, \"E\")",
                )
            for ((name, calls) in cases) {
                withClue(name) { code(name.replace(' ', '-'), calls) shouldBe KStepPartCodes.INVALID_EFFECTIVITY }
            }
        }

        "64 ids and 64 characters are accepted".config(timeout = limit) {
            val many = (1..63).joinToString("\n") { "effectivity(uPlate, \"E$it\")" }
            val model =
                modelOf(
                    workDir,
                    "edge.kstep.kts",
                    structure("root(uPlate)\n$many\neffectivity(uPlate, \"x\".repeat(64))"),
                )
            model.usageEffectivities.size shouldBe 64
        }

        "the total limit holds".config(timeout = limit) {
            code(
                "total",
                """
                repeat(470) { n ->
                    val u = usage("U" + n, unit, plate)
                    root(u)
                    repeat(64) { effectivity(u, "E" + it) }
                }
                """,
            ) shouldBe KStepPartCodes.INVALID_EFFECTIVITY
        }

        "a ValidationResult works like place: valid is taken, invalid gives its violations".config(timeout = limit) {
            val valid =
                modelOf(
                    workDir,
                    "valid.kstep.kts",
                    structure(
                        """
                        val r = nextAssemblyUsageOccurrence("U-R") {
                            name = "r"; relatingProductDefinition = unit; relatedProductDefinition = slider }
                        root(r.getOrThrow())
                        effectivity(r, "E")
                        """,
                    ),
                )
            valid.usageEffectivities.single().id shouldBe "E"
            val invalid =
                evaluateScript(
                    workDir,
                    "invalid.kstep.kts",
                    structure("effectivity(nextAssemblyUsageOccurrence(\"U-R\") { name = \"r\" }, \"E\")"),
                )
            invalid.shouldBeInstanceOf<KStepScriptOutcome.ValidationErrors>()
        }

        "each kind of range is taken as stated".config(timeout = limit) {
            val model =
                modelOf(
                    workDir,
                    "ranges.kstep.kts",
                    structure(
                        """
                        root(uPlate)
                        datedEffectivity(uPlate, "D", from = "1582-01-01", until = "9999-12-31")
                        datedEffectivity(uPlate, "S", from = "2024-02-29", until = "2024-02-29")
                        datedEffectivity(uPlate, "U", until = "2026-01-01")
                        serialEffectivity(uPlate, "N", "099", "100")
                        serialEffectivity(uPlate, "M", "9", "10")
                        serialEffectivity(uPlate, "A", "B", "A")
                        serialEffectivity(uPlate, "O", "7")
                        lotEffectivity(uPlate, "L", "L-7", 1_000_000_000)
                        """,
                    ),
                )
            val ranges = model.usageEffectivities.associate { it.id to it.range }
            ranges["D"] shouldBe EffectivityRange.Dates(LocalDate.of(1582, 1, 1), LocalDate.of(9999, 12, 31))
            ranges["U"] shouldBe EffectivityRange.Dates(null, LocalDate.of(2026, 1, 1))
            ranges["N"] shouldBe EffectivityRange.SerialNumbers("099", "100")
            ranges["O"] shouldBe EffectivityRange.SerialNumbers("7", null)
            ranges["L"] shouldBe EffectivityRange.Lot("L-7", 1_000_000_000)
        }

        "every unacceptable range is KSTEP-P-028".config(timeout = limit) {
            val cases =
                mapOf(
                    "no date" to "datedEffectivity(uPlate, \"E\")",
                    "1581" to "datedEffectivity(uPlate, \"E\", from = \"1581-12-31\")",
                    "no such day" to "datedEffectivity(uPlate, \"E\", until = \"2025-02-29\")",
                    "not a date" to "datedEffectivity(uPlate, \"E\", until = \"today\")",
                    "from after until" to
                        "datedEffectivity(uPlate, \"E\", from = \"2026-01-02\", until = \"2026-01-01\")",
                    "dated blank id" to "datedEffectivity(uPlate, \" \", from = \"2026-01-01\")",
                    "serial blank" to "serialEffectivity(uPlate, \"E\", \"\")",
                    "serial long end" to "serialEffectivity(uPlate, \"E\", \"1\", \"x\".repeat(65))",
                    "serial control" to "serialEffectivity(uPlate, \"E\", \"a\\u0007\")",
                    "serial descending" to "serialEffectivity(uPlate, \"E\", \"10\", \"9\")",
                    "lot blank" to "lotEffectivity(uPlate, \"E\", \"\", 1)",
                    "lot size 0" to "lotEffectivity(uPlate, \"E\", \"L\", 0)",
                    "lot size large" to "lotEffectivity(uPlate, \"E\", \"L\", 1_000_000_001)",
                    "id twice across kinds" to
                        "effectivity(uPlate, \"E\")\nlotEffectivity(uPlate, \"E\", \"L\", 1)",
                )
            for ((name, calls) in cases) {
                withClue(name) {
                    code(name.replace(' ', '-'), "root(uPlate)\n$calls") shouldBe KStepPartCodes.INVALID_EFFECTIVITY
                }
            }
            code("unrooted", "lotEffectivity(uPlate, \"E\", \"L\", 1)") shouldBe KStepPartCodes.INVALID_EFFECTIVITY
        }

        "64 per usage count all kinds together".config(timeout = limit) {
            val names = (1..62).joinToString("\n") { "effectivity(uPlate, \"E$it\")" }
            code(
                "mixed",
                "root(uPlate)\n$names\nlotEffectivity(uPlate, \"a\", \"L\", 1)\n" +
                    "serialEffectivity(uPlate, \"b\", \"1\")\ndatedEffectivity(uPlate, \"c\", \"2026-01-01\")",
            ) shouldBe KStepPartCodes.INVALID_EFFECTIVITY
        }

        "the range forms take a ValidationResult too".config(timeout = limit) {
            val valid =
                modelOf(
                    workDir,
                    "valid-ranges.kstep.kts",
                    structure(
                        """
                        val r = nextAssemblyUsageOccurrence("U-R") {
                            name = "r"; relatingProductDefinition = unit; relatedProductDefinition = slider }
                        root(r.getOrThrow())
                        datedEffectivity(r, "D", from = "2026-01-01")
                        serialEffectivity(r, "S", "1")
                        lotEffectivity(r, "L", "x", 2)
                        """,
                    ),
                )
            valid.usageEffectivities.map { it.id } shouldBe listOf("D", "S", "L")
            val bad = "nextAssemblyUsageOccurrence(\"U-R\") { name = \"r\" }"
            for (call in listOf(
                "datedEffectivity($bad, \"E\", \"2026-01-01\")",
                "serialEffectivity($bad, \"E\", \"1\")",
                "lotEffectivity($bad, \"E\", \"L\", 1)",
            )) {
                evaluateScript(workDir, "invalid-range.kstep.kts", structure(call))
                    .shouldBeInstanceOf<KStepScriptOutcome.ValidationErrors>()
            }
        }

        "the message never prints an unprintable id".config(timeout = limit) {
            val outcome =
                evaluateScript(
                    workDir,
                    "message.kstep.kts",
                    structure("root(uPlate)\neffectivity(uPlate, \"a\\u202eb\")"),
                ).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            outcome.message shouldContain "a?b"
        }
    })
