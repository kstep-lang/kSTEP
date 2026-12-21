package dev.kstep.geometry.drawing

/** Whether a projected line is visible or hidden behind material. */
enum class LineKind { VISIBLE, HIDDEN }

/** One projected polyline; [xy] holds x/y pairs in the view's own coordinates (mm), at least two points. */
class ProjectedPolyline(
    val kind: LineKind,
    val xy: DoubleArray,
) {
    init {
        require(xy.size >= 4 && xy.size % 2 == 0) { "a polyline needs at least two points, got ${xy.size / 2.0}" }
        require(xy.all { it.isFinite() }) { "polyline coordinates must be finite" }
    }

    val pointCount: Int get() = xy.size / 2
}

/** The lines of one view in view coordinates (x right, y up, mm). */
class ProjectedView(
    val direction: ViewDirection,
    val polylines: List<ProjectedPolyline>,
) {
    val minX: Double
    val maxX: Double
    val minY: Double
    val maxY: Double

    init {
        var loX = Double.POSITIVE_INFINITY
        var hiX = Double.NEGATIVE_INFINITY
        var loY = Double.POSITIVE_INFINITY
        var hiY = Double.NEGATIVE_INFINITY
        for (p in polylines) {
            var i = 0
            while (i < p.xy.size) {
                loX = minOf(loX, p.xy[i])
                hiX = maxOf(hiX, p.xy[i])
                loY = minOf(loY, p.xy[i + 1])
                hiY = maxOf(hiY, p.xy[i + 1])
                i += 2
            }
        }
        minX = loX
        maxX = hiX
        minY = loY
        maxY = hiY
    }

    val isEmpty: Boolean get() = polylines.isEmpty()
    val visibleCount: Int get() = polylines.count { it.kind == LineKind.VISIBLE }
    val hiddenCount: Int get() = polylines.count { it.kind == LineKind.HIDDEN }
}
