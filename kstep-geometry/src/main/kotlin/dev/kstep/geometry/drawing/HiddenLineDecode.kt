package dev.kstep.geometry.drawing

/**
 * Decodes the return layout of `OcctBridge.nativeHiddenLineViews`:
 * `[viewCount, per view: polylineCount, per polyline: kind (0 visible / 1 hidden), pointCount, x0, y0, ...]`.
 *
 * OCCT-free so it can be tested against hand-built arrays. Every count is validated (finite, integral, in range)
 * before it is used in any size arithmetic.
 *
 * @throws IllegalStateException if [raw] is malformed.
 */
internal fun decodeHiddenLineViews(
    raw: DoubleArray,
    views: List<ViewDirection>,
): List<ProjectedView> {
    var pos = 0

    fun nextCount(
        what: String,
        max: Long,
    ): Int {
        check(pos < raw.size) { "hidden-line payload truncated before $what" }
        val v = raw[pos++]
        check(v.isFinite() && v >= 0.0 && v == Math.floor(v) && v <= max.toDouble()) {
            "malformed $what in hidden-line payload: $v"
        }
        return v.toInt()
    }

    val viewCount = nextCount("view count", DrawingLimits.MAX_DRAWING_VIEWS.toLong())
    check(viewCount == views.size) { "hidden-line payload has $viewCount views, expected ${views.size}" }
    var totalPoints = 0L
    val out = ArrayList<ProjectedView>(viewCount)
    for (v in 0 until viewCount) {
        val polylineCount = nextCount("polyline count", DrawingLimits.MAX_DRAWING_POINTS.toLong())
        val lines = ArrayList<ProjectedPolyline>(polylineCount)
        for (p in 0 until polylineCount) {
            val kindValue = nextCount("line kind", 1)
            val pointCount = nextCount("point count", DrawingLimits.MAX_DRAWING_POINTS.toLong())
            check(pointCount >= 2) { "polyline with fewer than two points in hidden-line payload" }
            totalPoints += pointCount
            check(totalPoints <= DrawingLimits.MAX_DRAWING_POINTS) { "hidden-line payload exceeds the point cap" }
            val needed = pointCount * 2
            check(raw.size - pos >= needed) { "hidden-line payload truncated inside a polyline" }
            val xy = raw.copyOfRange(pos, pos + needed)
            pos += needed
            check(xy.all { it.isFinite() }) { "non-finite coordinate in hidden-line payload" }
            lines += ProjectedPolyline(if (kindValue == 0) LineKind.VISIBLE else LineKind.HIDDEN, xy)
        }
        out += ProjectedView(views[v], lines)
    }
    check(pos == raw.size) { "hidden-line payload has ${raw.size - pos} trailing values" }
    return out
}
