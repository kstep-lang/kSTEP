package dev.kstep.render

/**
 * Shared size/DoS guards for every renderer in this module -- see
 * docs/adr/ADR-0011-headless-preview-rendering.adoc's Security section for the reasoning behind
 * each bound. Centralized here so `kstep-cli`'s `render` command and this module's own writers
 * validate against the exact same numbers rather than two hand-copied constants drifting apart.
 */
object RenderLimits {
    /** Smallest accepted `--width`/`--height`, in pixels. */
    const val MIN_DIMENSION_PX: Int = 16

    /** Largest accepted `--width`/`--height`, in pixels. */
    const val MAX_DIMENSION_PX: Int = 4096

    /** `width * height` must not exceed this -- caps the raster buffer at roughly 32 MB
     *  (`TYPE_INT_RGB`, 4 bytes/pixel) before any allocation happens. */
    const val MAX_TOTAL_PIXELS: Int = 8_000_000

    /** Above this many `<polygon>` elements, [dev.kstep.render.svg.TriangleSvgWriter] output is
     *  considered "large" for logging/warning purposes -- not a hard cap, since
     *  [dev.kstep.geometry.OcctKernel.MAX_TRIANGLES] already bounds the underlying triangle
     *  count natively. */
    const val SVG_TRIANGLE_WARN_THRESHOLD: Int = 50_000

    /** Maximum lines a [dev.kstep.render.text.TextCardRenderer] card renders before truncating
     *  with a summary line. */
    const val MAX_CARD_LINES: Int = 60

    /** Maximum characters per line before a [dev.kstep.render.text.TextCardRenderer] line is
     *  truncated with a trailing marker. */
    const val MAX_CARD_LINE_CHARS: Int = 110

    /** Above this many triangles, a [dev.kstep.render.gltf.GlbWriter] export is logged as
     *  "large" -- not a hard cap ([dev.kstep.geometry.OcctKernel.MAX_TRIANGLES] already bounds
     *  the underlying triangle count natively, and [dev.kstep.render.gltf.GlbWriter] itself
     *  re-checks that same bound before allocating anything), just a signal. Measured: the native
     *  ceiling of 130 000 triangles produces an 8.93 MiB GLB (see
     *  docs/adr/ADR-0016-gltf-glb-export.adoc). */
    const val GLB_TRIANGLE_WARN_THRESHOLD: Int = 50_000

    /** Hard triangle cap of the STL/3MF writers (ADR-0049 D7) -- mirrors [dev.kstep.geometry.OcctKernel.MAX_TRIANGLES]. */
    const val EXPORT_MAX_TRIANGLES: Int = 130_000

    /** Maximum distinct (mesh, colour) parts of one mesh export. */
    const val EXPORT_MAX_PARTS: Int = 1_000

    /** Maximum placed instances (3MF build items) of one mesh export. */
    const val EXPORT_MAX_BUILD_ITEMS: Int = 10_000

    /** Maximum characters of an exported part name. */
    const val EXPORT_MAX_NAME_CHARS: Int = 64

    /** Above this many triangles an STL/3MF export is logged as "large" (not a cap). */
    const val EXPORT_WARN_TRIANGLES: Int = 50_000

    /** Sample budget of the depth-buffer rasterizer's band buffers, about 64 MB (ADR-0105). */
    const val RASTER_MAX_SAMPLES_IN_FLIGHT: Int = 8_388_608

    /** Supersampling per axis of PNG output (ADR-0105). */
    const val RASTER_PNG_SAMPLES_PER_AXIS: Int = 3

    /** Maximum size of a drawing SVG (ADR-0166); the writer counts while it builds and aborts past this. */
    const val DRAWING_MAX_SVG_BYTES: Int = 16 * 1024 * 1024

    /** Maximum size of a drawing PDF (ADR-0169); same cap as the SVG, the writer aborts past this. */
    const val DRAWING_MAX_PDF_BYTES: Int = 16 * 1024 * 1024

    /** Maximum size of a drawing DXF (ADR-0173); same cap as the PDF, the writer aborts past this. */
    const val DRAWING_MAX_DXF_BYTES: Int = 16 * 1024 * 1024

    /** Smallest accepted pixel width of a drawing PNG (ADR-0181). */
    const val DRAWING_PNG_MIN_WIDTH: Int = 800

    /** Largest accepted pixel width of a drawing PNG (ADR-0181). */
    const val DRAWING_PNG_MAX_WIDTH: Int = 8000

    /** Pixel width of a drawing PNG when none is requested (ADR-0181). */
    const val DRAWING_PNG_DEFAULT_WIDTH: Int = 3600

    /** Maximum pixels of a drawing PNG; checked before the raster is allocated (8-bit grey, so about 64 MB). */
    const val DRAWING_MAX_PNG_PIXELS: Long = 64_000_000L

    /** Maximum pixels along either side of a drawing PNG. */
    const val DRAWING_MAX_PNG_DIMENSION: Int = 16_384

    /** Maximum size of a drawing PNG (ADR-0181); same cap as the PDF/DXF, the writer aborts past this. */
    const val DRAWING_MAX_PNG_BYTES: Int = 16 * 1024 * 1024
}
