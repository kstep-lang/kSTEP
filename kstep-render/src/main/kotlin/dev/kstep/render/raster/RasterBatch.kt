package dev.kstep.render.raster

/**
 * Reusable struct-of-arrays triangle list for [DepthRasterizer] (ADR-0105). Triangles are added back to front (the
 * painter order of `MeshProjection.project`), then [finish] normalizes the depths. The arrays grow by doubling and are
 * kept by [clear], so a caller that reuses one batch does not allocate per frame in steady state. Not thread safe.
 */
class RasterBatch(
    initialCapacity: Int = DEFAULT_CAPACITY,
) {
    /** Number of triangles accepted since the last [clear]. */
    var count: Int = 0
        private set

    private var capacity = initialCapacity.coerceAtLeast(1)

    /** 6 values per triangle (ax, ay, bx, by, cx, cy) in output pixel space. */
    internal var xy = FloatArray(capacity * 6)

    /** 3 values per triangle, normalized to 0..1 by [finish]; larger is farther. */
    internal var z = FloatArray(capacity * 3)
    private var rawZ = DoubleArray(capacity * 3)

    /** 3 NON-premultiplied ARGB values per triangle; flat shading uses three equal values. */
    internal var argb = IntArray(capacity * 3)
    internal var translucent = BooleanArray(capacity)

    /** Source index per triangle (diagnostics and the picking consistency test), `-1` if unknown. */
    internal var id = IntArray(capacity)

    /** Marking bits per triangle (see [add]); 0 draws the triangle without any marking. */
    internal var pattern = ByteArray(capacity)

    /** Colour of the edge lines of a marked triangle (opaque RGB, the alpha byte is ignored). */
    internal var lineArgb = IntArray(capacity)

    fun clear() {
        count = 0
    }

    /**
     * Appends one triangle. `rawA/B/C` are eye depths (`ProjectedTriangle.az/bz/cz`). Triangles with a non-finite
     * coordinate or depth are silently skipped: nothing may throw in a draw phase.
     *
     * [pattern] marks a triangle without relying on colour (the section caps, ADR-0155): [PATTERN_HATCH] draws diagonal
     * stripes, [PATTERN_EDGE_AB], [PATTERN_EDGE_BC] and [PATTERN_EDGE_CA] draw a line in [lineArgb] along that edge.
     * The sizes come from [DepthRasterizer.render]; 0 (the default) changes nothing.
     */
    fun add(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        cx: Float,
        cy: Float,
        rawA: Double,
        rawB: Double,
        rawC: Double,
        argbA: Int,
        argbB: Int,
        argbC: Int,
        translucent: Boolean,
        id: Int = -1,
        pattern: Int = 0,
        lineArgb: Int = 0,
    ) {
        if (!(ax.isFinite() && ay.isFinite() && bx.isFinite())) return
        if (!(by.isFinite() && cx.isFinite() && cy.isFinite())) return
        if (!(rawA.isFinite() && rawB.isFinite() && rawC.isFinite())) return
        if (count == capacity) grow()
        val p = count * 6
        xy[p] = ax
        xy[p + 1] = ay
        xy[p + 2] = bx
        xy[p + 3] = by
        xy[p + 4] = cx
        xy[p + 5] = cy
        val q = count * 3
        rawZ[q] = rawA
        rawZ[q + 1] = rawB
        rawZ[q + 2] = rawC
        argb[q] = argbA
        argb[q + 1] = argbB
        argb[q + 2] = argbC
        this.translucent[count] = translucent
        this.id[count] = id
        this.pattern[count] = pattern.toByte()
        this.lineArgb[count] = lineArgb
        count++
    }

    /** Normalizes the depths to 0..1 over the minimum and maximum of all corners; a constant depth becomes 0.5. */
    fun finish() {
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        for (i in 0 until count * 3) {
            if (rawZ[i] < min) min = rawZ[i]
            if (rawZ[i] > max) max = rawZ[i]
        }
        val range = max - min
        val usable = range > 0.0 && range.isFinite()
        for (i in 0 until count * 3) z[i] = if (usable) ((rawZ[i] - min) / range).toFloat() else FLAT_DEPTH
    }

    private fun grow() {
        capacity *= 2
        xy = xy.copyOf(capacity * 6)
        z = z.copyOf(capacity * 3)
        rawZ = rawZ.copyOf(capacity * 3)
        argb = argb.copyOf(capacity * 3)
        translucent = translucent.copyOf(capacity)
        id = id.copyOf(capacity)
        pattern = pattern.copyOf(capacity)
        lineArgb = lineArgb.copyOf(capacity)
    }

    companion object {
        /** Diagonal stripes over the triangle. */
        const val PATTERN_HATCH = 1

        /** A line along the edge from corner a to corner b. */
        const val PATTERN_EDGE_AB = 2

        /** A line along the edge from corner b to corner c. */
        const val PATTERN_EDGE_BC = 4

        /** A line along the edge from corner c to corner a. */
        const val PATTERN_EDGE_CA = 8

        private const val DEFAULT_CAPACITY = 1024
        private const val FLAT_DEPTH = 0.5f
    }
}
