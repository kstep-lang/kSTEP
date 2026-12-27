package dev.kstep.script

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.geometry.drawing.DrawingLimits
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingSections
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.geometry.drawing.SheetOrientation
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.geometry.drawing.TitleBlock
import dev.kstep.geometry.drawing.TitleBlockDate
import java.time.Clock

/**
 * What a script's `drawing { }` block declares (ADR-0166): the projection method, the views, and optionally the part.
 * Pure declaration -- nothing is projected until `kstep drawing` runs; the CLI can override [projection] and [views].
 *
 * [part] is the product definition passed as `drawing(of = ...)`, or `null` for "the model's single shape".
 */
data class DrawingSpec(
    val projection: ProjectionMethod,
    val views: List<DrawingView>,
    val part: ProductDefinition?,
    /** Sheet format (ADR-0170), or `null` for no sheet (the content plus a 10 mm margin). */
    val sheet: DrawingSheet? = null,
    /** Scale request (ADR-0170), or `null` for the default (1:1, or auto when a sheet is set). */
    val scale: ScaleChoice? = null,
    /** Title block (ADR-0171), or `null` for none. Drawn only when a sheet is set. */
    val titleBlock: TitleBlock? = null,
    /** Automatic dimensions (ADR-0172), or `null` for none (the default). */
    val dimensions: DrawingDimensions? = null,
    /** The full section views (ADR-0176; up to four since ADR-0178), in declaration order; empty for none (the default). */
    val sections: List<DrawingSection> = emptyList(),
    /** Automatic centre lines of holes, shafts and spheres (ADR-0180); `false` (the default) draws none. */
    val centerlines: Boolean = false,
    /** A parts list above the title block (ADR-0215); `false` (the default) draws none. */
    val partsList: Boolean = false,
) {
    companion object {
        /** Views used when the script says nothing: front, top and side. */
        val DEFAULT_VIEWS: List<DrawingView> = listOf(DrawingView.FRONT, DrawingView.TOP, DrawingView.SIDE)
    }
}

/** Receiver of the `drawing { }` block. */
class DrawingBlockBuilder internal constructor(
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    /** ISO 5456-2 projection method; default first angle (method 1). */
    var projection: ProjectionMethod = ProjectionMethod.FIRST_ANGLE

    private var declaredViews: List<DrawingView>? = null
    private var wantsIsometric = false

    /** Declares the views (front/top/side/isometric), in drawing order: non-empty, no duplicates, at most four. */
    fun views(vararg views: DrawingView) {
        require(declaredViews == null) { "views(...) may be declared only once in a drawing { } block" }
        require(views.isNotEmpty()) { "views(...) needs at least one view" }
        require(views.toSet().size == views.size) { "views(...) must not repeat a view" }
        declaredViews = views.toList()
    }

    private var declaredSheet: DrawingSheet? = null
    private var declaredScale: ScaleChoice? = null

    /**
     * Puts the drawing on a standard sheet A4..A0 with a frame (ADR-0170), e.g. `drawing { sheet(SheetSize.A3); scale("1:2") }`.
     * Without [scale] the largest standard scale that fits is chosen. Once only.
     */
    fun sheet(
        size: SheetSize,
        orientation: SheetOrientation = SheetOrientation.LANDSCAPE,
    ) {
        require(declaredSheet == null) { "sheet(...) may be declared only once in a drawing { } block" }
        declaredSheet = DrawingSheet(size, orientation)
    }

    /** A fixed ISO 5455 scale such as `"1:2"` or `"2:1"`; other ratios are rejected. Once only (with [autoScale]). */
    fun scale(ratio: String) {
        require(declaredScale == null) { "scale(...)/autoScale() may be declared only once in a drawing { } block" }
        declaredScale =
            ScaleChoice.parse(ratio)?.takeIf { it is ScaleChoice.Fixed }
                ?: throw IllegalArgumentException(
                    "scale(...) must be one of the standard scales ${dev.kstep.geometry.drawing.DrawingScale.standardIds()}",
                )
    }

    /** Picks the largest standard scale that fits the sheet. Once only (with [scale]). */
    fun autoScale() {
        require(declaredScale == null) { "scale(...)/autoScale() may be declared only once in a drawing { } block" }
        declaredScale = ScaleChoice.Auto
    }

    private var declaredTitleBlock: TitleBlock? = null

    /**
     * Adds an ISO-7200-style title block to the sheet (ADR-0171), e.g. `titleBlock { title = "Bracket"; drawingNumber = "B-100" }`.
     * An empty block draws only the automatic fields (scale, sheet, unit, projection symbol). Needs [sheet]; once only.
     */
    fun titleBlock(block: TitleBlockBuilder.() -> Unit = {}) {
        require(declaredTitleBlock == null) { "titleBlock { } may be declared only once in a drawing { } block" }
        declaredTitleBlock = TitleBlockBuilder(clock).apply(block).build()
    }

    private var declaredDimensions: DrawingDimensions? = null

    /**
     * Adds automatic dimensions (ADR-0172), e.g. `dimensions { overall() }`: the overall width and height of every view,
     * with the true model size as text. Off by default; the block must declare something; once only.
     */
    fun dimensions(block: DimensionsBuilder.() -> Unit) {
        require(declaredDimensions == null) { "dimensions { } may be declared only once in a drawing { } block" }
        declaredDimensions = DimensionsBuilder().apply(block).build()
    }

    private var declaredCenterlines = false

    /**
     * Adds automatic centre lines (ADR-0180): a long-dash-dot line along every axis of revolution (holes, shafts,
     * cones) in the views where the axis lies in the view plane, and a centre mark where it is seen end-on. Off by
     * default; once only.
     */
    fun centerlines() {
        require(!declaredCenterlines) { "centerlines() may be declared only once in a drawing { } block" }
        declaredCenterlines = true
    }

    private var declaredPartsList = false

    /**
     * Draws a parts list of the single top assembly above the title block (ADR-0215): position, quantity, total per
     * part, part number, name, material and purchased designation. Needs [sheet]; off by default; once only.
     */
    fun partsList() {
        require(!declaredPartsList) { "partsList() may be declared only once in a drawing { } block" }
        declaredPartsList = true
    }

    private val declaredSections = ArrayList<DrawingSection>()

    /**
     * Adds one full section view (ADR-0176), e.g. `section("A", SectionAxis.Y, 20.0)`: the plane `y = 20` (model mm)
     * cuts the part, the material on the viewer's side is removed and the cut faces are hatched; the section view is
     * drawn in its own row labelled "A-A" and the cutting plane appears in a parent view, which must be among the
     * declared views. [name] is one capital letter. May be called up to four times (ADR-0178); names must be unique
     * and two sections must not use the same plane.
     */
    fun section(
        name: String,
        plane: SectionAxis,
        offset: Double,
    ) {
        require(DrawingSection.isValidName(name)) { "section(...) name must be one capital letter A-Z, got '$name'" }
        require(offset.isFinite() && kotlin.math.abs(offset) <= DrawingSection.MAX_ABS_OFFSET) {
            "section(...) offset must be finite and within +/-${DrawingSection.MAX_ABS_OFFSET.toLong()} mm, got $offset"
        }
        val section = DrawingSection(name, plane, offset)
        val problem = DrawingSections.validate(declaredSections + section)
        require(problem == null) { "section(...): $problem" }
        declaredSections += section
    }

    /** As [section], with the plane of a standard view: front is `y = offset`, top `z = offset`, side `x = offset`. */
    fun section(
        name: String,
        view: DrawingView,
        offset: Double,
    ) {
        val axis =
            SectionAxis.of(view)
                ?: throw IllegalArgumentException(
                    "section(...) has no plane for the ${view.id} view; use front, top or side",
                )
        section(name, axis, offset)
    }

    /** Adds the isometric view to whatever views are declared (or to the default front/top/side). */
    fun isometric() {
        wantsIsometric = true
    }

    internal fun build(part: ProductDefinition?): DrawingSpec {
        val base = declaredViews ?: DrawingSpec.DEFAULT_VIEWS
        val all = if (wantsIsometric && DrawingView.ISOMETRIC !in base) base + DrawingView.ISOMETRIC else base
        require(all.size <= DrawingLimits.MAX_DRAWING_VIEWS) {
            "a drawing has at most ${DrawingLimits.MAX_DRAWING_VIEWS} views, got ${all.size}"
        }
        return DrawingSpec(
            projection,
            all,
            part,
            declaredSheet,
            declaredScale,
            declaredTitleBlock,
            declaredDimensions,
            declaredSections.toList(),
            declaredCenterlines,
            declaredPartsList,
        )
    }
}

/** Receiver of the `dimensions { }` block (ADR-0172). */
class DimensionsBuilder internal constructor() {
    private var overall = false

    /** Dimensions the overall width and height of each view. */
    fun overall() {
        overall = true
    }

    internal fun build(): DrawingDimensions {
        require(overall) { "dimensions { } declares nothing; use overall()" }
        return DrawingDimensions.OVERALL
    }
}

/** Receiver of the `titleBlock { }` block: every field is optional free text of 1..120 characters (ADR-0171). */
class TitleBlockBuilder internal constructor(
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    var title: String? = null
    var drawingNumber: String? = null
    var owner: String? = null
    var creator: String? = null
    var approver: String? = null

    /**
     * Free text, written exactly as given, except the exact keyword `today` (ADR-0179), which resolves to the ISO date
     * (`YYYY-MM-DD`) of the script run. Use `date = today()` or `date = "today"`.
     */
    var date: String? = null
    var revision: String? = null
    var documentType: String? = null

    /** Keyword for [date]: resolves to the ISO date of the script run (the local date of the machine). */
    fun today(): String = TitleBlockDate.TODAY_KEYWORD

    internal fun build(): TitleBlock =
        TitleBlock(
            title,
            drawingNumber,
            owner,
            creator,
            approver,
            TitleBlockDate.resolveToday(date, clock),
            revision,
            documentType,
        )
}
