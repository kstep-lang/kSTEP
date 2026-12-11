package dev.kstep.preview

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0144: a script that places and colours a sketch product still renders its solids; sketches are not drawn and their
 * placements are not an error in the preview. The class name carries `Occt` so the CI skip gate covers it.
 */
class PreviewPlacedSketchOcctTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        val script =
            """
            val appCtx = applicationContext { application = "config control" }.getOrThrow()
            val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
            val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
            fun pd(id: String): ProductDefinition {
                val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
                val f = productDefinitionFormation("${'$'}id-F") { ofProduct = p }.getOrThrow()
                return productDefinition("${'$'}id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
            }
            fun usage(id: String, parent: ProductDefinition, child: ProductDefinition) =
                nextAssemblyUsageOccurrence(id) { name = id; relatingProductDefinition = parent; relatedProductDefinition = child }.getOrThrow()
            val asm = pd("ASM"); val box = pd("BOX"); val sk = pd("SK")
            val ub = usage("UB", asm, box); val us = usage("US", asm, sk)
            stepFile(fileName = "mixed.step") {
                roots(ub, us)
                shape(box, OcctKernel.makeBox(10.0, 20.0, 30.0))
                sketchShape(SketchAssignment(sk, listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(5.0, 5.0)))))
                place(ub, translation = vec(10.0, 0.0, 0.0))
                place(us, translation = vec(0.0, 10.0, 0.0))
                styleInstance(us, StepColour.rgb(1.0, 0.0, 0.0))
            }
            """.trimIndent()

        "a placed and coloured sketch usage does not stop the preview of the solids".config(
            enabled = available,
            timeout = 120.seconds,
        ) {
            val request =
                PreviewRequest(PreviewSource.InlineScript(script, "placed-sketch.kstep.kts"), format = RenderFormat.SVG)
            val outcome = PreviewRenderer.render(request).shouldBeInstanceOf<PreviewOutcome.Rendered>()
            (outcome.bytes.isNotEmpty()) shouldBe true
        }
    })
