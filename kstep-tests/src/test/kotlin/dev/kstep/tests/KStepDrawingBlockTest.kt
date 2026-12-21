package dev.kstep.tests

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.script.DrawingSpec
import dev.kstep.script.stepFile
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The `drawing { }` block of the script DSL (ADR-0166): a pure declaration with strict validation. */
class KStepDrawingBlockTest :
    StringSpec({
        fun declared(block: dev.kstep.script.DrawingBlockBuilder.() -> Unit = {}) =
            stepFile(fileName = "x.step") { drawing(block = block) }

        fun definition(): ProductDefinition {
            val app = applicationContext { application = "configuration control" }.getOrThrow()
            val prodCtx =
                productContext {
                    name = "engineering"
                    frameOfReference = app
                    disciplineType = "mechanical"
                }.getOrThrow()
            val defCtx =
                productDefinitionContext {
                    name = "engineering"
                    frameOfReference = app
                    lifeCycleStage = "design"
                }.getOrThrow()
            val part =
                product("P-1") {
                    name = "P"
                    frameOfReference = setOf(prodCtx)
                }.getOrThrow()
            val formation = productDefinitionFormation("P-1-F") { ofProduct = part }.getOrThrow()
            return productDefinition("P-1-D") {
                this.formation = formation
                frameOfReference = defCtx
            }.getOrThrow()
        }

        "a model without the block has no drawing" {
            stepFile(fileName = "x.step") {}.drawing shouldBe null
        }

        "an empty block takes first angle and front/top/side" {
            declared() shouldBe declared()
            val spec = declared().drawing!!
            spec.projection shouldBe ProjectionMethod.FIRST_ANGLE
            spec.views shouldBe DrawingSpec.DEFAULT_VIEWS
            spec.part shouldBe null
        }

        "projection and views are taken over in order" {
            val spec =
                declared {
                    projection = ProjectionMethod.THIRD_ANGLE
                    views(DrawingView.TOP, DrawingView.FRONT)
                }.drawing!!
            spec.projection shouldBe ProjectionMethod.THIRD_ANGLE
            spec.views shouldBe listOf(DrawingView.TOP, DrawingView.FRONT)
        }

        "isometric() adds the view to the declared or the default views, once" {
            declared { isometric() }.drawing!!.views shouldBe DrawingSpec.DEFAULT_VIEWS + DrawingView.ISOMETRIC
            declared {
                views(DrawingView.FRONT)
                isometric()
            }.drawing!!.views shouldBe listOf(DrawingView.FRONT, DrawingView.ISOMETRIC)
            declared {
                views(DrawingView.ISOMETRIC)
                isometric()
            }.drawing!!.views shouldBe listOf(DrawingView.ISOMETRIC)
        }

        "empty, duplicate, repeated and oversized view lists are rejected" {
            shouldThrow<IllegalArgumentException> { declared { views() } }
            shouldThrow<IllegalArgumentException> { declared { views(DrawingView.FRONT, DrawingView.FRONT) } }
            shouldThrow<IllegalArgumentException> {
                declared {
                    views(DrawingView.FRONT)
                    views(DrawingView.TOP)
                }
            }
        }

        "a second drawing block is rejected" {
            shouldThrow<IllegalArgumentException> {
                stepFile(fileName = "x.step") {
                    drawing {}
                    drawing {}
                }
            }
        }

        "drawing(of = ...) needs a registered shape for that part" {
            val def = definition()
            shouldThrow<IllegalArgumentException> { stepFile(fileName = "x.step") { drawing(of = def) } }
        }
    })
