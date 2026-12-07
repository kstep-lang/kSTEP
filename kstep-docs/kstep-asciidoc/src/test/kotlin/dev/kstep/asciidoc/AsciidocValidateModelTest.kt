package dev.kstep.asciidoc

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files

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
    stepFile(fileName = "x.step", timestamp = "2026-01-01T00:00:00Z") {
        root(usage("U1", a, b))
        root(usage("U2", b, a))
    }
    """

private const val VALID_SCRIPT =
    """
    val appCtx = applicationContext { application = "config control" }.getOrThrow()
    val prodCtx = productContext { name = "e"; frameOfReference = appCtx; disciplineType = "m" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "e"; frameOfReference = appCtx; lifeCycleStage = "d" }.getOrThrow()
    val prod = product("p") { name = "p"; frameOfReference = setOf(prodCtx) }.getOrThrow()
    val pForm = productDefinitionFormation("p-F") { ofProduct = prod }.getOrThrow()
    val definition = productDefinition("p-D") { formation = pForm; frameOfReference = defCtx }.getOrThrow()
    stepFile(fileName = "x.step", timestamp = "2026-01-01T00:00:00Z") { root(definition) }
    """

class AsciidocValidateModelTest :
    StringSpec({
        val tmp = Files.createTempDirectory("kstep-asciidoc-validate-test")

        fun doc(text: String) = AsciidocDocument(text, tmp, tmp, "doc")

        val cycleText = "intro\n\n```kstep\n${CYCLE_SCRIPT.trimIndent()}\n```\n"

        "validateModel with a cyclic block fails with the block line and the KSTEP code" {
            val result =
                AsciidocRewriter(AsciidocOptions(validateModel = true))
                    .process(doc(cycleText))
                    .shouldBeInstanceOf<RewriteResult.Failed>()
            result.line shouldBe 3
            result.message shouldContain "Model validation failed"
            result.message shouldContain "KSTEP-W-002"
        }

        "validateModel fails closed even with OnErrorPolicy.CARD" {
            val result =
                AsciidocRewriter(AsciidocOptions(onError = OnErrorPolicy.CARD, validateModel = true))
                    .process(doc(cycleText))
                    .shouldBeInstanceOf<RewriteResult.Failed>()
            result.message shouldContain "KSTEP-W-002"
        }

        "by default a cyclic block still renders" {
            val result = AsciidocRewriter(AsciidocOptions()).process(doc(cycleText))
            result.shouldBeInstanceOf<RewriteResult.Rendered>()
        }

        "validateModel with a valid block renders" {
            val text = "```kstep\n${VALID_SCRIPT.trimIndent()}\n```\n"
            val result =
                AsciidocRewriter(AsciidocOptions(validateModel = true))
                    .process(doc(text))
                    .shouldBeInstanceOf<RewriteResult.Rendered>()
            result.text shouldNotContain "Model validation"
            result.images.size shouldBe 1
        }
    })
