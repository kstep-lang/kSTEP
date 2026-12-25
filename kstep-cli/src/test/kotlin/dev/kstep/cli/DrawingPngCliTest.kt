package dev.kstep.cli

import dev.kstep.mcp.DrawingDocumentFormat
import dev.kstep.mcp.DrawingRunRequest
import dev.kstep.render.RenderLimits
import dev.kstep.render.drawing.DrawingFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.Base64
import javax.imageio.ImageIO

/** PNG output of drawings (ADR-0181): the command line, the worker line, the desktop worker, the MCP argv, the result check. */
class DrawingPngCliTest :
    StringSpec({
        fun resolve(vararg a: String) = resolveCommand(arrayOf("drawing", "a.kstep.kts", *a))

        fun png(
            w: Int = 4,
            h: Int = 4,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY), "png", out)
            return out.toByteArray()
        }

        fun ihdr(
            bytes: ByteArray,
            w: Long,
            h: Long,
        ): ByteArray {
            val c = bytes.copyOf()
            for (k in 0..3) {
                c[16 + k] = (w shr (24 - 8 * k)).toByte()
                c[20 + k] = (h shr (24 - 8 * k)).toByte()
            }
            return c
        }

        "--out x.png selects PNG with the default width, also in upper case" {
            val c = resolve("--out", "o.png").shouldBeInstanceOf<CliCommand.Drawing>()
            c.format shouldBe DrawingFormat.PNG
            c.pngWidth.shouldBeNull()
            resolve("--out", "O.PNG").shouldBeInstanceOf<CliCommand.Drawing>().format shouldBe DrawingFormat.PNG
        }

        "--png-width is accepted with .png, before or after --out" {
            resolve("--out", "o.png", "--png-width", "1200")
                .shouldBeInstanceOf<CliCommand.Drawing>()
                .pngWidth shouldBe 1200
            resolve("--png-width", "800", "--out", Path.of("d", "o.png").toString())
                .shouldBeInstanceOf<CliCommand.Drawing>()
                .pngWidth shouldBe 800
            resolve("--out", "o.png", "--png-width", "8000")
                .shouldBeInstanceOf<CliCommand.Drawing>()
                .pngWidth shouldBe 8000
        }

        "--png-width with another format or a bad value is a usage error" {
            for (ext in listOf("svg", "pdf", "dxf")) {
                resolve("--out", "o.$ext", "--png-width", "1200").shouldBeInstanceOf<CliCommand.UsageError>()
            }
            for (bad in listOf("799", "8001", "abc", "-5", "12.5", "", "0", "000000", "99999")) {
                resolve("--out", "o.png", "--png-width", bad).shouldBeInstanceOf<CliCommand.UsageError>()
            }
            resolve("--out", "o.png", "--png-width").shouldBeInstanceOf<CliCommand.UsageError>()
            resolve("--out", "o.png", "--png-width", "900", "--png-width", "900")
                .shouldBeInstanceOf<CliCommand.UsageError>()
        }

        "the worker line round-trips for PNG with and without width" {
            val plain = CliCommand.Drawing("x.step", "x.png", null, null, false, false, true, DrawingFormat.PNG)
            drawingWorkerArgs(plain) shouldBe listOf("x.step", "--png")
            parseDrawingWorkerArgs(drawingWorkerArgs(plain))?.let {
                it.format shouldBe DrawingFormat.PNG
                it.pngWidth.shouldBeNull()
            }
            val wide = plain.copy(pngWidth = 2400)
            drawingWorkerArgs(wide) shouldBe listOf("x.step", "--png", "--png-width", "2400")
            parseDrawingWorkerArgs(drawingWorkerArgs(wide))?.pngWidth shouldBe 2400
        }

        "the worker parser is strict about PNG flags" {
            parseDrawingWorkerArgs(listOf("a.step", "--png", "--pdf")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--png", "--dxf")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--png", "--png")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--png-width", "1200")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--pdf", "--png-width", "1200")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--png", "--png-width", "799")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--png", "--png-width", "8001")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--png", "--png-width")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--png", "--png-width", "900", "--png-width", "900")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--png", "--unknown")).shouldBeNull()
            parseDrawingWorkerArgs(listOf("a.step", "--isometric", "--png-width", "900", "--png"))?.pngWidth shouldBe
                900
        }

        "the desktop export worker accepts drawing-png with an optional width" {
            val base = arrayOf("a.kstep.kts", "--format", "drawing-png", "--out", "o.png", "--output", "json")
            val c = DesktopExportWorker.parse(base.toList()).shouldBeInstanceOf<CliCommand.ExportDrawing>()
            c.format shouldBe DrawingFormat.PNG
            c.pngWidth.shouldBeNull()
            DesktopExportWorker
                .parse(base.toList() + listOf("--png-width", "1500"))
                .shouldBeInstanceOf<CliCommand.ExportDrawing>()
                .pngWidth shouldBe 1500
            DesktopExportWorker.parse(base.toList() + listOf("--png-width", "10")).shouldBeNull()
            DesktopExportWorker.parse(base.toList() + listOf("--png-width", "900", "--png-width", "900")).shouldBeNull()
            DesktopExportWorker
                .parse(
                    listOf(
                        "a.kstep.kts",
                        "--format",
                        "drawing",
                        "--out",
                        "o.svg",
                        "--output",
                        "json",
                        "--png-width",
                        "900",
                    ),
                ).shouldBeNull()
            DesktopExportWorker
                .parse(
                    listOf(
                        "a.kstep.kts",
                        "--format",
                        "drawing-pdf",
                        "--out",
                        "o.pdf",
                        "--output",
                        "json",
                        "--png-width",
                        "900",
                    ),
                ).shouldBeNull()
        }

        "the MCP argv for PNG carries --png and the width" {
            val step = DrawingRunRequest(Path.of("/w/a.step"), true, null, null, false, DrawingDocumentFormat.PNG)
            mcpDrawingWorkerArgs(step) shouldBe listOf(Path.of("/w/a.step").toString(), "--png")
            val wide = step.copy(pngWidth = 2000)
            mcpDrawingWorkerArgs(wide).takeLast(3) shouldBe listOf("--png", "--png-width", "2000")
            parseDrawingWorkerArgs(mcpDrawingWorkerArgs(wide).let { listOf(it[0].ifEmpty { "a" }) + it.drop(1) })
                ?.pngWidth shouldBe 2000
            val script =
                DrawingRunRequest(
                    Path.of("/w/a.kstep.kts"),
                    false,
                    null,
                    null,
                    false,
                    DrawingDocumentFormat.PNG,
                    pngWidth = 1600,
                )
            val args = mcpScriptDrawingArgs(script, Path.of("/t/drawing.png"))
            args[args.indexOf("--format") + 1] shouldBe "drawing-png"
            args.takeLast(2) shouldBe listOf("--png-width", "1600")
            DesktopExportWorker.parse(args).shouldBeInstanceOf<CliCommand.ExportDrawing>().pngWidth shouldBe 1600
            DrawingDocumentFormat.PNG.toRender() shouldBe DrawingFormat.PNG
        }

        "validateDrawingDocument accepts a real PNG and rejects damaged ones" {
            val good = png()
            validateDrawingDocument(good, DrawingFormat.PNG) shouldBe true
            validateDrawingDocument(good.copyOf(good.size - 1), DrawingFormat.PNG) shouldBe false
            validateDrawingDocument(good.copyOf().also { it[1] = 0 }, DrawingFormat.PNG) shouldBe false
            validateDrawingDocument(ByteArray(0), DrawingFormat.PNG) shouldBe false
            validateDrawingDocument("<svg/>".toByteArray(), DrawingFormat.PNG) shouldBe false
            validateDrawingDocument("%PDF-1.4\n%%EOF\n".toByteArray(), DrawingFormat.PNG) shouldBe false
            validateDrawingDocument(good.copyOf().also { it[12] = 'X'.code.toByte() }, DrawingFormat.PNG) shouldBe false
            // hostile IHDR sizes: never decoded, so they are caught from the header alone
            validateDrawingDocument(ihdr(good, 4_000_000_000L, 4_000_000_000L), DrawingFormat.PNG) shouldBe false
            validateDrawingDocument(ihdr(good, 16_384, 16_384), DrawingFormat.PNG) shouldBe false
            validateDrawingDocument(ihdr(good, 0, 4), DrawingFormat.PNG) shouldBe false
            validateDrawingDocument(ihdr(good, 8000, 8000), DrawingFormat.PNG) shouldBe true
            // a PNG is not valid as another format
            validateDrawingDocument(good, DrawingFormat.SVG) shouldBe false
            validateDrawingDocument(good, DrawingFormat.PDF) shouldBe false
        }

        fun success(
            doc: ByteArray,
            field: String = "pngBase64",
        ) = (
            """{"status":"success","command":"drawing","projection":"first_angle","isoMethod":1,"instances":1,""" +
                """"views":[{"view":"front","direction":"front","visible":1,"hidden":0}],"warnings":[],""" +
                """"format":"png","$field":"${Base64.getEncoder().encodeToString(doc)}"}""" + "\n"
        ).toByteArray()

        "the worker answer for PNG is decoded only with the matching field" {
            val good = png()
            val r =
                decodeDrawingWorkerResult(success(good), DrawingFormat.PNG)
                    .shouldBeInstanceOf<DrawingWorkerResult.Success>()
            r.document.toList() shouldBe good.toList()
            r.format shouldBe DrawingFormat.PNG
            decodeDrawingWorkerResult(success(good, "svgBase64"), DrawingFormat.PNG)
                .shouldBeInstanceOf<DrawingWorkerResult.Error>()
            decodeDrawingWorkerResult(success(good), DrawingFormat.SVG).shouldBeInstanceOf<DrawingWorkerResult.Error>()
            decodeDrawingWorkerResult(success("<svg/>".toByteArray()), DrawingFormat.PNG)
                .shouldBeInstanceOf<DrawingWorkerResult.Error>()
        }

        "the base64 of the largest PNG fits the worker's stdout cap" {
            val maxEncoded = ((maxDrawingBytes(DrawingFormat.PNG) + 2) / 3) * 4
            (maxEncoded <= DrawingWorker.MAX_STDOUT_BYTES) shouldBe true
            maxDrawingBytes(DrawingFormat.PNG) shouldBe RenderLimits.DRAWING_MAX_PNG_BYTES
        }
    })
