package dev.kstep.preview

import dev.kstep.script.ModelValidationOutcome
import dev.kstep.script.UnavailableKind
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

private const val PRELUDE =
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
    """

private const val CYCLE =
    PRELUDE +
        """
        val a = pd("A")
        val b = pd("B")
        stepFile(fileName = "x.step", timestamp = "2026-01-01T00:00:00Z") {
            root(usage("U1", a, b))
            root(usage("U2", b, a))
        }
        """

private const val VALID =
    PRELUDE +
        """
        stepFile(fileName = "x.step", timestamp = "2026-01-01T00:00:00Z") { root(usage("U1", pd("TOP"), pd("LEAF"))) }
        """

private const val DEEP =
    PRELUDE +
        """
        val defs = (0..300).map { pd("D" + it) }
        stepFile(fileName = "x.step") {
            for (i in 0 until 300) root(usage("U" + i, defs[i], defs[i + 1]))
        }
        """

private fun request(
    script: String,
    validate: Boolean,
) = PreviewRequest(PreviewSource.InlineScript(script, "v.kstep.kts"), validateModel = validate)

class PreviewValidateModelTest :
    StringSpec({
        "a usage cycle with validateModel yields ModelValidationFailed with KSTEP-W-002" {
            val outcome =
                PreviewRenderer
                    .render(request(CYCLE, true))
                    .shouldBeInstanceOf<PreviewOutcome.ModelValidationFailed>()
            val checked = outcome.outcome.shouldBeInstanceOf<ModelValidationOutcome.Checked>()
            checked.result.isValid shouldBe false
            checked.result.findings
                .flatMap { f -> f.violations.map { it.code } }
                .toSet() shouldBe setOf("KSTEP-W-002")
        }

        "the same cyclic script without the flag still renders (opt-in)" {
            val outcome = PreviewRenderer.render(request(CYCLE, false)).shouldBeInstanceOf<PreviewOutcome.Rendered>()
            outcome.validation shouldBe null
        }

        "a valid assembly with validateModel renders and carries the validation result" {
            val outcome = PreviewRenderer.render(request(VALID, true)).shouldBeInstanceOf<PreviewOutcome.Rendered>()
            outcome.validation!!.isValid shouldBe true
        }

        "a pathologically deep usage chain fails closed with LIMIT_EXCEEDED" {
            val outcome =
                PreviewRenderer
                    .render(request(DEEP, true))
                    .shouldBeInstanceOf<PreviewOutcome.ModelValidationFailed>()
            outcome.outcome
                .shouldBeInstanceOf<ModelValidationOutcome.Unavailable>()
                .kind shouldBe UnavailableKind.LIMIT_EXCEEDED
        }
    })
