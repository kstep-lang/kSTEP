package dev.kstep.cli

import dev.kstep.preview.RenderFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private const val CYCLE_SCRIPT =
    """
    val appCtx = applicationContext { application = "config control" }.getOrThrow()
    val prodCtx = productContext { name = "e"; frameOfReference = appCtx; disciplineType = "m" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "e"; frameOfReference = appCtx; lifeCycleStage = "d" }.getOrThrow()
    fun pd(id: String): dev.kstep.generated.ap242v1.ProductDefinition {
        val prod = product("prod-" + id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val formation = productDefinitionFormation(id + "-F") { ofProduct = prod }.getOrThrow()
        return productDefinition(id) { this.formation = formation; frameOfReference = defCtx }.getOrThrow()
    }
    fun usage(id: String, relating: dev.kstep.generated.ap242v1.ProductDefinitionOrReference, related: dev.kstep.generated.ap242v1.ProductDefinitionOrReference) =
        nextAssemblyUsageOccurrence(id) {
            name = "usage " + id
            relatingProductDefinition = relating
            relatedProductDefinition = related
        }.getOrThrow()
    val a = pd("A")
    val b = pd("B")
    stepFile(fileName = "x.step") {
        root(usage("U1", a, b))
        root(usage("U2", b, a))
    }
    """

/** A failed `--validate` ends the request through [RenderExit], so a warm worker survives it. */
class RenderValidateExitTest :
    StringSpec({
        "a failed validation under RenderExit.capture returns exit code 1 and writes no file".config(
            timeout = 120.seconds,
        ) {
            val dir = Files.createTempDirectory("render-validate-exit")
            val script = dir.resolve("cycle.kstep.kts")
            Files.writeString(script, CYCLE_SCRIPT.trimIndent())
            val out = dir.resolve("cycle.svg")
            val command =
                CliCommand.Render(
                    scriptPath = script.toString(),
                    format = RenderFormat.AUTO,
                    outPath = out.toString(),
                    width = 1024,
                    height = 768,
                    withStep = false,
                    requireGeometry = false,
                    jsonOutput = true,
                    validate = true,
                )
            val code = RenderExit.capture { runRender(command) }
            code shouldBe 1
            Files.exists(out) shouldBe false
        }
    })
