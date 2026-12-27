package dev.kstep.tests

import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

private val HEADER =
    """
    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    fun part(id: String): ProductDefinition {
        val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val f = productDefinitionFormation(id + "-F") { ofProduct = p }.getOrThrow()
        return productDefinition(id + "-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
    val asm = part("ASM")
    val bed = part("BED")
    val car = part("CAR")
    fun usage(id: String, child: ProductDefinition) =
        nextAssemblyUsageOccurrence(id) { name = id; relatingProductDefinition = asm; relatedProductDefinition = child }.getOrThrow()
    val uBed = usage("U-BED", bed)
    val uCar = usage("U-CAR", car)
    """.trimIndent()

private val MECHANISM =
    """
    mechanism(of = asm, name = "X axis") {
        val g = ground(uBed)
        val c = link("carriage", uCar)
        drive(prismatic("slide", g, c, at = Vec3.ZERO, axis = Vec3.X, rangeMm = 0.0..250.0))
    }
    """.trimIndent()

private fun script(body: String) =
    "import dev.kstep.shape.Vec3\n$HEADER\nstepFile(fileName = \"m.step\", timestamp = \"2026-01-01T00:00:00\") {\n$body\n}\n"

/** The `mechanism { }` block in scripts (ADR-0218), without OCCT. */
class KStepModelMechanismTest :
    StringSpec({
        fun model(body: String): KStepModel =
            KStepScriptHost.eval(script(body), "m.kstep.kts").shouldBeInstanceOf<KStepScriptOutcome.Success>().model

        fun failure(body: String): KStepScriptOutcome.RuntimeError =
            KStepScriptHost.eval(script(body), "m.kstep.kts").shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()

        "a mechanism is collected, root may follow and a script without one has none".config(timeout = 180.seconds) {
            val declared = model("$MECHANISM\nroots(uBed, uCar)")
            declared.mechanisms.single().name shouldBe "X axis"
            declared.mechanisms
                .single()
                .joints
                .single()
                .id shouldBe "slide"
            model("roots(uBed, uCar)").mechanisms shouldBe emptyList()
        }

        "the code of a refused declaration reaches the runtime error".config(timeout = 180.seconds) {
            // uCar is not a root.
            failure("$MECHANISM\nroot(uBed)").code shouldBe "KSTEP-K-003"
            failure("mechanism(of = asm, name = \"m\") { link(\"a\", uBed) }\nroots(uBed, uCar)").code shouldBe
                "KSTEP-K-004"
        }

        "an invalid entity still shows its violation instead of a component error".config(timeout = 180.seconds) {
            val outcome =
                KStepScriptHost.eval(
                    script("root(product(\"\") { name = \"x\" })\n$MECHANISM\nroot(uBed)"),
                    "m.kstep.kts",
                )
            outcome.shouldBeInstanceOf<KStepScriptOutcome.ValidationErrors>()
        }

        "the builder is closed after its block".config(timeout = 180.seconds) {
            val error =
                failure(
                    "var kept: (() -> Unit)? = null\n" +
                        "mechanism(of = asm, name = \"m\") { ground(uBed, uCar); kept = { ground(uBed) } }\n" +
                        "kept!!()\nroots(uBed, uCar)",
                )
            error.message shouldContain "closed"
        }
    })
