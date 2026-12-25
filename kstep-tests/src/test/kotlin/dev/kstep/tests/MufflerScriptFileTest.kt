package dev.kstep.tests

import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0177 (wave 7i): text-level checks of the muffler showcase scripts; needs no OCCT. This is only a text check, not a
 * parse or compile: building the scripts is covered by `OcctMufflerShowcaseTest`.
 */
class MufflerScriptFileTest :
    StringSpec({
        fun load(name: String): String =
            requireNotNull(MufflerScriptFileTest::class.java.getResourceAsStream("/examples/$name")) { "missing $name" }
                .use { String(it.readBytes(), Charsets.UTF_8).replace("\r\n", "\n") }

        val full = load("muffler.kstep.kts")
        val cutaway = load("muffler-cutaway.kstep.kts")

        "both scripts exist, are not empty and use named dimensions" {
            for (script in listOf(full, cutaway)) {
                script.isNotBlank() shouldBe true
                for (name in listOf(
                    "bodyLength",
                    "bodyRadius",
                    "wallThickness",
                    "tubeRadius",
                    "baffleCount",
                    "holesPerRow",
                )) {
                    script shouldContain "val $name"
                }
                script shouldContain "revolveProfile"
                script shouldContain "torus("
            }
        }

        "the full script declares a sheet, a title block, the isometric view and sections A and B" {
            full shouldContain "section(\"A\""
            full shouldContain "section(\"B\""
            full shouldContain "isometric()"
            full shouldContain "sheet("
            full shouldContain "titleBlock"
            full shouldContain "creator = \"Irakli Betchvaia\""
            full shouldContain "revision = \"A\""
            full shouldContain "date = today()"
        }

        "the cutaway script cuts the muffler and has no drawing block" {
            cutaway shouldContain "OcctKernel.cut(muffler"
            cutaway.contains("drawing {") shouldBe false
        }

        "both scripts share the same geometry block" {
            fun shared(script: String): String =
                script.substring(
                    script.indexOf("// ---- Parameters"),
                    script.indexOf("// ---- End of the shared geometry ----"),
                )
            shared(full) shouldBe shared(cutaway)
        }

        "both scripts use a part block instead of a hand-made product chain" {
            for (script in listOf(full, cutaway)) {
                script shouldContain "part(\"MUF-001\", \"Muffler (showcase)\")"
                for (raw in listOf("applicationContext", "productDefinition(", "root(", "shape(")) {
                    script.contains(raw) shouldBe false
                }
            }
        }

        "an override outside its range is refused before any geometry is built".config(timeout = 60.seconds) {
            val outcome =
                KStepScriptHost.eval(full, "muffler.kstep.kts", mapOf("MUF-001.bodyLength" to 5.0))
            val error = outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            error.code shouldBe KStepPartCodes.PARAMETER_RANGE
            error.parameter shouldBe "MUF-001.bodyLength"
        }
    })
