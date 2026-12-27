package dev.kstep.render.drawing

/**
 * Text widths and line breaking of the parts list (ADR-0215). ASCII 32..126 use the shared Helvetica table of
 * [TitleBlockText], U+00A0..U+00FF the Helvetica Latin-1 widths (checked against the Adobe AFM), everything else one em.
 * A line with unmeasured characters is only filled up to [UNMEASURED_FILL] of the usable width.
 */
internal object PartsListText {
    const val UNMEASURED_FILL: Double = 0.85
    const val ELLIPSIS: String = "..."

    // Helvetica advance widths for U+00A0..U+00FF, index = code point - 0xA0.
    private val LATIN1: IntArray =
        intArrayOf(
            278,
            333,
            556,
            556,
            556,
            556,
            260,
            556,
            333,
            737,
            370,
            556,
            584,
            333,
            737,
            333,
            400,
            584,
            333,
            333,
            333,
            556,
            537,
            278,
            333,
            333,
            365,
            556,
            834,
            834,
            834,
            611,
            667,
            667,
            667,
            667,
            667,
            667,
            1000,
            722,
            667,
            667,
            667,
            667,
            278,
            278,
            278,
            278,
            722,
            722,
            778,
            778,
            778,
            778,
            778,
            584,
            778,
            722,
            722,
            722,
            722,
            667,
            667,
            611,
            556,
            556,
            556,
            556,
            556,
            556,
            889,
            500,
            556,
            556,
            556,
            556,
            278,
            278,
            278,
            278,
            556,
            556,
            556,
            556,
            556,
            556,
            556,
            584,
            611,
            556,
            556,
            556,
            556,
            500,
            556,
            500,
        )

    private fun advance(codePoint: Int): Int =
        when (codePoint) {
            in 32..126 -> TitleBlockText.advance(codePoint)
            in 0xA0..0xFF -> LATIN1[codePoint - 0xA0]
            else -> 1000
        }

    private fun measured(codePoint: Int): Boolean = codePoint in 32..126 || codePoint in 0xA0..0xFF

    fun widthMm(
        text: String,
        fontMm: Double,
    ): Double {
        var sum = 0L
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            sum += advance(cp)
            i += Character.charCount(cp)
        }
        return sum / 1000.0 * fontMm
    }

    /** True when every character has a known width. */
    fun isMeasured(text: String): Boolean = text.codePoints().allMatch { measured(it) }

    /** The width [text] may take of [usableMm]: all of it, or less when a character has no known width. */
    fun budgetMm(
        text: String,
        usableMm: Double,
    ): Double = if (isMeasured(text)) usableMm else UNMEASURED_FILL * usableMm

    private fun isBreakAfter(cp: Int): Boolean =
        cp == ' '.code || cp == '-'.code || cp == '_'.code || cp == '.'.code || cp == '/'.code

    /**
     * Breaks [text] into lines of at most [usableMm] (less for unmeasured text): after a space, `-`, `_`, `.` or `/`,
     * else at a code point boundary. A space at a break is dropped. Linear in the length of the text.
     */
    fun wrap(
        text: String,
        usableMm: Double,
        fontMm: Double,
    ): List<String> {
        val cps = text.codePoints().toArray()
        val lines = ArrayList<String>()
        var start = 0
        while (start < cps.size) {
            var sum = 0L
            var known = true
            var breakAt = -1
            var i = start
            while (i < cps.size) {
                val cp = cps[i]
                sum += advance(cp)
                known = known && measured(cp)
                val limit = if (known) usableMm else UNMEASURED_FILL * usableMm
                // A space at the end of a line is not drawn, so it never forces a break.
                if (cp != ' '.code && sum / 1000.0 * fontMm > limit) break
                if (isBreakAfter(cp)) breakAt = i + 1
                i++
            }
            var end =
                when {
                    i >= cps.size -> cps.size
                    breakAt > start -> breakAt
                    else -> i
                }
            // Always make progress, even when a single character is wider than the column.
            if (end <= start) end = start + 1
            val line = String(cps, start, end - start).trimEnd()
            if (line.isNotEmpty()) lines += line
            start = end
            while (start < cps.size && cps[start] == ' '.code) start++
        }
        return lines
    }

    /** [line] shortened at a code point boundary so that it ends in `...` and still fits. */
    fun ellipsize(
        line: String,
        usableMm: Double,
        fontMm: Double,
    ): String {
        val cps = line.codePoints().toArray()
        var n = cps.size
        while (n > 0) {
            val candidate = String(cps, 0, n).trimEnd() + ELLIPSIS
            if (widthMm(candidate, fontMm) <= budgetMm(candidate, usableMm)) return candidate
            n--
        }
        return ELLIPSIS
    }
}
