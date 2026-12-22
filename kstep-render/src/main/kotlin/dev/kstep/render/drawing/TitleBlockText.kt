package dev.kstep.render.drawing

/**
 * Text handling of the title block (ADR-0171 D7): sanitising and a deterministic fit into a cell width. Widths come
 * from one table (Helvetica advance widths of ASCII 32..126 in 1/1000 em, see the ADR for the verification state) and
 * 1.0 em for everything else, so SVG and PDF fit the same text the same way.
 */
object TitleBlockText {
    const val ELLIPSIS: String = "..."

    // Helvetica advance widths for code points 32..126, index = code point - 32.
    private val ADVANCE: IntArray =
        intArrayOf(
            278,
            278,
            355,
            556,
            556,
            889,
            667,
            191,
            333,
            333,
            389,
            584,
            278,
            333,
            278,
            278,
            556,
            556,
            556,
            556,
            556,
            556,
            556,
            556,
            556,
            556,
            278,
            278,
            584,
            584,
            584,
            556,
            1015,
            667,
            667,
            722,
            722,
            667,
            611,
            778,
            722,
            278,
            500,
            667,
            556,
            833,
            722,
            778,
            667,
            778,
            722,
            667,
            611,
            722,
            667,
            944,
            667,
            667,
            611,
            278,
            278,
            278,
            469,
            556,
            333,
            556,
            556,
            500,
            556,
            556,
            278,
            556,
            556,
            222,
            222,
            500,
            222,
            833,
            556,
            556,
            556,
            556,
            333,
            500,
            278,
            556,
            500,
            722,
            500,
            500,
            500,
            334,
            260,
            334,
            584,
        )

    /** Advance of one code point in 1/1000 em. */
    fun advance(codePoint: Int): Int = if (codePoint in 32..126) ADVANCE[codePoint - 32] else 1000

    fun widthMm(
        text: String,
        fontSizeMm: Double,
    ): Double {
        var sum = 0L
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            sum += advance(cp)
            i += Character.charCount(cp)
        }
        return sum / 1000.0 * fontSizeMm
    }

    /**
     * Replaces ISO control characters, U+2028/U+2029 and unpaired surrogates with a space, collapses runs of spaces and
     * trims.
     */
    fun sanitize(text: String): String {
        val sb = StringBuilder()
        var lastSpace = true
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val bad = Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029 || cp in 0xD800..0xDFFF
            val space = bad || cp == 0x20
            if (space) {
                if (!lastSpace) sb.append(' ')
                lastSpace = true
            } else {
                sb.appendCodePoint(cp)
                lastSpace = false
            }
        }
        return sb.toString().trimEnd()
    }

    /**
     * Sanitises [value] and shortens it (at a code-point boundary, ending in an ASCII `...`) until its width is at most
     * [maxWidthMm]. Returns an empty string when not even the ellipsis fits. Deterministic.
     */
    fun fit(
        value: String,
        maxWidthMm: Double,
        fontSizeMm: Double,
    ): String {
        val clean = sanitize(value)
        if (widthMm(clean, fontSizeMm) <= maxWidthMm) return clean
        val cps = clean.codePoints().toArray()
        var n = cps.size
        while (n > 0) {
            n--
            val candidate = (String(cps, 0, n).trimEnd()) + ELLIPSIS
            if (widthMm(candidate, fontSizeMm) <= maxWidthMm) return candidate
        }
        return if (widthMm(ELLIPSIS, fontSizeMm) <= maxWidthMm) ELLIPSIS else ""
    }
}
