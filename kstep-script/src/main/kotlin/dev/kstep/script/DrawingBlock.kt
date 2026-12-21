package dev.kstep.script

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.drawing.DrawingLimits
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.ProjectionMethod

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
) {
    companion object {
        /** Views used when the script says nothing: front, top and side. */
        val DEFAULT_VIEWS: List<DrawingView> = listOf(DrawingView.FRONT, DrawingView.TOP, DrawingView.SIDE)
    }
}

/** Receiver of the `drawing { }` block. */
class DrawingBlockBuilder internal constructor() {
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
        return DrawingSpec(projection, all, part)
    }
}
