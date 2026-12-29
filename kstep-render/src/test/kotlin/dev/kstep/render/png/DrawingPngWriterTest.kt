package dev.kstep.render.png

import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.render.drawing.DimensionTextItem
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.render.drawing.FrameRect
import dev.kstep.render.drawing.LaidOutDrawing
import dev.kstep.render.drawing.PlacedDimension
import dev.kstep.render.drawing.PlacedView
import dev.kstep.render.drawing.TitleBlockLayout
import dev.kstep.render.drawing.TitleBlockTextItem
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

class DrawingPngWriterTest :
    StringSpec({
        System.setProperty("java.awt.headless", "true")

        // 200 x 100 mm sheet; visible line along y=30 (view origin 10,50 so view y=20 -> sheet y=30), hidden at y=60.
        val visible = ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 20.0, 100.0, 20.0))
        val hidden = ProjectedPolyline(LineKind.HIDDEN, doubleArrayOf(0.0, -10.0, 100.0, -10.0))

        fun drawingOf(
            w: Double = 200.0,
            h: Double = 100.0,
            frame: FrameRect? = null,
            titleBlock: TitleBlockLayout? = null,
            dimensions: List<PlacedDimension> = emptyList(),
        ) = LaidOutDrawing(
            listOf(
                PlacedView(DrawingView.FRONT, ProjectedView(ViewDirection.FRONT, listOf(visible, hidden)), 10.0, 50.0),
            ),
            w,
            h,
            frame = frame,
            titleBlock = titleBlock,
            dimensions = dimensions,
        )

        fun decode(b: ByteArray): BufferedImage = ImageIO.read(ByteArrayInputStream(b))

        fun dark(
            img: BufferedImage,
            x: Int,
            y: Int,
        ) = (img.raster.getSample(x, y, 0)) < 128

        "a private use character is never shown, whatever the fonts of the machine claim" {
            DrawingPngWriter.canShow("A\uE000") shouldBe false
            DrawingPngWriter.canShow(String(Character.toChars(0xF0000))) shouldBe false
            DrawingPngWriter.canShow("A-1") shouldBe true
        }

        "format PNG is selected by the extension" {
            DrawingFormat.fromFileName("a.png") shouldBe DrawingFormat.PNG
            DrawingFormat.fromFileName("A.PNG") shouldBe DrawingFormat.PNG
        }

        "default width 3600 and height by aspect ratio" {
            val img = decode(DrawingPngWriter.write(drawingOf()).bytes)
            img.width shouldBe 3600
            img.height shouldBe 1800
            img.type shouldBe BufferedImage.TYPE_BYTE_GRAY
        }

        "requested widths 800 and 8000 give matching sizes" {
            decode(DrawingPngWriter.write(drawingOf(), 800).bytes).width shouldBe 800
            val big = decode(DrawingPngWriter.write(drawingOf(), 8000).bytes)
            big.width shouldBe 8000
            big.height shouldBe 4000
        }

        "visible line is dark, background white, page corner white" {
            val img = decode(DrawingPngWriter.write(drawingOf(), 2000).bytes)
            val px = 2000 / 200.0
            dark(img, (60 * px).toInt(), (30 * px).toInt()) shouldBe true
            img.raster.getSample(0, 0, 0) shouldBe 255
            img.raster.getSample((60 * px).toInt(), (45 * px).toInt(), 0) shouldBe 255
        }

        "frame corner is dark" {
            val img = decode(DrawingPngWriter.write(drawingOf(frame = FrameRect(20.0, 10.0, 170.0, 80.0)), 2000).bytes)
            val px = 10.0
            var found = false
            for (dx in -3..3) {
                for (dy in -3..3) {
                    if (dark(img, (20 * px).toInt() + dx, (10 * px).toInt() + dy)) {
                        found =
                            true
                    }
                }
            }
            found shouldBe true
            img.raster.getSample(0, 0, 0) shouldBe 255
        }

        "hidden line is dashed at the default width and still visible at the minimum width" {
            fun darkShare(width: Int): Double {
                val img = decode(DrawingPngWriter.write(drawingOf(), width).bytes)
                val px = width / 200.0
                val y = (60 * px).toInt()
                var count = 0
                var total = 0
                for (x in (12 * px).toInt()..(108 * px).toInt()) {
                    total++
                    if ((y - 1..y + 1).any { dark(img, x, it) }) count++
                }
                return count.toDouble() / total
            }
            val atMin = darkShare(800)
            (atMin > 0.0) shouldBe true
            val atDefault = darkShare(3600)
            (atDefault > 0.3 && atDefault < 0.95) shouldBe true
        }

        "deterministic and different widths differ" {
            val a = DrawingPngWriter.write(drawingOf(), 1000).bytes
            val b = DrawingPngWriter.write(drawingOf(), 1000).bytes
            a.contentEquals(b) shouldBe true
            decode(DrawingPngWriter.write(drawingOf(), 1200).bytes).width shouldBe 1200
        }

        "container: signature, IEND, no metadata chunks" {
            val bytes = DrawingPngWriter.write(drawingOf(), 800).bytes
            bytes.copyOfRange(0, 8).toList() shouldBe
                listOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).map { it.toByte() }
            String(bytes, bytes.size - 8, 4, Charsets.US_ASCII) shouldBe "IEND"
            val types = mutableListOf<String>()
            var i = 8
            while (i + 8 <= bytes.size) {
                val len =
                    ((bytes[i].toInt() and 255) shl 24) or ((bytes[i + 1].toInt() and 255) shl 16) or
                        ((bytes[i + 2].toInt() and 255) shl 8) or (bytes[i + 3].toInt() and 255)
                types += String(bytes, i + 4, 4, Charsets.US_ASCII)
                i += 12 + len
            }
            types.first() shouldBe "IHDR"
            for (bad in listOf("tIME", "tEXt", "iTXt", "zTXt")) types.contains(bad) shouldBe false
        }

        "limits throw IllegalArgumentException before allocating" {
            shouldThrow<IllegalArgumentException> { DrawingPngWriter.write(drawingOf(), 799) }
            shouldThrow<IllegalArgumentException> { DrawingPngWriter.write(drawingOf(), 8001) }
            // 1 mm x 20000 mm at width 800 would be 800 x 16 000 000 pixels.
            val tall = shouldThrow<IllegalArgumentException> { DrawingPngWriter.write(drawingOf(1.0, 20000.0), 800) }
            tall.message!! shouldContain "PNG width"
            // 8000 x 8001 > 64 MP.
            val over = shouldThrow<IllegalArgumentException> { DrawingPngWriter.write(drawingOf(1000.0, 1001.0), 8000) }
            over.message!! shouldContain "PNG width"
            shouldThrow<IllegalArgumentException> { DrawingPngWriter.write(drawingOf(), 800, maxBytes = 1) }
            shouldThrow<IllegalArgumentException> { DrawingPngWriter.write(drawingOf(Double.NaN, 100.0), 800) }
            shouldThrow<IllegalArgumentException> { DrawingPngWriter.write(drawingOf(0.0, 100.0), 800) }
        }

        "text does not crash headless and the font fallback is reported through warnings" {
            val tb =
                TitleBlockLayout(
                    FrameRect(100.0, 70.0, 90.0, 20.0),
                    listOf(doubleArrayOf(100.0, 80.0, 190.0, 80.0)),
                    listOf(TitleBlockTextItem("t", 102.0, 78.0, 5.0, "Part \u00e4\u2603 HHHH", true)),
                    listOf(doubleArrayOf(105.0, 85.0, 110.0, 85.0, 110.0, 88.0)),
                    listOf(true),
                    ProjectionMethod.FIRST_ANGLE,
                )
            val dim =
                PlacedDimension(
                    "front",
                    false,
                    12.0,
                    listOf(doubleArrayOf(150.0, 10.0, 150.0, 30.0)),
                    doubleArrayOf(150.0, 10.0, 150.0, 30.0),
                    listOf(doubleArrayOf(150.0, 10.0, 149.5, 13.0, 150.5, 13.0)),
                    DimensionTextItem(148.0, 25.0, 4.0, "HHHHHH", -90.0),
                )
            val r = DrawingPngWriter.write(drawingOf(titleBlock = tb, dimensions = listOf(dim)), 2000)
            val img = decode(r.bytes)
            img.width shouldBe 2000
            var darkCount = 0
            for (x in 1000 until 1900) for (y in 700 until 800) if (dark(img, x, y)) darkCount++
            if (r.warnings.none { it.contains("no usable font") }) darkCount shouldBeGreaterThan 20
        }
    })
