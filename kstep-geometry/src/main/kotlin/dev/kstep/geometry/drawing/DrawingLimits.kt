package dev.kstep.geometry.drawing

/**
 * Bounds of the hidden-line projection (ADR-0166 D9). The native side applies the same values as hard caps; a caller
 * may only lower them. HLR has no progress callback and cannot be cancelled, so the face cap is the main DoS lever.
 */
object DrawingLimits {
    /** Maximum faces over all input shapes of one drawing; checked natively BEFORE the hidden-line removal runs. */
    const val MAX_DRAWING_INPUT_FACES: Int = 2_000

    /** Maximum projected points over all views of one drawing (checked while sampling, early abort). */
    const val MAX_DRAWING_POINTS: Int = 400_000

    /** Maximum views per drawing. */
    const val MAX_DRAWING_VIEWS: Int = 4

    /**
     * Maximum placed instances (shapes) of one drawing (ADR-0167). Below the native 1024-handle bound; a caller may only
     * lower it. The face cap limits realistic assemblies more strongly.
     */
    const val MAX_DRAWING_INSTANCES: Int = 512
}
