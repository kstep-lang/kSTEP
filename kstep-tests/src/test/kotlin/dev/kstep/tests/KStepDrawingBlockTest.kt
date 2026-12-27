package dev.kstep.tests

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.geometry.drawing.SheetOrientation
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.geometry.drawing.TitleBlock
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

        "sheet and scale land in the spec; defaults stay null (ADR-0170)" {
            val spec =
                declared {
                    sheet(SheetSize.A3)
                    scale("1:2")
                }.drawing!!
            spec.sheet shouldBe DrawingSheet(SheetSize.A3, SheetOrientation.LANDSCAPE)
            spec.scale shouldBe ScaleChoice.parse("1:2")
            val auto =
                declared {
                    sheet(SheetSize.A4, SheetOrientation.PORTRAIT)
                    autoScale()
                }.drawing!!
            auto.sheet shouldBe DrawingSheet(SheetSize.A4, SheetOrientation.PORTRAIT)
            auto.scale shouldBe ScaleChoice.Auto
            val plain = declared().drawing!!
            plain.sheet shouldBe null
            plain.scale shouldBe null
        }

        "a second sheet, two scales and a bad ratio are rejected" {
            shouldThrow<IllegalArgumentException> {
                declared {
                    sheet(SheetSize.A4)
                    sheet(SheetSize.A3)
                }
            }
            shouldThrow<IllegalArgumentException> {
                declared {
                    scale("1:2")
                    autoScale()
                }
            }
            shouldThrow<IllegalArgumentException> {
                declared {
                    scale("1:2")
                    scale("1:5")
                }
            }
            shouldThrow<IllegalArgumentException> { declared { scale("1:3") } }
            shouldThrow<IllegalArgumentException> { declared { scale("auto") } }
        }

        "titleBlock { } lands in the spec, an empty block enables the automatic fields (ADR-0171)" {
            val spec =
                declared {
                    sheet(SheetSize.A3)
                    titleBlock {
                        title = "Bracket"
                        drawingNumber = "B-100"
                        date = "2026-12-22"
                    }
                }.drawing!!
            spec.titleBlock shouldBe TitleBlock(title = "Bracket", drawingNumber = "B-100", date = "2026-12-22")
            declared { titleBlock() }.drawing!!.titleBlock shouldBe TitleBlock()
            declared { titleBlock { } }.drawing!!.titleBlock shouldBe TitleBlock()
            declared().drawing!!.titleBlock shouldBe null
        }

        "section(...) lands in the spec through both overloads; default null (ADR-0176)" {
            declared { section("A", SectionAxis.Y, 20.0) }.drawing!!.sections shouldBe
                listOf(DrawingSection("A", SectionAxis.Y, 20.0))
            declared { section("B", DrawingView.TOP, -3.5) }.drawing!!.sections shouldBe
                listOf(DrawingSection("B", SectionAxis.Z, -3.5))
            declared { section("C", DrawingView.SIDE, 0.0) }.drawing!!.sections shouldBe
                listOf(DrawingSection("C", SectionAxis.X, 0.0))
            declared().drawing!!.sections shouldBe emptyList()
        }

        "section(...) may be repeated in declaration order; a duplicate name, a duplicate plane and a fifth fail" {
            declared {
                section("A", SectionAxis.Y, 1.0)
                section("B", SectionAxis.X, 1.0)
            }.drawing!!.sections shouldBe
                listOf(DrawingSection("A", SectionAxis.Y, 1.0), DrawingSection("B", SectionAxis.X, 1.0))
            shouldThrow<IllegalArgumentException> {
                declared {
                    section("A", SectionAxis.Y, 1.0)
                    section("A", SectionAxis.X, 1.0)
                }
            }.message shouldBe "section(...): section A is declared twice"
            shouldThrow<IllegalArgumentException> {
                declared {
                    section("A", SectionAxis.Y, 1.0)
                    section("B", SectionAxis.Y, 1.0)
                }
            }.message shouldBe "section(...): sections A and B use the same plane y = 1.0"
            shouldThrow<IllegalArgumentException> {
                declared {
                    for ((i, n) in listOf("A", "B", "C", "D", "E").withIndex()) section(n, SectionAxis.Y, i.toDouble())
                }
            }.message shouldBe "section(...): at most 4 sections"
        }

        "section(...) rejects the isometric view, a bad name and a bad offset with clear messages" {
            val iso = shouldThrow<IllegalArgumentException> { declared { section("A", DrawingView.ISOMETRIC, 1.0) } }
            iso.message shouldBe "section(...) has no plane for the isometric view; use front, top or side"
            for (name in listOf("a", "AB", "", "1")) {
                shouldThrow<IllegalArgumentException> {
                    declared {
                        section(
                            name,
                            SectionAxis.Y,
                            1.0,
                        )
                    }
                }.message shouldBe
                    "section(...) name must be one capital letter A-Z, got '$name'"
            }
            for (offset in listOf(Double.NaN, Double.POSITIVE_INFINITY, 1e8)) {
                shouldThrow<IllegalArgumentException> { declared { section("A", SectionAxis.Y, offset) } }
            }
        }

        "dimensions { overall() } lands in the spec; default null; empty and repeated blocks fail (ADR-0172)" {
            declared { dimensions { overall() } }.drawing!!.dimensions shouldBe DrawingDimensions.OVERALL
            declared().drawing!!.dimensions shouldBe null
            val empty = shouldThrow<IllegalArgumentException> { declared { dimensions { } } }
            empty.message shouldBe "dimensions { } declares nothing; use overall()"
            val twice =
                shouldThrow<IllegalArgumentException> {
                    declared {
                        dimensions { overall() }
                        dimensions { overall() }
                    }
                }
            twice.message shouldBe "dimensions { } may be declared only once in a drawing { } block"
        }

        "centerlines() lands in the spec; default false; a second call fails (ADR-0180)" {
            declared { centerlines() }.drawing!!.centerlines shouldBe true
            declared().drawing!!.centerlines shouldBe false
            val twice =
                shouldThrow<IllegalArgumentException> {
                    declared {
                        centerlines()
                        centerlines()
                    }
                }
            twice.message shouldBe "centerlines() may be declared only once in a drawing { } block"
        }

        "partsList() lands in the spec; default false; a second call fails (ADR-0215)" {
            declared { partsList() }.drawing!!.partsList shouldBe true
            declared().drawing!!.partsList shouldBe false
            val twice =
                shouldThrow<IllegalArgumentException> {
                    declared {
                        partsList()
                        partsList()
                    }
                }
            twice.message shouldBe "partsList() may be declared only once in a drawing { } block"
        }

        "date = today() and date = \"today\" resolve to the ISO date of the injected clock (ADR-0179)" {
            val clock =
                java.time.Clock.fixed(java.time.Instant.parse("2026-12-23T23:59:59Z"), java.time.ZoneOffset.UTC)

            fun dateOf(date: String?): String? =
                stepFile(fileName = "x.step", clock = clock) {
                    drawing {
                        titleBlock {
                            this.date =
                                when (date) {
                                    "<fn>" -> today()
                                    else -> date
                                }
                        }
                    }
                }.drawing!!.titleBlock!!.date

            dateOf("<fn>") shouldBe "2026-12-23"
            dateOf("today") shouldBe "2026-12-23"
            dateOf("Today") shouldBe "Today"
            dateOf("TODAY") shouldBe "TODAY"
            dateOf(" today") shouldBe " today"
            dateOf("x") shouldBe "x"
            dateOf(null) shouldBe null
        }

        "the system clock default yields an ISO shaped date" {
            val date =
                stepFile(
                    fileName = "x.step",
                ) { drawing { titleBlock { date = today() } } }.drawing!!.titleBlock!!.date!!
            Regex("""\d{4}-\d{2}-\d{2}""").matches(date) shouldBe true
        }

        "a second titleBlock, an empty or over-long field and control characters are rejected" {
            shouldThrow<IllegalArgumentException> {
                declared {
                    titleBlock { title = "a" }
                    titleBlock { title = "b" }
                }
            }
            shouldThrow<IllegalArgumentException> { declared { titleBlock { title = "" } } }
            shouldThrow<IllegalArgumentException> { declared { titleBlock { owner = "x".repeat(121) } } }
            shouldThrow<IllegalArgumentException> { declared { titleBlock { creator = "a\u0000b" } } }
        }
    })
