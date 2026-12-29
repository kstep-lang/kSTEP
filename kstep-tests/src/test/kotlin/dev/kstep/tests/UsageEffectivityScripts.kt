package dev.kstep.tests

import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import java.io.File

// The assembly TOP > UNIT > {PLATE, SLIDER} shared by the effectivity tests (ADR-0237).

internal const val EFFECTIVITY_HEADER =
    """
    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    fun part(id: String): ProductDefinition {
        val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val f = productDefinitionFormation(id + "-F") { ofProduct = p }.getOrThrow()
        return productDefinition(id + "-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
    val top = part("TOP")
    val unit = part("UNIT")
    val plate = part("PLATE")
    val slider = part("SLIDER")
    fun usage(id: String, parent: ProductDefinition, child: ProductDefinition) =
        nextAssemblyUsageOccurrence(id) { name = id; relatingProductDefinition = parent; relatedProductDefinition = child }.getOrThrow()
    """

/** [calls] run behind the usages `uUnit`, `uPlate` and `uSlider` are registered. */
internal fun effectivityScript(
    calls: String,
    extras: String = "",
): String =
    EFFECTIVITY_HEADER.trimIndent() + "\n" +
        """
        stepFile(fileName = "e.step", timestamp = "2026-01-01T00:00:00") {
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

internal fun evaluateScript(
    directory: File,
    name: String,
    text: String,
): KStepScriptOutcome = KStepScriptHost.eval(File(directory, name).apply { writeText(text) })

internal fun modelOf(
    directory: File,
    name: String,
    text: String,
): KStepModel {
    val outcome = evaluateScript(directory, name, text)
    check(outcome is KStepScriptOutcome.Success) { "script failed: $outcome" }
    return outcome.model
}
