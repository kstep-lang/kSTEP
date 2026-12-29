package dev.kstep.render.png

import dev.kstep.geometry.drawing.LineKind
import dev.kstep.render.RenderLimits
import dev.kstep.render.drawing.CenterLines
import dev.kstep.render.drawing.CuttingPlaneMarks
import dev.kstep.render.drawing.DimensionTextItem
import dev.kstep.render.drawing.LaidOutDrawing
import dev.kstep.render.drawing.OverallDimensions
import dev.kstep.render.drawing.PlacedDimension
import dev.kstep.render.drawing.SectionHatching
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.AffineTransform
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageOutputStream

/** The PNG bytes of a drawing and the warnings of the writer (never containing user text). */
class DrawingPngResult(
    val bytes: ByteArray,
    val warnings: List<String>,
)

/**
 * Writes a [LaidOutDrawing] as an 8-bit greyscale PNG (ADR-0181) with `java.awt` in headless mode: the sheet in
 * millimetres is scaled to [RenderLimits.DRAWING_PNG_DEFAULT_WIDTH] pixels (or the requested width), strokes keep the
 * SVG widths in millimetres but never get thinner than [MIN_STROKE_PX] pixels. The element order mirrors the SVG
 * writer. No metadata chunk (no timestamp) is written, so the bytes are deterministic for one JVM and platform.
 */
object DrawingPngWriter {
    private const val MIN_STROKE_PX = 1.5
    private const val VISIBLE_W = 0.5
    private const val HIDDEN_W = 0.25
    private const val FRAME_W = 0.7
    private const val TB_LINE_W = 0.35
    private val HIDDEN_DASH = floatArrayOf(3f, 0.75f)
    private val CHAIN_DASH: FloatArray =
        CuttingPlaneMarks.CHAIN_DASH_SVG
            .split(' ')
            .map { it.toFloat() }
            .toFloatArray()
    private const val FONT_WARNING = "PNG text omitted: no usable font in this JVM"
    private const val GLYPH_WARNING = "PNG text: some characters have no glyph and were replaced by ?"

    init {
        // Before the first AWT class loads in this JVM (the workers pass it as well).
        if (System.getProperty("java.awt.headless") == null) System.setProperty("java.awt.headless", "true")
    }

    /**
     * True when the font of this JVM has a glyph for every character of [text]; true without any font (ADR-0215).
     * A private use character is never shown: its glyph depends on the machine (Windows fonts claim some).
     */
    fun canShow(text: String): Boolean =
        try {
            val font = Font(Font.SANS_SERIF, Font.PLAIN, 1)
            text.codePoints().noneMatch { Character.getType(it) == Character.PRIVATE_USE.toInt() } &&
                (!font.canDisplay('A') || text.codePoints().allMatch { it >= 0x20 && font.canDisplay(it) })
        } catch (e: Exception) {
            true
        } catch (e: LinkageError) {
            true
        } catch (e: InternalError) {
            true
        }

    /** The pixel size of the PNG for [widthPx]; validates the width, the size and the pixel caps (before any allocation). */
    internal fun pixelSize(
        drawing: LaidOutDrawing,
        widthPx: Int,
    ): Pair<Int, Int> {
        require(widthPx in RenderLimits.DRAWING_PNG_MIN_WIDTH..RenderLimits.DRAWING_PNG_MAX_WIDTH) {
            "PNG width must be ${RenderLimits.DRAWING_PNG_MIN_WIDTH}..${RenderLimits.DRAWING_PNG_MAX_WIDTH} pixels"
        }
        require(
            drawing.widthMm.isFinite() && drawing.heightMm.isFinite() && drawing.widthMm > 0 && drawing.heightMm > 0,
        ) {
            "invalid drawing size"
        }
        val h = Math.round(widthPx.toDouble() * drawing.heightMm / drawing.widthMm)
        require(h <= RenderLimits.DRAWING_MAX_PNG_DIMENSION) {
            "PNG would be $widthPx x $h pixels, over ${RenderLimits.DRAWING_MAX_PNG_DIMENSION} per side: " +
                "lower the PNG width"
        }
        val heightPx = maxOf(1L, h).toInt()
        require(widthPx.toLong() * heightPx <= RenderLimits.DRAWING_MAX_PNG_PIXELS) {
            "PNG would be $widthPx x $heightPx pixels, over ${RenderLimits.DRAWING_MAX_PNG_PIXELS} in total: " +
                "lower the PNG width"
        }
        return widthPx to heightPx
    }

    fun write(
        drawing: LaidOutDrawing,
        widthPx: Int = RenderLimits.DRAWING_PNG_DEFAULT_WIDTH,
        maxBytes: Int = RenderLimits.DRAWING_MAX_PNG_BYTES,
    ): DrawingPngResult {
        require(maxBytes > 0) { "maxBytes must be > 0" }
        val (w, h) = pixelSize(drawing, widthPx)
        val pxPerMm = w / drawing.widthMm
        val img = BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY)
        val g = img.createGraphics()
        val painter = Painter(g, pxPerMm)
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, w, h)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.scale(pxPerMm, pxPerMm)
            g.color = Color.BLACK
            paint(drawing, painter)
        } finally {
            g.dispose()
        }
        val warnings = ArrayList<String>()
        if (painter.fontUnavailable) warnings.add(FONT_WARNING)
        if (painter.replacedGlyphs) warnings.add(GLYPH_WARNING)
        return DrawingPngResult(encode(img, maxBytes), warnings)
    }

    private fun paint(
        d: LaidOutDrawing,
        p: Painter,
    ) {
        d.frame?.let { p.rect(it.x, it.y, it.w, it.h, FRAME_W) }
        d.titleBlock?.let { tb ->
            p.rect(tb.rect.x, tb.rect.y, tb.rect.w, tb.rect.h, FRAME_W)
            for (l in tb.lines) p.line(l[0], l[1], l[2], l[3], TB_LINE_W)
            tb.symbol.forEachIndexed { k, pts ->
                p.polyline(pts, tb.symbolClosed[k], TB_LINE_W)
            }
            for (t in tb.texts) p.text(t.x, t.y, t.fontSizeMm, t.text)
        }
        d.partsList?.let { list ->
            p.rect(list.rect.x, list.rect.y, list.rect.w, list.rect.h, FRAME_W)
            for (l in list.lines) p.line(l[0], l[1], l[2], l[3], TB_LINE_W)
            for (t in list.texts) p.text(t.x, t.y, t.fontSizeMm, t.text, maxWidthMm = t.maxWidthMm)
        }
        for (v in d.views) {
            view(p, v.projected.polylines, v.offsetX, v.offsetY, v.scale)
        }
        for (plane in d.cuttingPlanes) {
            plane.chain?.let { p.line(it[0], it[1], it[2], it[3], CuttingPlaneMarks.CHAIN_W, CHAIN_DASH) }
            for (e in plane.thickEnds) p.line(e[0], e[1], e[2], e[3], CuttingPlaneMarks.THICK_W)
            for (a in plane.arrows) p.triangle(a)
            for (t in plane.letters) p.text(t)
        }
        for (s in d.sections) {
            for (h in s.hatch) p.line(h[0], h[1], h[2], h[3], SectionHatching.LINE_W)
            view(p, s.projected.polylines, s.offsetX, s.offsetY, s.scale)
            p.text(s.label)
        }
        for (c in d.centerlines) {
            for (l in c.segments) p.line(l[0], l[1], l[2], l[3], CenterLines.LINE_W, CHAIN_DASH)
        }
        for (c in d.centerlines) {
            for (l in c.solidSegments) p.line(l[0], l[1], l[2], l[3], CenterLines.LINE_W)
        }
        for (dim in d.dimensions) dimension(p, dim)
    }

    private fun view(
        p: Painter,
        polylines: List<dev.kstep.geometry.drawing.ProjectedPolyline>,
        offsetX: Double,
        offsetY: Double,
        scale: Double,
    ) {
        for (kind in listOf(LineKind.HIDDEN, LineKind.VISIBLE)) {
            for (pl in polylines) {
                if (pl.kind != kind) continue
                val xy = pl.xy
                val pts = DoubleArray(xy.size)
                var i = 0
                while (i + 1 < xy.size) {
                    pts[i] = offsetX + scale * xy[i]
                    pts[i + 1] = offsetY - scale * xy[i + 1]
                    i += 2
                }
                if (kind == LineKind.HIDDEN) {
                    p.polyline(pts, false, HIDDEN_W, HIDDEN_DASH)
                } else {
                    p.polyline(pts, false, VISIBLE_W)
                }
            }
        }
    }

    private fun dimension(
        p: Painter,
        d: PlacedDimension,
    ) {
        for (l in d.extensionLines + listOf(d.dimensionLine)) p.line(l[0], l[1], l[2], l[3], OverallDimensions.LINE_W)
        for (a in d.arrows) p.triangle(a)
        p.text(d.text)
    }

    private fun encode(
        img: BufferedImage,
        maxBytes: Int,
    ): ByteArray {
        val sink = BoundedOutput(maxBytes)
        val writer =
            ImageIO.getImageWritersByFormatName("png").asSequence().firstOrNull()
                ?: throw IllegalStateException("no PNG writer available in this JVM")
        try {
            MemoryCacheImageOutputStream(sink).use { out ->
                writer.output = out
                // Raw image, no metadata: no tIME, no text chunks.
                writer.write(null, IIOImage(img, null, null), writer.defaultWriteParam)
                out.flush()
            }
        } catch (e: IOException) {
            val cause = generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is TooLarge }
            if (cause != null) throw IllegalArgumentException("drawing PNG exceeds the $maxBytes byte limit")
            throw e
        } finally {
            writer.dispose()
        }
        return sink.toByteArray()
    }

    private class TooLarge : IOException("too large")

    private class BoundedOutput(
        private val max: Int,
    ) : OutputStream() {
        private val buf = ByteArrayOutputStream()

        override fun write(b: Int) {
            if (buf.size() + 1L > max) throw TooLarge()
            buf.write(b)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            if (buf.size().toLong() + len > max) throw TooLarge()
            buf.write(b, off, len)
        }

        fun toByteArray(): ByteArray = buf.toByteArray()
    }

    /** Draws in millimetres on a graphics context already scaled by [pxPerMm]. */
    private class Painter(
        private val g: Graphics2D,
        private val pxPerMm: Double,
    ) {
        var fontUnavailable = false
        var replacedGlyphs = false
        private var fontChecked = false
        private var baseFont: Font? = null

        private fun stroke(
            widthMm: Double,
            dash: FloatArray?,
        ): BasicStroke {
            val w = maxOf(widthMm, MIN_STROKE_PX / pxPerMm).toFloat()
            return if (dash == null) {
                BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            } else {
                require(dash.isNotEmpty() && dash.all { it > 0f }) { "invalid dash pattern" }
                BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, dash, 0f)
            }
        }

        private fun draw(
            shape: Shape,
            widthMm: Double,
            dash: FloatArray?,
        ) {
            g.stroke = stroke(widthMm, dash)
            g.draw(shape)
        }

        fun line(
            x1: Double,
            y1: Double,
            x2: Double,
            y2: Double,
            widthMm: Double,
            dash: FloatArray? = null,
        ) {
            require(x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite()) { "non-finite coordinate" }
            draw(Line2D.Double(x1, y1, x2, y2), widthMm, dash)
        }

        fun rect(
            x: Double,
            y: Double,
            w: Double,
            h: Double,
            widthMm: Double,
        ) {
            require(x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite()) { "non-finite coordinate" }
            draw(Rectangle2D.Double(x, y, w, h), widthMm, null)
        }

        fun polyline(
            xy: DoubleArray,
            closed: Boolean,
            widthMm: Double,
            dash: FloatArray? = null,
        ) {
            if (xy.size < 4) return
            val path = Path2D.Double()
            var i = 0
            while (i + 1 < xy.size) {
                require(xy[i].isFinite() && xy[i + 1].isFinite()) { "non-finite coordinate" }
                if (i == 0) path.moveTo(xy[i], xy[i + 1]) else path.lineTo(xy[i], xy[i + 1])
                i += 2
            }
            if (closed) path.closePath()
            draw(path, widthMm, dash)
        }

        fun triangle(a: DoubleArray) {
            require(a.all { it.isFinite() }) { "non-finite coordinate" }
            val path = Path2D.Double()
            path.moveTo(a[0], a[1])
            path.lineTo(a[2], a[3])
            path.lineTo(a[4], a[5])
            path.closePath()
            g.fill(path)
        }

        private fun font(): Font? {
            if (!fontChecked) {
                fontChecked = true
                try {
                    val f = Font(Font.SANS_SERIF, Font.PLAIN, 1)
                    g.font = f.deriveFont(2f)
                    g.fontMetrics.stringWidth("A")
                    if (!f.canDisplay('A')) throw IllegalStateException("no glyphs")
                    baseFont = f
                } catch (e: Exception) {
                    fontUnavailable = true
                } catch (e: LinkageError) {
                    fontUnavailable = true
                } catch (e: InternalError) {
                    fontUnavailable = true
                }
            }
            return baseFont
        }

        fun text(t: DimensionTextItem) = text(t.x, t.y, t.fontSizeMm, t.text, t.rotationDeg)

        fun text(
            x: Double,
            y: Double,
            fontSizeMm: Double,
            value: String,
            rotationDeg: Double = 0.0,
            maxWidthMm: Double? = null,
        ) {
            require(x.isFinite() && y.isFinite() && fontSizeMm.isFinite() && fontSizeMm > 0) {
                "invalid text item"
            }
            val base = font() ?: return
            val f = base.deriveFont(fontSizeMm.toFloat())
            val sb = StringBuilder()
            var i = 0
            while (i < value.length) {
                val cp = value.codePointAt(i)
                i += Character.charCount(cp)
                if (cp < 0x20 || !f.canDisplay(cp)) {
                    replacedGlyphs = true
                    sb.append('?')
                } else {
                    sb.appendCodePoint(cp)
                }
            }
            val saved = g.transform
            try {
                g.font = f
                if (rotationDeg != 0.0) g.transform(AffineTransform.getRotateInstance(-Math.PI / 2, x, y))
                val shown = sb.toString()
                val width = if (maxWidthMm == null) 0.0 else f.getStringBounds(shown, g.fontRenderContext).width
                if (maxWidthMm != null && width > maxWidthMm) {
                    g.translate(x, y)
                    g.scale(maxWidthMm / width, 1.0)
                    g.drawString(shown, 0f, 0f)
                } else {
                    g.drawString(shown, x.toFloat(), y.toFloat())
                }
            } catch (e: Exception) {
                fontUnavailable = true
            } finally {
                g.transform = saved
            }
        }
    }
}
