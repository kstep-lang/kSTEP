package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.geometry.drawing.DrawingLimits
import dev.kstep.geometry.drawing.DrawingScale
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SectionFace
import dev.kstep.geometry.drawing.SectionTrace
import dev.kstep.geometry.drawing.TitleBlock
import java.util.Locale

/** The drawing does not fit the requested sheet at the requested (or any standard) scale (ADR-0170 D6). */
class DrawingDoesNotFitException(
    message: String,
) : IllegalArgumentException(message)

/**
 * A view placed on the sheet. A view point `(x, y)` (x right, y up) lands at sheet position
 * `(offsetX + scale * x, offsetY - scale * y)` in sheet coordinates with y pointing DOWN (the SVG convention).
 */
class PlacedView(
    val view: DrawingView,
    val projected: ProjectedView,
    val offsetX: Double,
    val offsetY: Double,
    /** Sheet millimetres per view millimetre (1.0 at 1:1); coordinates are `offset +- scale * x`. */
    val scale: Double = 1.0,
)

/**
 * The arranged views and the sheet extent in mm. [sheet] and [frame] are set when a sheet format was requested;
 * [scale] is the scale the views were laid out at (ADR-0170).
 */
class LaidOutDrawing(
    val views: List<PlacedView>,
    val widthMm: Double,
    val heightMm: Double,
    val sheet: DrawingSheet? = null,
    val frame: FrameRect? = null,
    val scale: DrawingScale = DrawingScale.ONE,
    /** The title block (ADR-0171), only with a sheet and a requested block. */
    val titleBlock: TitleBlockLayout? = null,
    /** Layout warnings, e.g. a title block that was ignored because no sheet was set. */
    val warnings: List<String> = emptyList(),
    /** The automatic overall dimensions (ADR-0172); empty unless requested. */
    val dimensions: List<PlacedDimension> = emptyList(),
    /** The section view with its hatching (ADR-0176); empty unless a section was requested. */
    val sections: List<PlacedSection> = emptyList(),
    /** The cutting-plane marks in the parent view (ADR-0176); empty unless a section was requested. */
    val cuttingPlanes: List<PlacedCuttingPlane> = emptyList(),
    /** The automatic centre lines (ADR-0180): one entry per main view, then per section view; empty unless requested. */
    val centerlines: List<PlacedCenterLines> = emptyList(),
    /** The parts list (ADR-0215), only with a sheet and a requested list. */
    val partsList: PartsListLayout? = null,
)

/** What the layout needs of a section (ADR-0176): the projected section view, the cut faces and the parent view. */
class SectionInput(
    val section: DrawingSection,
    val projected: ProjectedView,
    /** The cut faces in the section view's coordinates (view mm). */
    val faces: List<SectionFace>,
    /** The requested view in which the cutting plane is drawn. */
    val parent: DrawingView,
    val trace: SectionTrace,
)

/** The section view placed on the sheet; view point `(x, y)` lands at `(offsetX + scale * x, offsetY - scale * y)`. */
class PlacedSection(
    val name: String,
    val projected: ProjectedView,
    val offsetX: Double,
    val offsetY: Double,
    val scale: Double,
    /** Hatch segments (x1, y1, x2, y2) in sheet coordinates. */
    val hatch: List<DoubleArray>,
    /** The label such as `A-A`, above the view. */
    val label: DimensionTextItem,
)

/**
 * Arranges projected views on a sheet according to the projection method (ADR-0166 D4/D5):
 *
 * - the top view sits below the front view (first angle) or above it (third angle) with the SAME x origin, so the
 *   projection lines up;
 * - the side view sits right of the front view with the SAME y origin (height line-up);
 * - the isometric view takes the free quadrant: below-right for first angle, above-right for third angle.
 */
object DrawingLayout {
    const val MARGIN_MM: Double = 10.0
    const val MIN_GAP_MM: Double = 10.0
    const val GAP_FACTOR: Double = 0.15
    const val MAX_EXTENT_MM: Double = 1e7
    private const val FIT_EPS: Double = 1e-9

    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
    ): LaidOutDrawing = arrange(views, method, null, null)

    /**
     * Arranges the views, optionally on a [sheet] and at a [scale] (ADR-0170). Without a sheet and with no scale or
     * 1:1 the output is byte-identical to the pre-7d layout. A fixed scale without a sheet only scales the content.
     * With a sheet the content is centred in the frame interior; a drawing that does not fit throws
     * [DrawingDoesNotFitException] and is never clipped or silently rescaled.
     */
    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
        sheet: DrawingSheet?,
        scale: ScaleChoice?,
    ): LaidOutDrawing = arrange(views, method, sheet, scale, null)

    /**
     * As the 4-argument overload, plus an optional [titleBlock] (ADR-0171). With a sheet the block takes a full-width
     * band of [TitleBlockGeometry.H] mm at the bottom of the frame; the views are laid out above it. Without a sheet
     * the block is ignored with a warning and the layout is the same as without a block.
     */
    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
        sheet: DrawingSheet?,
        scale: ScaleChoice?,
        titleBlock: TitleBlock?,
    ): LaidOutDrawing = arrange(views, method, sheet, scale, titleBlock, null)

    /**
     * As the 5-argument overload, plus optional automatic [dimensions] (ADR-0172). The dimensions of each view are
     * reserved as part of its footprint, so views and dimensions never overlap and a drawing that only fits without
     * them throws [DrawingDoesNotFitException] (fixed scale) or gets a smaller standard scale (auto). With `null` the
     * result is identical to the 5-argument overload.
     */
    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
        sheet: DrawingSheet?,
        scale: ScaleChoice?,
        titleBlock: TitleBlock?,
        dimensions: DrawingDimensions?,
    ): LaidOutDrawing = arrange(views, method, sheet, scale, titleBlock, dimensions, null)

    /**
     * As the 6-argument overload, plus an optional full [section] (ADR-0176). The section view is laid out in its own
     * row below all other views, left-aligned, with the label `A-A` above it; the cutting-plane mark is reserved as
     * part of the parent view's footprint. With `null` the result is identical to the 6-argument overload.
     */
    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
        sheet: DrawingSheet?,
        scale: ScaleChoice?,
        titleBlock: TitleBlock?,
        dimensions: DrawingDimensions?,
        section: SectionInput?,
    ): LaidOutDrawing = arrange(views, method, sheet, scale, titleBlock, dimensions, listOfNotNull(section))

    /**
     * As the 7-argument overload, but with up to [DrawingLimits.MAX_DRAWING_SECTIONS] [sections] (ADR-0178). The
     * section views share one row below all other views, in declaration order, left to right; each cutting-plane mark
     * is reserved in its parent view's footprint (the per-side maximum over the sections of one parent). With zero or
     * one section the result is identical to the 7-argument overload.
     * @throws IllegalArgumentException for more than the limit or a repeated section name.
     */
    fun arrange(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
        sheet: DrawingSheet?,
        scale: ScaleChoice?,
        titleBlock: TitleBlock?,
        dimensions: DrawingDimensions?,
        sections: List<SectionInput>,
        centerlines: CenterlineInput? = null,
        partsList: PartsListInput? = null,
    ): LaidOutDrawing {
        require(views.isNotEmpty()) { "drawing has no views" }
        require(sections.size <= DrawingLimits.MAX_DRAWING_SECTIONS) {
            "at most ${DrawingLimits.MAX_DRAWING_SECTIONS} sections"
        }
        require(sections.map { it.section.name }.toSet().size == sections.size) { "section names must be unique" }
        for (section in sections) {
            require(
                section.parent in views,
            ) { "section ${section.section.name}: parent view is not part of the drawing" }
            require(!section.projected.isEmpty) { "section ${section.section.name} has no lines" }
            val sw = section.projected.maxX - section.projected.minX
            val sh = section.projected.maxY - section.projected.minY
            require(sw.isFinite() && sh.isFinite() && sw <= MAX_EXTENT_MM && sh <= MAX_EXTENT_MM) {
                "section view extent exceeds ${MAX_EXTENT_MM.toLong()} mm"
            }
        }
        for ((view, projected) in views) {
            require(!projected.isEmpty) { "view ${view.id} has no lines" }
            val w = projected.maxX - projected.minX
            val h = projected.maxY - projected.minY
            require(w.isFinite() && h.isFinite() && w <= MAX_EXTENT_MM && h <= MAX_EXTENT_MM) {
                "view ${view.id} extent exceeds ${MAX_EXTENT_MM.toLong()} mm"
            }
        }
        val order = views.keys.toList()
        val withDims = dimensions?.overall == true

        fun extrasAt(f: Double): Map<DrawingView, DimensionExtras> {
            val base: Map<DrawingView, DimensionExtras> =
                if (withDims) views.mapValues { OverallDimensions.extras(it.value, f) } else emptyMap()
            if (sections.isEmpty()) return base
            val result = LinkedHashMap(base)
            for ((parent, group) in sections.groupBy { it.parent }) {
                val marks = group.map { CuttingPlaneMarks.extras(views.getValue(parent), it.trace, f) }
                val own = base[parent] ?: DimensionExtras.NONE
                result[parent] =
                    DimensionExtras(
                        own.left + marks.maxOf { it.left },
                        own.right + marks.maxOf { it.right },
                        own.bottom + marks.maxOf { it.bottom },
                        own.top + marks.maxOf { it.top },
                    )
            }
            return result
        }

        fun dimensionsOf(
            placed: List<PlacedView>,
            warnings: MutableList<String>,
        ): List<PlacedDimension> =
            if (withDims) placed.flatMap { OverallDimensions.build(it, warnings) } else emptyList()
        val dimWarnings = ArrayList<String>()
        if (sheet == null) {
            require(partsList == null) { "a parts list needs a sheet" }
            val chosen = (scale as? ScaleChoice.Fixed)?.scale ?: DrawingScale.ONE
            val p = place(views, method, chosen.factor, MARGIN_MM, extrasAt(chosen.factor), sections)
            val width = p.right + MARGIN_MM
            val height = p.bottom + MARGIN_MM
            require(width.isFinite() && height.isFinite() && width <= MAX_EXTENT_MM && height <= MAX_EXTENT_MM) {
                "sheet extent exceeds ${MAX_EXTENT_MM.toLong()} mm"
            }
            val sorted = p.views.sortedBy { order.indexOf(it.view) }
            val dims = dimensionsOf(sorted, dimWarnings)
            val sec = sectionOutputs(sections, p.sections, sorted, chosen.factor, 0.0, 0.0, dims, dimWarnings)
            return LaidOutDrawing(
                sorted,
                width,
                height,
                scale = chosen,
                warnings = (if (titleBlock != null) listOf(TITLE_BLOCK_NEEDS_SHEET) else emptyList()) + dimWarnings,
                dimensions = dims,
                sections = sec.first,
                cuttingPlanes = sec.second,
                centerlines = centerlinesOf(centerlines, sorted, sec.first, sec.second, sections.map { it.parent }),
            )
        }
        val frame = SheetFrame.areaOf(sheet)
        val blockH = if (titleBlock != null) TitleBlockGeometry.H else 0.0
        val list = partsList?.let { PartsListGeometry.measure(it) }
        val reserve = blockH + (list?.height ?: 0.0)
        if (list != null &&
            (frame.w < PartsListGeometry.W || reserve + 2 * SheetFrame.INNER_CLEARANCE_MM >= frame.h)
        ) {
            throw DrawingDoesNotFitException(PartsListGeometry.tooLarge(list, sheet.label))
        }
        if (titleBlock != null) {
            require(frame.w >= TitleBlockGeometry.W && frame.h > TitleBlockGeometry.H) {
                "sheet ${sheet.label} is too small for the title block"
            }
        }
        val usableW = frame.w - 2 * SheetFrame.INNER_CLEARANCE_MM
        val usableH = frame.h - reserve - 2 * SheetFrame.INNER_CLEARANCE_MM
        val reserved =
            (if (titleBlock != null) "; title block reserves ${mm(blockH)} mm" else "") +
                (if (list != null) "; parts list reserves ${mm(list.height)} mm" else "") +
                (if (withDims) "; dimensions reserve space" else "")

        fun fits(p: Placed) = p.right <= usableW + FIT_EPS && p.bottom <= usableH + FIT_EPS

        fun largestFitting(): DrawingScale? =
            DrawingScale.STANDARD.firstOrNull {
                fits(
                    place(views, method, it.factor, 0.0, extrasAt(it.factor), sections),
                )
            }

        val chosen: DrawingScale
        val content: Placed
        when (scale) {
            null, ScaleChoice.Auto -> {
                chosen =
                    largestFitting()
                        ?: throw DrawingDoesNotFitException(
                            "drawing does not fit sheet ${sheet.label} even at ${DrawingScale.STANDARD.last()}; " +
                                "usable ${mm(usableW)} x ${mm(usableH)} mm$reserved",
                        )
                content = place(views, method, chosen.factor, 0.0, extrasAt(chosen.factor), sections)
            }
            is ScaleChoice.Fixed -> {
                chosen = scale.scale
                content = place(views, method, chosen.factor, 0.0, extrasAt(chosen.factor), sections)
                if (!fits(content)) {
                    val alt = largestFitting()
                    throw DrawingDoesNotFitException(
                        "needs ${mm(content.right)} x ${mm(content.bottom)} mm at $chosen, " +
                            "usable ${mm(usableW)} x ${mm(usableH)} mm on ${sheet.label}$reserved; " +
                            (if (alt != null) "$alt would fit" else "no standard scale would fit"),
                    )
                }
            }
        }
        val dx = frame.x + (frame.w - content.right) / 2
        val dy = frame.y + (frame.h - reserve - content.bottom) / 2
        val shifted =
            content.views.map {
                PlacedView(
                    it.view,
                    it.projected,
                    it.offsetX + dx,
                    it.offsetY + dy,
                    it.scale,
                )
            }
        val sorted = shifted.sortedBy { order.indexOf(it.view) }
        val dims = dimensionsOf(sorted, dimWarnings)
        val sec = sectionOutputs(sections, content.sections, sorted, chosen.factor, dx, dy, dims, dimWarnings)
        val laidList = list?.let { PartsListGeometry.build(it, frame, frame.y + frame.h - blockH) }
        laidList?.let { dimWarnings += it.warnings }
        return LaidOutDrawing(
            sorted,
            sheet.widthMm,
            sheet.heightMm,
            sheet,
            frame,
            chosen,
            titleBlock?.let { TitleBlockGeometry.build(it, frame, chosen, method) },
            dimWarnings,
            dims,
            sections = sec.first,
            cuttingPlanes = sec.second,
            centerlines = centerlinesOf(centerlines, sorted, sec.first, sec.second, sections.map { it.parent }),
            partsList = laidList,
        )
    }

    /** The centre lines of the main views, then of the section views (ADR-0180); empty without [input]. */
    private fun centerlinesOf(
        input: CenterlineInput?,
        placedViews: List<PlacedView>,
        placedSections: List<PlacedSection>,
        planes: List<PlacedCuttingPlane>,
        planeParents: List<DrawingView>,
    ): List<PlacedCenterLines> {
        if (input == null) return emptyList()
        // a cutting-plane mark only hides centre lines of its own parent view (ADR-0190 D1); `planes` follow the
        // declaration order of the sections, as does `planeParents`
        val aligned = planes.size == planeParents.size
        val result = ArrayList<PlacedCenterLines>()
        for (v in placedViews) {
            val items = input.views[v.view] ?: continue
            val avoid =
                if (aligned) {
                    CenterLines.cuttingLines(
                        planes.filterIndexed {
                            i,
                            _,
                            ->
                            planeParents[i] == v.view
                        },
                    )
                } else {
                    emptyList()
                }
            result += CenterLines.build(items, v.offsetX, v.offsetY, v.scale, avoid)
        }
        for (s in placedSections) {
            val items = input.sections[s.name] ?: continue
            result += CenterLines.build(items, s.offsetX, s.offsetY, s.scale)
        }
        return result.filter { !it.isEmpty }
    }

    private const val TITLE_BLOCK_NEEDS_SHEET = "title block needs a sheet; ignored"

    private fun mm(v: Double): String = String.format(Locale.ROOT, "%.1f", v)

    private class Placed(
        val views: List<PlacedView>,
        val right: Double,
        val bottom: Double,
        /** Origins of the section views before any centring shift, in declaration order; empty without a section. */
        val sections: List<SectionPos> = emptyList(),
    )

    private class SectionPos(
        val offsetX: Double,
        val offsetY: Double,
        /** Sheet y of the label baseline. */
        val labelBaselineY: Double,
    )

    /** The section view's own row is this tall above the view (the label) in sheet mm. */
    private const val LABEL_RESERVE: Double = CuttingPlaneMarks.LETTER_H + 3.0

    /**
     * Builds the placed section views, their hatching and the cutting-plane marks once the final positions are known
     * (`dx`/`dy` is the centring shift of the sheet case). The hatch segments of all sections together are bounded by
     * [DrawingLimits.MAX_DRAWING_HATCH_SEGMENTS].
     */
    private fun sectionOutputs(
        inputs: List<SectionInput>,
        positions: List<SectionPos>,
        placedViews: List<PlacedView>,
        f: Double,
        dx: Double,
        dy: Double,
        dims: List<PlacedDimension>,
        warnings: MutableList<String>,
    ): Pair<List<PlacedSection>, List<PlacedCuttingPlane>> {
        if (inputs.isEmpty() || positions.size != inputs.size) return emptyList<PlacedSection>() to emptyList()
        val obstacles = CuttingPlaneMarks.dimensionObstacles(dims)
        val sections = ArrayList<PlacedSection>()
        val planes = ArrayList<PlacedCuttingPlane>()
        var total = 0
        for ((index, input) in inputs.withIndex()) {
            val pos = positions[index]
            val ox = pos.offsetX + dx
            val oy = pos.offsetY + dy
            val hatch = ArrayList<DoubleArray>()
            for (face in input.faces) {
                val sheetLoops =
                    face.loops.map { l ->
                        DoubleArray(l.size) { i -> if (i % 2 == 0) ox + f * l[i] else oy - f * l[i] }
                    }
                var minX = Double.POSITIVE_INFINITY
                var maxX = Double.NEGATIVE_INFINITY
                var minY = Double.POSITIVE_INFINITY
                var maxY = Double.NEGATIVE_INFINITY
                for (l in sheetLoops) {
                    var i = 0
                    while (i < l.size) {
                        minX = minOf(minX, l[i])
                        maxX = maxOf(maxX, l[i])
                        minY = minOf(minY, l[i + 1])
                        maxY = maxOf(maxY, l[i + 1])
                        i += 2
                    }
                }
                val spacing = SectionHatching.spacingFor(minOf(maxX - minX, maxY - minY))
                val remaining = DrawingLimits.MAX_HATCH_SEGMENTS - hatch.size
                require(remaining >= 1) { "hatch would need more than ${DrawingLimits.MAX_HATCH_SEGMENTS} lines" }
                hatch += SectionHatching.hatch(sheetLoops, spacing, remaining)
            }
            total += hatch.size
            require(total <= DrawingLimits.MAX_DRAWING_HATCH_SEGMENTS) {
                "hatching of all sections would need more than ${DrawingLimits.MAX_DRAWING_HATCH_SEGMENTS} lines"
            }
            val p = input.projected
            val label = input.section.label
            val labelW = TitleBlockText.widthMm(label, CuttingPlaneMarks.LETTER_H)
            val centre = ox + f * (p.minX + p.maxX) / 2
            sections +=
                PlacedSection(
                    input.section.name,
                    p,
                    ox,
                    oy,
                    f,
                    hatch,
                    DimensionTextItem(
                        centre - labelW / 2,
                        pos.labelBaselineY + dy,
                        CuttingPlaneMarks.LETTER_H,
                        label,
                        0.0,
                    ),
                )
            val parent = placedViews.first { it.view == input.parent }
            planes += CuttingPlaneMarks.build(parent, input.trace, input.section.name, obstacles, warnings)
        }
        return sections to planes
    }

    /** Places the views at [f] sheet-mm per view-mm; [margin] is added left and top (the caller adds it right/bottom). */
    private fun place(
        views: Map<DrawingView, ProjectedView>,
        method: ProjectionMethod,
        f: Double,
        margin: Double,
        extras: Map<DrawingView, DimensionExtras> = emptyMap(),
        sections: List<SectionInput> = emptyList(),
    ): Placed {
        fun ex(v: DrawingView): DimensionExtras = extras[v] ?: DimensionExtras.NONE

        fun loX(
            v: DrawingView,
            p: ProjectedView,
        ) = f * p.minX - ex(v).left

        fun hiX(
            v: DrawingView,
            p: ProjectedView,
        ) = f * p.maxX + ex(v).right

        fun loY(
            v: DrawingView,
            p: ProjectedView,
        ) = f * p.minY - ex(v).bottom

        fun hiY(
            v: DrawingView,
            p: ProjectedView,
        ) = f * p.maxY + ex(v).top

        require(f.isFinite() && f > 0) { "invalid scale factor" }
        val largest =
            f *
                maxOf(
                    views.values.maxOf { maxOf(it.maxX - it.minX, it.maxY - it.minY) },
                    sections.maxOfOrNull {
                        maxOf(
                            it.projected.maxX - it.projected.minX,
                            it.projected.maxY - it.projected.minY,
                        )
                    }
                        ?: 0.0,
                )
        val gap = maxOf(MIN_GAP_MM, GAP_FACTOR * largest)
        require(gap.isFinite()) { "sheet extent exceeds ${MAX_EXTENT_MM.toLong()} mm" }

        val front = views[DrawingView.FRONT]
        val top = views[DrawingView.TOP]
        val side = views[DrawingView.SIDE]
        val iso = views[DrawingView.ISOMETRIC]

        // Columns: 0 = front/top (shared x origin), 1 = side/iso (placed by bounding-box left edge).
        val col0 = listOfNotNull(front?.let { DrawingView.FRONT to it }, top?.let { DrawingView.TOP to it })
        val col0Lo = col0.minOfOrNull { loX(it.first, it.second) } ?: 0.0
        val col0Hi = col0.maxOfOrNull { hiX(it.first, it.second) } ?: 0.0
        val col0Width = if (col0.isEmpty()) 0.0 else col0Hi - col0Lo
        val col0Origin = margin - col0Lo
        val col1Left = margin + (if (col0.isEmpty()) 0.0 else col0Width + gap)

        // Rows. Upper row first. Front and side share the y origin (the Z axis); top and iso are aligned to the row top.
        data class Row(
            val shared: List<Pair<DrawingView, ProjectedView?>>,
            val free: List<Pair<DrawingView, ProjectedView?>>,
        )
        val first = method == ProjectionMethod.FIRST_ANGLE
        val upperShared = if (first) listOf(DrawingView.FRONT to front, DrawingView.SIDE to side) else emptyList()
        val upperFree = if (first) emptyList() else listOf(DrawingView.TOP to top, DrawingView.ISOMETRIC to iso)
        val lowerShared = if (first) emptyList() else listOf(DrawingView.FRONT to front, DrawingView.SIDE to side)
        val lowerFree = if (first) listOf(DrawingView.TOP to top, DrawingView.ISOMETRIC to iso) else emptyList()

        val placed = ArrayList<PlacedView>()
        var cursorTop = margin
        var bottom = margin
        var right = margin

        fun xOrigin(
            view: DrawingView,
            pv: ProjectedView,
        ): Double =
            if (view == DrawingView.FRONT || view == DrawingView.TOP) {
                col0Origin
            } else {
                col1Left + ex(view).left - f * pv.minX
            }

        fun layRow(row: Row) {
            val sharedPresent = row.shared.mapNotNull { (v, p) -> p?.let { v to it } }
            val freePresent = row.free.mapNotNull { (v, p) -> p?.let { v to it } }
            if (sharedPresent.isEmpty() && freePresent.isEmpty()) return
            var rowHeight = 0.0
            if (sharedPresent.isNotEmpty()) {
                val lo = sharedPresent.minOf { loY(it.first, it.second) }
                val hi = sharedPresent.maxOf { hiY(it.first, it.second) }
                val originY = cursorTop + hi
                for ((v, p) in sharedPresent) {
                    placed += PlacedView(v, p, xOrigin(v, p), originY, f)
                }
                rowHeight = maxOf(rowHeight, hi - lo)
            }
            for ((v, p) in freePresent) {
                placed += PlacedView(v, p, xOrigin(v, p), cursorTop + hiY(v, p), f)
                rowHeight = maxOf(rowHeight, hiY(v, p) - loY(v, p))
            }
            bottom = cursorTop + rowHeight
            cursorTop = bottom + gap
        }
        layRow(Row(upperShared, upperFree))
        layRow(Row(lowerShared, lowerFree))

        for (pv in placed) {
            right = maxOf(right, pv.offsetX + hiX(pv.view, pv.projected))
        }
        val sectionPositions = ArrayList<SectionPos>()
        if (sections.isNotEmpty()) {
            // Own row below everything else, left-aligned with the leftmost column; each label sits above its view.
            val rowTop = cursorTop
            val viewTop = rowTop + LABEL_RESERVE
            val leftEdge = placed.minOfOrNull { it.offsetX + f * it.projected.minX } ?: margin
            var x = leftEdge
            var rowBottom = viewTop
            for (section in sections) {
                val p = section.projected
                val w = f * (p.maxX - p.minX)
                val h = f * (p.maxY - p.minY)
                val labelW = TitleBlockText.widthMm(section.section.label, CuttingPlaneMarks.LETTER_H)
                val pad = maxOf(0.0, (labelW - w) / 2)
                sectionPositions +=
                    SectionPos(x + pad - f * p.minX, viewTop + f * p.maxY, rowTop + CuttingPlaneMarks.LETTER_H)
                rowBottom = maxOf(rowBottom, viewTop + h)
                right = maxOf(right, x + pad + w + pad)
                x += w + 2 * pad + gap
            }
            bottom = rowBottom
        }
        return Placed(placed, right, bottom, sectionPositions)
    }
}
