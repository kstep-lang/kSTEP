package dev.kstep.shape

import dev.kstep.geometry.ProfilePoint
import dev.kstep.sketch.SketchCurve
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Test-side readers for the DXF and SVG the writers produce (independent of the writers' own helpers). */
internal object VectorTestSupport {
    class DxfEntity(
        val type: String,
        val values: Map<Int, String>,
    ) {
        val layer: String get() = values.getValue(8)

        fun d(code: Int): Double = values.getValue(code).toDouble()
    }

    /** All (group code, value) pairs; fails on an odd line count or a non-numeric group code. */
    fun pairs(dxf: String): List<Pair<Int, String>> {
        val lines = dxf.split("\r\n")
        require(lines.last().isEmpty()) { "file must end with a line end" }
        val body = lines.dropLast(1)
        require(body.size % 2 == 0) { "odd number of lines" }
        return body.chunked(2).map { (code, value) -> code.trim().toInt() to value }
    }

    /** The entities of the ENTITIES section, in order. */
    fun entities(dxf: String): List<DxfEntity> {
        val all = pairs(dxf)
        val start = all.indexOfFirst { it == (2 to "ENTITIES") }
        val end = all.indexOfLast { it == (0 to "ENDSEC") }
        val result = ArrayList<DxfEntity>()
        var type: String? = null
        var values = LinkedHashMap<Int, String>()
        for ((code, value) in all.subList(start + 1, end)) {
            if (code == 0) {
                type?.let { result += DxfEntity(it, values) }
                type = value
                values = LinkedHashMap()
            } else {
                values[code] = value
            }
        }
        type?.let { result += DxfEntity(it, values) }
        return result
    }

    fun layerTable(dxf: String): List<String> {
        val all = pairs(dxf)
        val result = ArrayList<String>()
        var inLayerTable = false
        var i = 0
        while (i < all.size) {
            val (code, value) = all[i]
            if (code == 2 && value == "LAYER" && all[i - 1] == (0 to "TABLE")) inLayerTable = true
            if (code == 0 && value == "ENDTAB") inLayerTable = false
            if (inLayerTable && code == 0 && value == "LAYER") result += all[i + 1].second
            i++
        }
        return result
    }

    fun pt(
        cx: Double,
        cy: Double,
        r: Double,
        deg: Double,
    ) = ProfilePoint(cx + r * cos(deg * PI / 180.0), cy + r * sin(deg * PI / 180.0))

    fun arc(
        cx: Double,
        cy: Double,
        r: Double,
        fromDeg: Double,
        toDeg: Double,
        ccw: Boolean,
    ) = SketchCurve.Arc(ProfilePoint(cx, cy), pt(cx, cy, r, fromDeg), pt(cx, cy, r, toDeg), r, ccw)

    /** Endpoints of an entity as an unordered pair of points (traversal independent). */
    fun dxfEndpoints(e: DxfEntity): Set<Pair<Long, Long>> {
        fun key(
            x: Double,
            y: Double,
        ) = Math.round(x * 1e5) to Math.round(y * 1e5)
        return when (e.type) {
            "LINE" -> setOf(key(e.d(10), e.d(20)), key(e.d(11), e.d(21)))
            "ARC" -> {
                val r = e.d(40)
                val a = pt(e.d(10), e.d(20), r, e.d(50))
                val b = pt(e.d(10), e.d(20), r, e.d(51))
                setOf(key(a.x, a.y), key(b.x, b.y))
            }
            else -> emptySet()
        }
    }

    fun curveEndpoints(c: SketchCurve): Set<Pair<Long, Long>> {
        fun key(p: ProfilePoint) = Math.round(p.x * 1e5) to Math.round(p.y * 1e5)
        return when (c) {
            is SketchCurve.Line -> setOf(key(c.start), key(c.end))
            is SketchCurve.Arc -> setOf(key(c.start), key(c.end))
            is SketchCurve.Circle -> emptySet()
        }
    }

    /** Parses [svg] with DTDs and external entities disabled. */
    fun parseSvg(svg: String): Document {
        val f = DocumentBuilderFactory.newInstance()
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        f.setFeature("http://xml.org/sax/features/external-general-entities", false)
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        f.isXIncludeAware = false
        f.isExpandEntityReferences = false
        return f.newDocumentBuilder().parse(ByteArrayInputStream(svg.toByteArray(Charsets.UTF_8)))
    }

    fun elements(
        doc: Document,
        tag: String,
    ): List<Element> {
        val nodes = doc.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    class SvgArc(
        val x1: Double,
        val y1: Double,
        val r: Double,
        val large: Int,
        val sweep: Int,
        val x2: Double,
        val y2: Double,
    )

    fun svgArc(path: Element): SvgArc {
        val m =
            Regex(
                "^M (\\S+) (\\S+) A (\\S+) (\\S+) 0 ([01]) ([01]) (\\S+) (\\S+)$",
            ).matchEntire(path.getAttribute("d"))
        requireNotNull(m) { "unexpected path ${path.getAttribute("d")}" }
        val g = m.groupValues
        require(g[3] == g[4])
        return SvgArc(
            g[1].toDouble(),
            g[2].toDouble(),
            g[3].toDouble(),
            g[5].toInt(),
            g[6].toInt(),
            g[7].toDouble(),
            g[8].toDouble(),
        )
    }

    class CentreForm(
        val cx: Double,
        val cy: Double,
        val sweepDeg: Double,
    )

    /** SVG 1.1 implementation notes F.6.5 for rx = ry = r and no rotation. */
    fun centreForm(a: SvgArc): CentreForm {
        val x1p = (a.x1 - a.x2) / 2
        val y1p = (a.y1 - a.y2) / 2
        val d2 = x1p * x1p + y1p * y1p
        val radicand = maxOf(0.0, (a.r * a.r - d2) / d2)
        val coef = (if (a.large != a.sweep) 1.0 else -1.0) * sqrt(radicand)
        val cxp = coef * y1p
        val cyp = -coef * x1p
        val cx = cxp + (a.x1 + a.x2) / 2
        val cy = cyp + (a.y1 + a.y2) / 2
        val t1 = atan2((y1p - cyp) / a.r, (x1p - cxp) / a.r)
        val t2 = atan2((-y1p - cyp) / a.r, (-x1p - cxp) / a.r)
        var dt = (t2 - t1) * 180.0 / PI
        if (a.sweep == 0 && dt > 0) dt -= 360.0
        if (a.sweep == 1 && dt < 0) dt += 360.0
        return CentreForm(cx, cy, dt)
    }

    fun near(
        a: Double,
        b: Double,
        eps: Double = 1e-6,
    ) = abs(a - b) <= eps

    fun dist(
        a: ProfilePoint,
        b: ProfilePoint,
    ) = hypot(a.x - b.x, a.y - b.y)
}
