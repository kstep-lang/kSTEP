package dev.kstep.viewer.ui

/** Draft/settle quality decisions of the canvas (ADR-0105), pure so they are testable without a window. */
internal object RenderQualityPolicy {
    /** Delay after the last camera change before the settle redraw is requested. */
    const val SETTLE_DELAY_MS = 120L

    /** Deliberately below [SETTLE_DELAY_MS], so the settle frame is reliably a rest frame despite timer jitter. */
    private const val INTERACTIVE_WINDOW_NANOS = 100_000_000L
    private const val SLOW_FRAME_NANOS = 25_000_000L
    private const val FAST_FRAME_NANOS = 12_000_000L

    /** Above this many output pixels the canvas always renders at half resolution (buffer size cap). */
    const val MAX_FULL_RESOLUTION_PIXELS = 16_777_216L
    private const val RETINA_DENSITY = 1.5f

    fun interactive(
        cameraChanged: Boolean,
        nanosSinceChange: Long?,
    ): Boolean = cameraChanged || (nanosSinceChange != null && nanosSinceChange < INTERACTIVE_WINDOW_NANOS)

    /** Supersampling per axis: none while moving or on high-density screens, 2x2 at rest otherwise. */
    fun samples(
        interactive: Boolean,
        density: Float,
    ): Int = if (!interactive && density < RETINA_DENSITY) 2 else 1

    /** Slow interactive frames switch to half resolution, fast ones back; in between nothing changes. */
    fun nextHalfResolution(
        current: Boolean,
        frameNanos: Long,
    ): Boolean =
        when {
            frameNanos > SLOW_FRAME_NANOS -> true
            frameNanos <= FAST_FRAME_NANOS -> false
            else -> current
        }

    fun scale(
        interactive: Boolean,
        halfResolution: Boolean,
        width: Int,
        height: Int,
    ): Float = if ((interactive && halfResolution) || width.toLong() * height > MAX_FULL_RESOLUTION_PIXELS) 0.5f else 1f
}
