package dev.kstep.render.raster

import dev.kstep.render.RenderLimits
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private val logger = KotlinLogging.logger {}

/** What one [DepthRasterizer.render] call did (diagnostics and the memory-bound test). */
data class RasterStats(
    val bands: Int,
    val bandRows: Int,
    val peakSamplesPerWorker: Int,
)

/**
 * Sizes of the marking of [RasterBatch.pattern] in OUTPUT pixels (the sample count is applied by the rasterizer): a
 * stripe of [stripe] every [period] pixels along the diagonal and lines of [line] pixels along marked edges. All 0
 * (the default) draws no marking at all.
 */
data class RasterPattern(
    val period: Float = 0f,
    val stripe: Float = 0f,
    val line: Float = 0f,
) {
    companion object {
        val NONE = RasterPattern()
    }
}

/**
 * Band buffers and bin lists of [DepthRasterizer], reusable across calls. Belongs to ONE caller at a time: two
 * concurrent [DepthRasterizer.render] calls must not share one scratch.
 */
class RasterScratch {
    private val depth = arrayOfNulls<FloatArray>(DepthRasterizer.MAX_THREADS)
    private val colour = arrayOfNulls<IntArray>(DepthRasterizer.MAX_THREADS)
    internal var binStart = IntArray(0)
    internal var binFill = IntArray(0)
    internal var bins = IntArray(0)

    internal fun depthOf(
        slot: Int,
        size: Int,
    ): FloatArray = depth[slot]?.takeIf { it.size >= size } ?: FloatArray(size).also { depth[slot] = it }

    internal fun colourOf(
        slot: Int,
        size: Int,
    ): IntArray = colour[slot]?.takeIf { it.size >= size } ?: IntArray(size).also { colour[slot] = it }
}

/**
 * Banded, supersampled software depth-buffer rasterizer (ADR-0105). Output is premultiplied ARGB.
 *
 * Per band: an opaque pass front to back that writes depth, then a translucent pass back to front that tests depth but
 * does not write it, then a box-filter resolve. Coverage uses a strict top-left fill rule on edge functions that are
 * evaluated in a canonical endpoint order, so two triangles sharing an edge cover every sample on it exactly once. A
 * band's result does not depend on the thread or the band layout, so any thread count gives identical bytes.
 *
 * Internal memory is about `maxSamples * 8` bytes of band buffers (more only through the floor of 8 rows per band),
 * independent of the output size.
 */
object DepthRasterizer {
    const val DEFAULT_MAX_SAMPLES: Int = RenderLimits.RASTER_MAX_SAMPLES_IN_FLIGHT
    internal const val MAX_THREADS = 16
    private const val MIN_BAND_ROWS = 8
    private const val BANDS_PER_THREAD = 4

    private val pool by lazy {
        val number = AtomicInteger()
        Executors.newFixedThreadPool(MAX_THREADS - 1) { task ->
            Thread(task, "kstep-raster-${number.incrementAndGet()}").apply { isDaemon = true }
        }
    }

    fun render(
        batch: RasterBatch,
        width: Int,
        height: Int,
        samplesPerAxis: Int,
        backgroundArgb: Int,
        out: IntArray,
        threads: Int = min(Runtime.getRuntime().availableProcessors(), 8),
        maxSamples: Int = DEFAULT_MAX_SAMPLES,
        scratch: RasterScratch? = null,
        pattern: RasterPattern = RasterPattern.NONE,
    ): RasterStats {
        require(width >= 1 && height >= 1) { "width/height must be positive, got ${width}x$height" }
        require(out.size.toLong() >= width.toLong() * height) { "out is too small: ${out.size}" }
        require(samplesPerAxis in 1..3) { "samplesPerAxis must be in 1..3, got $samplesPerAxis" }
        require(threads in 1..MAX_THREADS) { "threads must be in 1..$MAX_THREADS, got $threads" }
        require(maxSamples >= 1) { "maxSamples must be positive, got $maxSamples" }
        val started = System.nanoTime()
        val s = samplesPerAxis
        val memoryRows = maxSamples.toLong() / (threads.toLong() * width * s * s)
        // Several bands per thread keep the work balanced even when the memory budget would allow bigger ones.
        val balanceRows = (height + threads * BANDS_PER_THREAD - 1) / (threads * BANDS_PER_THREAD)
        val bandRows =
            min(max(MIN_BAND_ROWS.toLong(), min(memoryRows, balanceRows.toLong())), height.toLong()).toInt()
        val bands = (height + bandRows - 1) / bandRows
        val work = scratch ?: RasterScratch()
        bin(batch, width, height, s, bandRows, bands, work)

        val samplesPerBand = bandRows * s * width * s
        val next = AtomicInteger()
        val abort = AtomicBoolean()
        val worker = { slot: Int ->
            val depth = work.depthOf(slot, samplesPerBand)
            val colour = work.colourOf(slot, samplesPerBand)
            var band = next.getAndIncrement()
            while (band < bands && !abort.get()) {
                val y0 = band * bandRows
                val rows = min(bandRows, height - y0)
                renderBand(batch, work, band, y0, rows, width, s, backgroundArgb, depth, colour, out, pattern)
                band = next.getAndIncrement()
            }
        }
        runWorkers(min(threads, bands), abort, worker)
        logger.debug {
            "rasterized ${batch.count} triangles at ${width}x$height s=$s in $bands bands, " +
                "${(System.nanoTime() - started) / 1_000_000} ms"
        }
        return RasterStats(bands, bandRows, samplesPerBand)
    }

    /**
     * Test and diagnostic hook: per pixel the id of the front-most OPAQUE triangle at the pixel centre, `-1` for none.
     * Uses the same coverage and depth code as [render] with one sample per pixel.
     */
    fun renderIds(
        batch: RasterBatch,
        width: Int,
        height: Int,
        ids: IntArray,
    ) {
        require(width >= 1 && height >= 1) { "width/height must be positive, got ${width}x$height" }
        require(ids.size.toLong() >= width.toLong() * height) { "ids is too small: ${ids.size}" }
        ids.fill(-1, 0, width * height)
        val depth = FloatArray(width * height) { Float.POSITIVE_INFINITY }
        for (t in batch.count - 1 downTo 0) {
            if (!batch.translucent[t]) raster(batch, t, width, 0, height, 1, depth, ids, Mode.IDS)
        }
    }

    private fun runWorkers(
        count: Int,
        abort: AtomicBoolean,
        worker: (Int) -> Unit,
    ) {
        val futures = ArrayList<Future<*>>(count - 1)
        try {
            for (slot in 1 until count) futures.add(pool.submit { worker(slot) })
            worker(0)
            for (f in futures) f.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } finally {
            // Only matters on a failure path: stop the remaining bands and drop tasks that have not finished.
            if (futures.any { !it.isDone }) {
                abort.set(true)
                futures.forEach { it.cancel(true) }
            }
        }
    }

    /** Per-band triangle index lists in original (back to front) order, built with a counting pass. */
    private fun bin(
        batch: RasterBatch,
        width: Int,
        height: Int,
        s: Int,
        bandRows: Int,
        bands: Int,
        work: RasterScratch,
    ) {
        if (work.binStart.size < bands + 1) {
            work.binStart = IntArray(bands + 1)
            work.binFill = IntArray(bands)
        }
        val start = work.binStart
        start.fill(0, 0, bands + 1)
        val xy = batch.xy

        fun bandRange(t: Int): IntRange {
            val p = t * 6
            val minX = min(xy[p], min(xy[p + 2], xy[p + 4]))
            val maxX = max(xy[p], max(xy[p + 2], xy[p + 4]))
            val minY = min(xy[p + 1], min(xy[p + 3], xy[p + 5]))
            val maxY = max(xy[p + 1], max(xy[p + 3], xy[p + 5]))
            if (maxX < 0f || minX > width || maxY < 0f || minY > height) return IntRange.EMPTY
            val first = (floor(minY.toDouble()).toInt().coerceIn(0, height - 1)) / bandRows
            val last = (floor(maxY.toDouble()).toInt().coerceIn(0, height - 1)) / bandRows
            return first..last
        }

        var total = 0L
        for (t in 0 until batch.count) {
            for (b in bandRange(t)) {
                start[b + 1]++
                total++
            }
        }
        check(total <= Int.MAX_VALUE) { "too many triangle/band pairs: $total" }
        for (b in 0 until bands) start[b + 1] += start[b]
        if (work.bins.size < total) work.bins = IntArray(total.toInt())
        val fill = work.binFill
        for (b in 0 until bands) fill[b] = start[b]
        for (t in 0 until batch.count) {
            for (b in bandRange(t)) work.bins[fill[b]++] = t
        }
    }

    private fun renderBand(
        batch: RasterBatch,
        work: RasterScratch,
        band: Int,
        y0: Int,
        rows: Int,
        width: Int,
        s: Int,
        background: Int,
        depth: FloatArray,
        colour: IntArray,
        out: IntArray,
        pattern: RasterPattern,
    ) {
        val sampleWidth = width * s
        val used = rows * s * sampleWidth
        depth.fill(Float.POSITIVE_INFINITY, 0, used)
        colour.fill(background, 0, used)
        val from = work.binStart[band]
        val to = work.binStart[band + 1]
        val top = y0 * s
        val bottom = (y0 + rows) * s
        for (i in to - 1 downTo from) {
            val t = work.bins[i]
            if (!batch.translucent[t]) {
                raster(batch, t, sampleWidth, top, bottom, s, depth, colour, Mode.OPAQUE, pattern)
            }
        }
        for (i in from until to) {
            val t = work.bins[i]
            if (batch.translucent[t]) {
                raster(batch, t, sampleWidth, top, bottom, s, depth, colour, Mode.BLEND, pattern)
            }
        }
        resolve(colour, width, rows, y0, s, out)
    }

    private fun resolve(
        colour: IntArray,
        width: Int,
        rows: Int,
        y0: Int,
        s: Int,
        out: IntArray,
    ) {
        if (s == 1) {
            System.arraycopy(colour, 0, out, y0 * width, rows * width)
            return
        }
        val sampleWidth = width * s
        val n = s * s
        val half = n / 2
        for (y in 0 until rows) {
            for (x in 0 until width) {
                var a = 0
                var r = 0
                var g = 0
                var b = 0
                for (j in 0 until s) {
                    val base = (y * s + j) * sampleWidth + x * s
                    for (i in 0 until s) {
                        val c = colour[base + i]
                        a += c ushr 24
                        r += (c ushr 16) and 0xFF
                        g += (c ushr 8) and 0xFF
                        b += c and 0xFF
                    }
                }
                out[(y0 + y) * width + x] =
                    (((a + half) / n) shl 24) or (((r + half) / n) shl 16) or
                    (((g + half) / n) shl 8) or ((b + half) / n)
            }
        }
    }

    private enum class Mode { OPAQUE, BLEND, IDS }

    /** One directed edge, stored in canonical endpoint order so both neighbours compute exactly negated values. */
    private class Edge(
        fromX: Double,
        fromY: Double,
        toX: Double,
        toY: Double,
    ) {
        private val reversed = toX < fromX || (toX == fromX && toY < fromY)
        private val x0 = if (reversed) toX else fromX
        private val y0 = if (reversed) toY else fromY
        private val dx = if (reversed) fromX - toX else toX - fromX
        private val dy = if (reversed) fromY - toY else toY - fromY
        private val sign = if (reversed) -1.0 else 1.0

        /** Top edge (horizontal, pointing right) or left edge (pointing up), for the interior-positive winding. */
        val topLeft = toY - fromY < 0.0 || (toY == fromY && toX > fromX)
        private var row = 0.0

        /** Length of the edge, so that [at] divided by it is the distance from the edge. */
        val length: Double get() = sqrt(dx * dx + dy * dy)

        fun startRow(py: Double) {
            row = dx * (py - y0)
        }

        fun at(px: Double): Double = sign * (row - dy * (px - x0))

        /** x where this edge crosses the current row, `NaN` for a horizontal edge. */
        fun crossing(): Double = if (dy == 0.0) Double.NaN else x0 + row / dy

        /** Whether the edge bounds the span from the left (values grow with x). */
        val boundsLeft: Boolean get() = sign * dy < 0.0
    }

    private fun raster(
        batch: RasterBatch,
        t: Int,
        sampleWidth: Int,
        top: Int,
        bottom: Int,
        s: Int,
        depth: FloatArray,
        target: IntArray,
        mode: Mode,
        marking: RasterPattern = RasterPattern.NONE,
    ) {
        val p = t * 6
        val q = t * 3
        val ax = batch.xy[p].toDouble() * s
        val ay = batch.xy[p + 1].toDouble() * s
        var bx = batch.xy[p + 2].toDouble() * s
        var by = batch.xy[p + 3].toDouble() * s
        var cx = batch.xy[p + 4].toDouble() * s
        var cy = batch.xy[p + 5].toDouble() * s
        var zb = batch.z[q + 1].toDouble()
        var zc = batch.z[q + 2].toDouble()
        var colourB = batch.argb[q + 1]
        var colourC = batch.argb[q + 2]
        var area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
        if (!(area != 0.0) || !area.isFinite()) return
        var bits = if (mode == Mode.IDS) 0 else batch.pattern[t].toInt()
        if (area < 0.0) {
            // b and c swap below, so the edges a-b and c-a swap as well
            bits = swapOuterEdges(bits)
            bx = cx.also { cx = bx }
            by = cy.also { cy = by }
            zb = zc.also { zc = zb }
            colourB = colourC.also { colourC = colourB }
            area = -area
        }
        // Bounding box of sample centres, clamped to the band and the viewport (deep zoom, huge triangles).
        val firstY = max(top.toDouble(), ceil(min(ay, min(by, cy)) - 0.5))
        val lastY = min(bottom - 1.0, floor(max(ay, max(by, cy)) - 0.5))
        val minX = max(0.0, ceil(min(ax, min(bx, cx)) - 0.5))
        val maxX = min(sampleWidth - 1.0, floor(max(ax, max(bx, cx)) - 0.5))
        if (firstY > lastY || minX > maxX) return

        val bc = Edge(bx, by, cx, cy)
        val ca = Edge(cx, cy, ax, ay)
        val ab = Edge(ax, ay, bx, by)
        val za = batch.z[q].toDouble()
        val colourA = batch.argb[q]
        val flat = colourA == colourB && colourA == colourC
        val inverseArea = 1.0 / area
        val id = batch.id[t]
        val opaqueFlat = colourA or OPAQUE_ALPHA
        val translucentFlat = premultiply(colourA)

        val period = marking.period.toDouble() * s
        val stripe = marking.stripe.toDouble() * s
        val hatch = bits and RasterBatch.PATTERN_HATCH != 0 && period > 0.0 && stripe > 0.0
        val lineWidth = marking.line.toDouble() * s
        // a marked edge counts when the sample is closer to it than the line width (edge value = distance * length)
        val abReach = if (bits and RasterBatch.PATTERN_EDGE_AB != 0) lineWidth * ab.length else 0.0
        val bcReach = if (bits and RasterBatch.PATTERN_EDGE_BC != 0) lineWidth * bc.length else 0.0
        val caReach = if (bits and RasterBatch.PATTERN_EDGE_CA != 0) lineWidth * ca.length else 0.0
        val outlined = abReach > 0.0 || bcReach > 0.0 || caReach > 0.0
        val marked = hatch || outlined
        val lineColour = if (outlined) batch.lineArgb[t] else 0

        for (y in firstY.toInt()..lastY.toInt()) {
            val py = y + 0.5
            bc.startRow(py)
            ca.startRow(py)
            ab.startRow(py)
            // A conservative span (one sample of slack); the exact test below decides coverage.
            var left = minX
            var right = maxX
            for (edge in 0..2) {
                val e =
                    when (edge) {
                        0 -> bc
                        1 -> ca
                        else -> ab
                    }
                val x = e.crossing()
                if (x.isNaN()) continue
                if (e.boundsLeft) {
                    left = max(left, floor(x - 0.5) - 1.0)
                } else {
                    right = min(right, ceil(x - 0.5) + 1.0)
                }
            }
            if (left > right) continue
            val rowBase = (y - top) * sampleWidth
            for (x in left.toInt()..right.toInt()) {
                val px = x + 0.5
                val wa = bc.at(px)
                if (!(wa > 0.0 || (wa == 0.0 && bc.topLeft))) continue
                val wb = ca.at(px)
                if (!(wb > 0.0 || (wb == 0.0 && ca.topLeft))) continue
                val wc = ab.at(px)
                if (!(wc > 0.0 || (wc == 0.0 && ab.topLeft))) continue
                val k = rowBase + x
                val z = ((wa * za + wb * zb + wc * zc) * inverseArea).toFloat()
                if (!(z < depth[k])) continue
                val onLine = outlined && (wa < bcReach || wb < caReach || wc < abReach)
                val striped = marked && !onLine && hatch && (px + py) % period < stripe
                when (mode) {
                    Mode.OPAQUE -> {
                        depth[k] = z
                        target[k] =
                            if (flat) {
                                opaqueFlat
                            } else {
                                mix(colourA, colourB, colourC, wa * inverseArea, wb * inverseArea, wc * inverseArea) or
                                    OPAQUE_ALPHA
                            }
                        if (onLine) {
                            target[k] = lineColour or OPAQUE_ALPHA
                        } else if (striped) {
                            target[k] = darkened(target[k])
                        }
                    }
                    Mode.BLEND -> {
                        val source =
                            if (flat) {
                                translucentFlat
                            } else {
                                premultiply(
                                    mix(
                                        colourA,
                                        colourB,
                                        colourC,
                                        wa * inverseArea,
                                        wb * inverseArea,
                                        wc * inverseArea,
                                    ),
                                )
                            }
                        val shaded =
                            when {
                                onLine -> premultiply((lineColour and RGB_MASK) or (colourA and OPAQUE_ALPHA))
                                striped -> darkened(source)
                                else -> source
                            }
                        target[k] = over(shaded, target[k])
                    }
                    Mode.IDS -> {
                        depth[k] = z
                        target[k] = id
                    }
                }
            }
        }
    }

    private const val OPAQUE_ALPHA = 0xFF shl 24
    private const val RGB_MASK = 0x00FFFFFF

    /** Factor of a hatch stripe, as a fraction of 256. */
    private const val STRIPE_FACTOR = 192

    /** The colour channels times 0.75, the alpha byte unchanged (valid for premultiplied colours too). */
    private fun darkened(argb: Int): Int =
        (argb and OPAQUE_ALPHA) or
            ((((argb ushr 16) and 0xFF) * STRIPE_FACTOR shr 8) shl 16) or
            ((((argb ushr 8) and 0xFF) * STRIPE_FACTOR shr 8) shl 8) or
            (((argb and 0xFF) * STRIPE_FACTOR) shr 8)

    private fun swapOuterEdges(bits: Int): Int {
        val kept = bits and (RasterBatch.PATTERN_EDGE_AB or RasterBatch.PATTERN_EDGE_CA).inv()
        val ab = if (bits and RasterBatch.PATTERN_EDGE_AB != 0) RasterBatch.PATTERN_EDGE_CA else 0
        val ca = if (bits and RasterBatch.PATTERN_EDGE_CA != 0) RasterBatch.PATTERN_EDGE_AB else 0
        return kept or ab or ca
    }

    private fun mix(
        a: Int,
        b: Int,
        c: Int,
        wa: Double,
        wb: Double,
        wc: Double,
    ): Int {
        fun channel(shift: Int): Int {
            val v = wa * ((a ushr shift) and 0xFF) + wb * ((b ushr shift) and 0xFF) + wc * ((c ushr shift) and 0xFF)
            return (v + 0.5).toInt().coerceIn(0, 255)
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun div255(v: Int): Int = (v + 127) / 255

    private fun premultiply(argb: Int): Int {
        val a = argb ushr 24
        return (a shl 24) or
            (div255(((argb ushr 16) and 0xFF) * a) shl 16) or
            (div255(((argb ushr 8) and 0xFF) * a) shl 8) or
            div255((argb and 0xFF) * a)
    }

    /** Source-over of two premultiplied colours with fixed integer rounding. */
    private fun over(
        source: Int,
        destination: Int,
    ): Int {
        val rest = 255 - (source ushr 24)

        fun channel(shift: Int): Int =
            min(255, ((source ushr shift) and 0xFF) + div255(((destination ushr shift) and 0xFF) * rest))
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
