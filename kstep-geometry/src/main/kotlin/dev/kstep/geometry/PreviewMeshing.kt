package dev.kstep.geometry

/**
 * Budget for the fine 2D-preview mesh (ADR-0165). When the preview mesh has more triangles than this, the render path
 * falls back to the coarse export mesh. Kept equal to `RenderLimits.SVG_TRIANGLE_WARN_THRESHOLD` in kstep-render (which
 * depends on this module); a test asserts the two stay equal.
 */
object PreviewMeshing {
    const val MAX_PREVIEW_TRIANGLES: Int = 50_000
}
