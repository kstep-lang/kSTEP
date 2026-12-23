package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.geometry.drawing.ViewDirection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

/** ADR-0176: the native section cut against known solids. Needs the native bridge. */
class OcctSectionCutTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 120.seconds

        fun section(
            axis: SectionAxis,
            offset: Double,
        ) = DrawingSection("A", axis, offset)

        fun cut(
            shape: dev.kstep.geometry.OcctShape,
            s: DrawingSection,
            method: ProjectionMethod = ProjectionMethod.FIRST_ANGLE,
        ) = OcctKernel.sectionCut(shape, s.planePoint(), s.removedNormal(method), s.viewDirection(method))

        "a block with a through-hole cut at y = 20 has the area of block minus slot".config(
            enabled = available,
            timeout = timeout,
        ) {
            val block = OcctKernel.makeBox(60.0, 40.0, 20.0)
            val drill = OcctKernel.makeCylinder(5.0, 22.0, 30.0, 20.0, -1.0, 0.0, 0.0, 1.0)
            val solid = OcctKernel.cut(block, drill)
            cut(solid, section(SectionAxis.Y, 20.0)).use { r ->
                r.kept.shouldBeInstanceOf<dev.kstep.geometry.OcctShape>()
                // the plane passes through the hole axis: the cut face is two rectangles 25 x 20
                r.cutAreaMm2 shouldBe (1000.0 plusOrMinus 10.0)
                r.faces.size shouldBe 2
                val xs = r.faces.flatMap { f -> f.loops.flatMap { l -> l.filterIndexed { i, _ -> i % 2 == 0 } } }
                xs.none { it > 25.5 && it < 34.5 } shouldBe true
                xs.min() shouldBe (0.0 plusOrMinus 1e-6)
                xs.max() shouldBe (60.0 plusOrMinus 1e-6)
            }
        }

        "a tube cut across the axis has the annulus area with the hole subtracted".config(
            enabled = available,
            timeout = timeout,
        ) {
            val outer = OcctKernel.makeCylinder(20.0, 50.0)
            val inner = OcctKernel.makeCylinder(15.0, 52.0, 0.0, 0.0, -1.0, 0.0, 0.0, 1.0)
            val tube = OcctKernel.cut(outer, inner)
            cut(tube, section(SectionAxis.Z, 25.0)).use { r ->
                r.faces.size shouldBe 1
                r.faces[0].loops.size shouldBe 2
                r.cutAreaMm2 shouldBe (Math.PI * (400.0 - 225.0) plusOrMinus 5.5)
            }
        }

        "the removed side follows the viewing direction".config(enabled = available, timeout = timeout) {
            val block = OcctKernel.makeBox(10.0, 10.0, 10.0)
            // looking along +X from the left (first angle) removes x < 5: the cut face lies at x = 5
            cut(block, section(SectionAxis.X, 5.0)).use { r ->
                r.kept!!.boundingBox!!.minX shouldBe (5.0 plusOrMinus 1e-6)
                r.cutAreaMm2 shouldBe (100.0 plusOrMinus 1e-6)
            }
            cut(block, section(SectionAxis.X, 5.0), ProjectionMethod.THIRD_ANGLE).use { r ->
                r.kept!!.boundingBox!!.maxX shouldBe (5.0 plusOrMinus 1e-6)
            }
        }

        "a plane outside the material is not an error: nothing is cut".config(enabled = available, timeout = timeout) {
            val block = OcctKernel.makeBox(10.0, 10.0, 10.0)
            cut(block, section(SectionAxis.Y, -50.0)).use { r ->
                r.kept.shouldBeInstanceOf<dev.kstep.geometry.OcctShape>()
                r.faces.isEmpty() shouldBe true
                r.cutAreaMm2 shouldBe 0.0
            }
            // a plane on the boundary face is a boundary case, not a cut
            cut(block, section(SectionAxis.Y, 0.0)).use { r ->
                r.faces.isEmpty() shouldBe true
            }
        }

        "a plane with the whole part on the removed side keeps nothing".config(enabled = available, timeout = timeout) {
            val block = OcctKernel.makeBox(10.0, 10.0, 10.0)
            // FRONT removes y < offset (the viewer is at -Y)
            cut(block, section(SectionAxis.Y, 50.0)).use { r ->
                // part lies at y 0..10, plane y=50: everything is on the removed (viewer) side
                r.kept shouldBe null
                r.faces.isEmpty() shouldBe true
            }
        }

        "a U shape yields two cut faces and two solids".config(enabled = available, timeout = timeout) {
            val base = OcctKernel.makeBox(60.0, 10.0, 10.0)
            val slot = OcctKernel.makeBox(20.0, 12.0, 8.0)
            val moved =
                OcctKernel.transformed(
                    slot,
                    dev.kstep.geometry.Placement
                        .translation(20.0, -1.0, 2.0),
                )
            val u = OcctKernel.cut(base, moved)
            cut(u, section(SectionAxis.Z, 6.0)).use { r ->
                r.faces.size shouldBe 2
                r.cutAreaMm2 shouldBe (2 * 20.0 * 10.0 plusOrMinus 1e-6)
            }
        }

        "the face cap is applied before the cut".config(enabled = available, timeout = timeout) {
            val block = OcctKernel.makeBox(10.0, 10.0, 10.0)
            shouldThrow<IllegalArgumentException> {
                OcctKernel.sectionCut(
                    block,
                    doubleArrayOf(0.0, 5.0, 0.0),
                    doubleArrayOf(0.0, -1.0, 0.0),
                    ViewDirection.FRONT,
                    maxInputFaces = 3,
                )
            }
        }

        "the loop point cap aborts the section".config(enabled = available, timeout = timeout) {
            val cyl = OcctKernel.makeCylinder(20.0, 50.0)
            shouldThrow<IllegalArgumentException> {
                OcctKernel.sectionCut(
                    cyl,
                    doubleArrayOf(0.0, 0.0, 25.0),
                    doubleArrayOf(0.0, 0.0, 1.0),
                    ViewDirection.TOP,
                    maxLoopPoints = 3,
                )
            }
        }
    })
