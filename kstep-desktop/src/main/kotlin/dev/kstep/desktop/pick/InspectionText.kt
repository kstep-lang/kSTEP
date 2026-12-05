package dev.kstep.desktop.pick

import dev.kstep.desktop.model.PartInfo
import dev.kstep.render.raster.RasterAlpha
import dev.kstep.viewer.ui.TriangleAlpha
import java.util.Locale
import kotlin.math.abs

/** Text of the inspection panel. Locale-independent: always a dot and two decimals. */
object InspectionText {
    private const val THOUSANDS_SEPARATOR = ','

    fun number(v: Double): String {
        val text = String.format(Locale.ROOT, "%.2f", v)
        // no "-0.00"
        return if (text == "-0.00") "0.00" else text
    }

    /** `W x D x H mm` of the part's bounding box. */
    fun size(p: PartInfo): String =
        (0 until 3).joinToString(" × ") { number(abs(p.bboxMax[it] - p.bboxMin[it])) } + " mm"

    /** `W x D x H mm` of a box given by its corners. */
    fun size(
        min: DoubleArray,
        max: DoubleArray,
    ): String = (0 until 3).joinToString(" × ") { number(abs(max[it] - min[it])) } + " mm"

    /**
     * The "Opacity" line of the inspector for a part with STEP colour opacity [alpha], or `null` for an opaque part
     * (no line). Adds what the canvas shows instead when a floor of [TriangleAlpha] raises the value (ADR-0106).
     * [manual] is the [PartMode] code, [sliderByte] the opacity of manually transparent parts.
     */
    fun stepOpacity(
        alpha: Double,
        manual: Byte,
        selected: Boolean,
        sliderByte: Int,
    ): String? {
        if (!RasterAlpha.isTranslucent(alpha)) return null
        val percent = Math.round(alpha * 100.0)
        val value = if (alpha > 0.0 && percent == 0L) "< 1 %" else "$percent %"
        val byte = RasterAlpha.byteOf(alpha)
        val shown =
            when {
                manual == PartMode.VISIBLE && selected && byte < TriangleAlpha.SELECT_FLOOR ->
                    " · shown at ${percentOf(TriangleAlpha.SELECT_FLOOR)} % while selected"
                manual == PartMode.VISIBLE && !selected && byte < TriangleAlpha.FLOOR ->
                    " · shown at ${percentOf(TriangleAlpha.FLOOR)} %"
                manual == PartMode.TRANSPARENT && minOf(byte, sliderByte) < TriangleAlpha.FLOOR ->
                    " · shown at ${percentOf(TriangleAlpha.FLOOR)} %"
                else -> ""
            }
        return "$value (STEP colour)$shown"
    }

    private fun percentOf(byte: Int): Long = Math.round(byte * 100.0 / RasterAlpha.OPAQUE)

    fun point(v: DoubleArray): String = v.joinToString(", ", "(", ")") { number(it) } + " mm"

    /** Triangle count with a comma as thousands separator. */
    fun triangles(n: Int): String = triangles(n.toLong())

    fun triangles(n: Long): String {
        val digits = n.toString()
        val sb = StringBuilder()
        for ((i, ch) in digits.withIndex()) {
            if (i > 0 &&
                (digits.length - i) % 3 == 0 &&
                ch != '-' &&
                digits[i - 1] != '-'
            ) {
                sb.append(THOUSANDS_SEPARATOR)
            }
            sb.append(ch)
        }
        return sb.toString()
    }
}
