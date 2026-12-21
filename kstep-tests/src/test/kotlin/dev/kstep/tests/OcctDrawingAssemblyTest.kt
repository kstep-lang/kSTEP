package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.Placement
import dev.kstep.geometry.ProfilePoint
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.drawing.DrawingErrorKind
import dev.kstep.preview.drawing.DrawingInstance
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.preview.drawing.DrawingRequest
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImporter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0167 (wave 7a-2): drawings of assemblies, the multi-shape hidden-line pass and the STEP input path of the
 * renderer. Needs the native bridge (the class name carries `Occt` for the CI skip gate).
 */
class OcctDrawingAssemblyTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 120.seconds

        fun resource(name: String): ByteArray =
            requireNotNull(OcctDrawingAssemblyTest::class.java.getResourceAsStream("/$name")).use { it.readBytes() }

        fun text(name: String) = String(resource(name), Charsets.UTF_8)

        fun render(
            code: String,
            views: List<DrawingView>? = null,
        ): DrawingOutcome =
            DrawingRenderer.render(DrawingRequest(PreviewSource.InlineScript(code, "t.kstep.kts"), views = views))

        // The fixture's own helpers (contexts, part(), usage()) up to the shape declarations.
        val header = text("export-golden-placed-assembly.kstep.kts").substringBefore("stepFile(")

        fun prism(
            sides: Int,
            radius: Double,
        ): OcctShape =
            OcctKernel.extrudeProfile(
                (0 until sides).map {
                    val a = 2.0 * Math.PI * it / sides
                    ProfilePoint(radius * cos(a), radius * sin(a))
                },
                5.0,
            )

        "projecting no shape is rejected before any native call" {
            shouldThrow<IllegalArgumentException> {
                OcctKernel.projectHiddenLines(emptyList(), listOf(ViewDirection.FRONT))
            }
        }

        "two boxes in one pass: the front view spans both".config(enabled = available, timeout = timeout) {
            OcctKernel.makeBox(10.0, 10.0, 10.0).use { a ->
                OcctKernel.makeBox(10.0, 10.0, 10.0).use { b ->
                    OcctKernel.transformed(b, Placement.translation(50.0, 0.0, 0.0)).use { moved ->
                        val front =
                            OcctKernel
                                .projectHiddenLines(
                                    listOf(a, moved),
                                    listOf(ViewDirection.FRONT),
                                ).single()
                        (front.maxX - front.minX).shouldBe(60.0.plusOrMinus(1e-3))
                        (front.maxY - front.minY).shouldBe(10.0.plusOrMinus(1e-3))
                    }
                }
            }
        }

        "instances hide each other: a small cube behind a big one adds hidden lines, no visible ones".config(
            enabled = available,
            timeout = timeout,
        ) {
            OcctKernel.makeBox(30.0, 30.0, 30.0).use { big ->
                OcctKernel.makeBox(10.0, 10.0, 10.0).use { small ->
                    // FRONT looks from -Y towards +Y, so +Y is behind the big cube.
                    OcctKernel.transformed(small, Placement.translation(10.0, 60.0, 10.0)).use { behind ->
                        val alone = OcctKernel.projectHiddenLines(listOf(big), listOf(ViewDirection.FRONT)).single()
                        val together =
                            OcctKernel.projectHiddenLines(listOf(big, behind), listOf(ViewDirection.FRONT)).single()
                        together.visibleCount shouldBe alone.visibleCount
                        together.hiddenCount shouldBeGreaterThan alone.hiddenCount
                    }
                }
            }
        }

        "more than 512 shapes and the same shape twice are rejected".config(enabled = available, timeout = timeout) {
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { box ->
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.projectHiddenLines(List(513) { box }, listOf(ViewDirection.FRONT))
                }
                shouldThrow<IllegalArgumentException> {
                    OcctKernel.projectHiddenLines(listOf(box, box), listOf(ViewDirection.FRONT))
                }
            }
        }

        "renderInstances closes its copies but never the caller's shapes".config(
            enabled = available,
            timeout = timeout,
        ) {
            OcctKernel.makeBox(10.0, 10.0, 10.0).use { a ->
                OcctKernel.makeBox(5.0, 5.0, 5.0).use { b ->
                    val instances =
                        listOf(
                            DrawingInstance(a, Placement.IDENTITY, "a"),
                            DrawingInstance(b, Placement.translation(20.0, 0.0, 0.0), "b"),
                        )
                    val first =
                        DrawingRenderer.renderInstances(
                            instances,
                            ProjectionMethod.FIRST_ANGLE,
                            listOf(DrawingView.FRONT),
                            emptyList(),
                        )
                    first.shouldBeInstanceOf<DrawingOutcome.Rendered>().instances shouldBe 2
                    // Still open: usable again, with identical result.
                    val second =
                        DrawingRenderer.renderInstances(
                            instances,
                            ProjectionMethod.FIRST_ANGLE,
                            listOf(DrawingView.FRONT),
                            emptyList(),
                        )
                    second.shouldBeInstanceOf<DrawingOutcome.Rendered>()
                    OcctKernel.transformed(a, Placement.IDENTITY).close()
                }
            }
        }

        "the same shape at the identity twice draws two instances without sharing a handle".config(
            enabled = available,
            timeout = timeout,
        ) {
            OcctKernel.makeBox(10.0, 10.0, 10.0).use { a ->
                val instances =
                    listOf(DrawingInstance(a, Placement.IDENTITY, "1"), DrawingInstance(a, Placement.IDENTITY, "2"))
                DrawingRenderer
                    .renderInstances(instances, ProjectionMethod.FIRST_ANGLE, listOf(DrawingView.FRONT), emptyList())
                    .shouldBeInstanceOf<DrawingOutcome.Rendered>()
                    .instances shouldBe 2
            }
        }

        "face pre-check over the whole assembly fails fast with a faces message".config(
            enabled = available,
            timeout = timeout,
        ) {
            prism(127, 10.0).use { p ->
                val instances = List(16) { DrawingInstance(p, Placement.translation(it * 30.0, 0.0, 0.0), "i$it") }
                val outcome =
                    DrawingRenderer.renderInstances(
                        instances,
                        ProjectionMethod.FIRST_ANGLE,
                        listOf(DrawingView.FRONT),
                        emptyList(),
                    )
                val failed = outcome.shouldBeInstanceOf<DrawingOutcome.Failed>()
                failed.kind shouldBe DrawingErrorKind.LIMIT_EXCEEDED
                failed.message shouldContain "faces"
            }
        }

        "more than 512 instances are a limit error".config(enabled = available, timeout = timeout) {
            OcctKernel.makeBox(1.0, 1.0, 1.0).use { box ->
                val instances = List(513) { DrawingInstance(box, Placement.translation(it * 2.0, 0.0, 0.0), "i$it") }
                val failed =
                    DrawingRenderer
                        .renderInstances(
                            instances,
                            ProjectionMethod.FIRST_ANGLE,
                            listOf(DrawingView.FRONT),
                            emptyList(),
                        ).shouldBeInstanceOf<DrawingOutcome.Failed>()
                failed.kind shouldBe DrawingErrorKind.LIMIT_EXCEEDED
                failed.message shouldContain "512"
            }
        }

        "renderImported draws every occurrence with geometry and leaves the model open".config(
            enabled = available,
            timeout = timeout,
        ) {
            val model =
                (StepImporter.read(resource("export-golden-placed-assembly.step")) as StepImportResult.Success).model
            try {
                val withGeometry = model.occurrences.count { model.parts[it.partIndex].shape != null }
                withGeometry shouldBe 4
                val outcome = DrawingRenderer.renderImported(model, null, listOf(DrawingView.FRONT), false)
                outcome.shouldBeInstanceOf<DrawingOutcome.Rendered>().instances shouldBe withGeometry
                // Ownership: the model's shapes are still open.
                OcctKernel.transformed(model.parts.first { it.shape != null }.shape!!, Placement.IDENTITY).close()
            } finally {
                model.close()
            }
        }

        "a script assembly is drawn as a whole: no placement warning, four instances".config(
            enabled = available,
            timeout = timeout,
        ) {
            val outcome = render(text("export-golden-placed-assembly.kstep.kts"), listOf(DrawingView.FRONT))
            val rendered = outcome.shouldBeInstanceOf<DrawingOutcome.Rendered>()
            rendered.instances shouldBe 4
            rendered.warnings.none { it.contains("not applied") } shouldBe true
        }

        "drawing(of = part) in an assembly draws only that part".config(enabled = available, timeout = timeout) {
            val code =
                text("export-golden-placed-assembly.kstep.kts").replace(
                    "    shape(screw, OcctKernel.makeBox(4.0, 4.0, 12.0))",
                    "    shape(screw, OcctKernel.makeBox(4.0, 4.0, 12.0))\n    drawing(of = housing)",
                )
            render(code, listOf(DrawingView.FRONT)).shouldBeInstanceOf<DrawingOutcome.Rendered>().instances shouldBe 1
        }

        "several shapes without any assembly usage keep the shape-1-only warning".config(
            enabled = available,
            timeout = timeout,
        ) {
            val code =
                header +
                    """
                    val a = part("A-001", "A")
                    val b = part("B-001", "B")
                    stepFile(fileName = "two.step") {
                        roots(a, b)
                        shape(a, OcctKernel.makeBox(10.0, 10.0, 10.0))
                        shape(b, OcctKernel.makeBox(5.0, 5.0, 5.0))
                    }
                    """.trimIndent()
            val rendered = render(code, listOf(DrawingView.FRONT)).shouldBeInstanceOf<DrawingOutcome.Rendered>()
            rendered.instances shouldBe 1
            rendered.warnings.any { it.contains("drawing shape 1 only") } shouldBe true
        }

        "a placement on a usage without geometry fails the drawing".config(enabled = available, timeout = timeout) {
            val code =
                text("export-golden-placed-assembly.kstep.kts").replace(
                    "    shape(bracket, OcctKernel.makeBox(10.0, 20.0, 5.0))\n",
                    "",
                )
            val failed = render(code, listOf(DrawingView.FRONT)).shouldBeInstanceOf<DrawingOutcome.Failed>()
            failed.kind shouldBe DrawingErrorKind.FAILED
            failed.message shouldContain "invalid assembly placement"
        }

        "an assembly script with 513 placed usages is a limit error, not a crash".config(
            enabled = available,
            timeout = timeout,
        ) {
            val code =
                header +
                    """
                    val asm = part("ASM-X", "A")
                    val comp = part("CMP-X", "C")
                    val usages = (0 until 513).map { usage("N-${'$'}it", asm, comp) }
                    stepFile(fileName = "many.step") {
                        roots(*usages.toTypedArray())
                        shape(comp, OcctKernel.makeBox(1.0, 1.0, 1.0))
                        usages.forEachIndexed { i, u -> place(u, translation = vec(i * 3.0, 0.0, 0.0)) }
                    }
                    """.trimIndent()
            val failed = render(code, listOf(DrawingView.FRONT)).shouldBeInstanceOf<DrawingOutcome.Failed>()
            failed.kind shouldBe DrawingErrorKind.LIMIT_EXCEEDED
        }
    })
