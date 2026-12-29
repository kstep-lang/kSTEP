package dev.kstep.preview.drawing

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.script.DeclaredRevision
import dev.kstep.script.KStepModel
import dev.kstep.script.RevisionInfo
import dev.kstep.script.stepFile
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private val application = applicationContext { application = "configuration control" }.getOrThrow()

private fun definition(revision: String): ProductDefinition {
    val productCtx =
        productContext {
            name = "engineering"
            frameOfReference = application
            disciplineType = "mechanical"
        }.getOrThrow()
    val definitionCtx =
        productDefinitionContext {
            name = "engineering"
            frameOfReference = application
            lifeCycleStage = "design"
        }.getOrThrow()
    val part =
        product("A") {
            name = "a"
            frameOfReference = setOf(productCtx)
        }.getOrThrow()
    val formation = productDefinitionFormation(revision) { ofProduct = part }.getOrThrow()
    return productDefinition("A-D") {
        this.formation = formation
        frameOfReference = definitionCtx
    }.getOrThrow()
}

private fun declared(definition: ProductDefinition): KStepModel =
    stepFile(fileName = "x.step") {
        root(definition)
        revision(definition)
    }

/** ADR-0234: the default of the REV. cell. No geometry. */
class TitleBlockRevisionTest :
    StringSpec({
        val empty = TitleBlock(title = "t")

        "the declared revision of the subject fills an empty cell" {
            val of = definition("B")
            withModelRevision(declared(of), empty, of, DrawingFormat.SVG) shouldBe
                (empty.copy(revision = "B") to null)
        }

        "a given revision wins, and without block or revisions nothing happens" {
            val of = definition("B")
            val model = declared(of)
            val own = TitleBlock(revision = "Z")
            withModelRevision(model, own, of, DrawingFormat.SVG) shouldBe (own to null)
            withModelRevision(model, null, of, DrawingFormat.SVG) shouldBe (null to null)
            withModelRevision(stepFile(fileName = "x.step") { root(of) }, empty, null, DrawingFormat.SVG) shouldBe
                (empty to null)
        }

        "no subject is reported, a subject without a revision is not" {
            val of = definition("B")
            val model = declared(of)
            val (block, warning) = withModelRevision(model, empty, null, DrawingFormat.SVG)
            block shouldBe empty
            warning!! shouldContain "no single subject for REV."
            withModelRevision(model, empty, definition("C"), DrawingFormat.SVG) shouldBe (empty to null)
        }

        "a revision that cannot be shown exactly is left out, without naming it" {
            val cases =
                listOf(
                    "too-long-revision-id-of-many-characters" to DrawingFormat.SVG,
                    "a  b" to DrawingFormat.SVG,
                    "\u0416" to DrawingFormat.PDF,
                    "\u00DC" to DrawingFormat.DXF,
                    "A%%1" to DrawingFormat.DXF,
                    "\uE000" to DrawingFormat.PNG,
                )
            for ((id, format) in cases) {
                withClue("$id $format") {
                    val of = definition(id)
                    val (block, warning) = withModelRevision(declared(of), empty, of, format)
                    block shouldBe empty
                    warning!! shouldContain "cannot be shown exactly in REV."
                    (id in warning) shouldBe false
                }
            }
        }

        "a withheld number is never shown" {
            val of = definition("R 1")
            val model =
                declared(of).copy(
                    revisions = listOf(DeclaredRevision(of, RevisionInfo("R (withheld)"), fromPart = false)),
                )
            val (block, warning) = withModelRevision(model, empty, of, DrawingFormat.SVG)
            block shouldBe empty
            warning!! shouldContain "cannot be shown exactly"
        }
    })
