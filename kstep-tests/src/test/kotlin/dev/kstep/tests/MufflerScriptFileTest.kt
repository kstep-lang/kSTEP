package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * ADR-0177 (wave 7i): text-level checks of the muffler showcase scripts; needs no OCCT. This is only a text check, not a
 * parse or compile: building the scripts is covered by `OcctMufflerShowcaseTest`.
 */
class MufflerScriptFileTest :
    StringSpec({
        fun load(name: String): String =
            requireNotNull(MufflerScriptFileTest::class.java.getResourceAsStream("/examples/$name")) { "missing $name" }
                .use { String(it.readBytes(), Charsets.UTF_8) }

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
            val a = full.substring(full.indexOf("// ---- Parameters"), full.indexOf("stepFile("))
            val b = cutaway.substring(cutaway.indexOf("// ---- Parameters"), cutaway.indexOf("val quarter"))
            a.trim() shouldBe b.trim()
        }
    })
