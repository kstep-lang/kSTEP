package dev.kstep.cli

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.render.drawing.DrawingFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/** The strict argument parser of the drawing worker (ADR-0167) and the round trip from a validated command. */
class DrawingWorkerArgsTest :
    StringSpec({
        "a bare path parses with no options" {
            parseDrawingWorkerArgs(listOf("a.step")) shouldBe DrawingWorkerArgs("a.step", null, null, false)
        }

        "all options parse" {
            parseDrawingWorkerArgs(
                listOf("a.step", "--projection", "third", "--views", "front,top", "--isometric"),
            ) shouldBe
                DrawingWorkerArgs(
                    "a.step",
                    ProjectionMethod.THIRD_ANGLE,
                    listOf(DrawingView.FRONT, DrawingView.TOP),
                    true,
                )
        }

        "anything unexpected is rejected" {
            val bad =
                listOf(
                    emptyList(),
                    listOf(""),
                    listOf("-a.step"),
                    listOf("--isometric"),
                    listOf("a\nb.step"),
                    listOf("a.step", "b.step"),
                    listOf("a.step", "--out", "x.svg"),
                    listOf("a.step", "--projection"),
                    listOf("a.step", "--projection", "second"),
                    listOf("a.step", "--projection", "first", "--projection", "third"),
                    listOf("a.step", "--views"),
                    listOf("a.step", "--views", "front,front"),
                    listOf("a.step", "--views", "front,bottom"),
                    listOf("a.step", "--views", "front,top,side,isometric,front"),
                    listOf("a.step", "--isometric", "--isometric"),
                )
            bad.forEach { parseDrawingWorkerArgs(it).shouldBeNull() }
        }

        "a validated command is rebuilt into arguments the parser accepts again" {
            val command =
                CliCommand.Drawing(
                    "x.step",
                    "x.svg",
                    ProjectionMethod.THIRD_ANGLE,
                    listOf(DrawingView.SIDE, DrawingView.ISOMETRIC),
                    true,
                    true,
                    true,
                )
            val args = drawingWorkerArgs(command)
            args.first() shouldBe "x.step"
            args.contains("--out") shouldBe false
            parseDrawingWorkerArgs(args) shouldBe
                DrawingWorkerArgs(
                    "x.step",
                    ProjectionMethod.THIRD_ANGLE,
                    listOf(DrawingView.SIDE, DrawingView.ISOMETRIC),
                    true,
                )
            drawingWorkerArgs(CliCommand.Drawing("y.stp", "y.svg", null, null, false, false, true)) shouldBe
                listOf("y.stp")
        }

        "the --pdf flag selects the PDF format, at most once" {
            parseDrawingWorkerArgs(listOf("a.step", "--pdf"))?.format shouldBe DrawingFormat.PDF
            parseDrawingWorkerArgs(listOf("a.step", "--isometric", "--pdf"))?.format shouldBe DrawingFormat.PDF
            parseDrawingWorkerArgs(listOf("a.step"))?.format shouldBe DrawingFormat.SVG
            parseDrawingWorkerArgs(listOf("a.step", "--pdf", "--pdf")).shouldBeNull()
        }

        "the --dxf flag selects the DXF format, alone and at most once, never with --pdf" {
            parseDrawingWorkerArgs(listOf("a.step", "--dxf"))?.format shouldBe DrawingFormat.DXF
            parseDrawingWorkerArgs(listOf("a.step", "--isometric", "--dxf"))?.format shouldBe DrawingFormat.DXF
            parseDrawingWorkerArgs(listOf("a.step", "--dxf", "--pdf")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--dxf", "--dxf")).shouldBeNull()
            val command = CliCommand.Drawing("x.step", "x.dxf", null, null, false, false, true, DrawingFormat.DXF)
            drawingWorkerArgs(command) shouldBe listOf("x.step", "--dxf")
            parseDrawingWorkerArgs(drawingWorkerArgs(command))?.format shouldBe DrawingFormat.DXF
        }
    })
