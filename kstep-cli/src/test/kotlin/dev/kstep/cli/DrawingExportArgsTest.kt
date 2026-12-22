package dev.kstep.cli

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/** The `drawing` shape of the export worker (ADR-0168) and the shared drawing option parser. */
class DrawingExportArgsTest :
    StringSpec({
        fun parse(vararg args: String) = DesktopExportWorker.parse(args.toList())

        val base = arrayOf("a.kstep.kts", "--format", "drawing", "--out", "/tmp/o.svg", "--output", "json")

        "drawing without options is accepted with the script defaults" {
            val d = parse(*base).shouldBeInstanceOf<CliCommand.ExportDrawing>()
            d.scriptPath shouldBe "a.kstep.kts"
            d.outPath shouldBe "/tmp/o.svg"
            d.projection shouldBe null
            d.views shouldBe null
            d.addIsometric shouldBe false
        }

        "drawing with projection, views and isometric is accepted" {
            val d =
                parse(*base, "--projection", "third", "--views", "front,top", "--isometric")
                    .shouldBeInstanceOf<CliCommand.ExportDrawing>()
            d.projection shouldBe ProjectionMethod.THIRD_ANGLE
            d.views shouldBe listOf(DrawingView.FRONT, DrawingView.TOP)
            d.addIsometric shouldBe true
        }

        "drawing rejects validate, section view, duplicates and bad values" {
            parse(*base, "--validate") shouldBe null
            parse(*base, "--section-view", "x") shouldBe null
            parse(*base, "--isometric", "--isometric") shouldBe null
            parse(*base, "--projection", "first", "--projection", "third") shouldBe null
            parse(*base, "--views", "front,front") shouldBe null
            parse(*base, "--views", "front,top,side,isometric,back") shouldBe null
            parse(*base, "--views", "nope") shouldBe null
            parse(*base, "--views", "") shouldBe null
            parse(*base, "--projection", "second") shouldBe null
            parse(*base, "--out") shouldBe null
        }

        "drawing keeps the base argument checks" {
            parse("-a", "--format", "drawing", "--out", "/tmp/o.svg", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--format", "drawing", "--out", "-o", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--format", "drawing", "--out", "/tmp/o\u0007.svg", "--output", "json") shouldBe null
            parse("a.kstep.kts", "--format", "drawing", "--out", "/tmp/o.svg", "--output", "text") shouldBe null
        }

        "the drawing options are not available for other formats" {
            parse(
                "a.kstep.kts",
                "--format",
                "svg",
                "--out",
                "/tmp/o.svg",
                "--output",
                "json",
                "--views",
                "front",
            ) shouldBe
                null
            parse("a.kstep.kts", "--format", "step", "--out", "/tmp/o.step", "--output", "json", "--isometric") shouldBe
                null
        }

        "parseDrawingOptions rejects duplicates, unknown views, five views and an empty value" {
            parseDrawingOptions(emptyList()) shouldBe DrawingOptions(null, null, false)
            parseDrawingOptions(listOf("--views", "front,top", "--projection", "first")) shouldBe
                DrawingOptions(ProjectionMethod.FIRST_ANGLE, listOf(DrawingView.FRONT, DrawingView.TOP), false)
            parseDrawingOptions(listOf("--views", "front", "--views", "top")) shouldBe null
            parseDrawingOptions(listOf("--views", "front,bogus")) shouldBe null
            parseDrawingOptions(listOf("--views")) shouldBe null
            parseDrawingOptions(listOf("--views", ",")) shouldBe null
            parseDrawingOptions(listOf("stray")) shouldBe null
        }
    })
