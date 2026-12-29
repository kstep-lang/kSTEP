package dev.kstep.tests

// The assembly TOP > UNIT > {PLATE, SLIDER} of [EFFECTIVITY_HEADER], shared by the configuration tests (ADR-0238).

/** [calls] run behind the usages are registered and the concept `family` is declared. */
internal fun configurationScript(
    calls: String,
    extras: String = "",
    concept: String = """val family = productConcept("PC-1", "Pumps", "industrial")""",
): String =
    EFFECTIVITY_HEADER.trimIndent() + "\n" +
        """
        stepFile(fileName = "c.step", timestamp = "2026-01-01T00:00:00") {
            val uUnit = usage("U-UNIT", top, unit)
            val uPlate = usage("U-PLATE", unit, plate)
            val uSlider = usage("U-SLIDER", unit, slider)
            roots(uUnit, uPlate, uSlider)
            shape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))
            shape(slider, OcctKernel.makeBox(10.0, 10.0, 10.0))
            $concept
            $extras
            $calls
        }
        """.trimIndent()

/** The same without shapes, so that no OCCT call is needed. */
internal fun structureScript(calls: String): String =
    EFFECTIVITY_HEADER.trimIndent() + "\n" +
        """
        stepFile(fileName = "c.step", timestamp = "2026-01-01T00:00:00") {
            val uPlate = usage("U-PLATE", unit, plate)
            root(uPlate)
            $calls
        }
        """.trimIndent()
