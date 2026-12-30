package dev.kstep.tests

// The assembly TOP > UNIT > {PLATE, SLIDER} of [EFFECTIVITY_HEADER], shared by the change tests (ADR-0239).

/** [calls] run behind the usages are registered. */
internal fun changeScript(
    calls: String,
    extras: String = "",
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
            $extras
            $calls
        }
        """.trimIndent()
