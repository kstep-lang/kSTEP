package dev.kstep.geometry.drawing

import kotlin.math.abs

/**
 * The axis a section plane is perpendicular to (ADR-0176). The plane is `axis = offset` in global model millimetres.
 * The ids `front`, `top` and `side` name the plane of the matching standard view: front is the plane `y = offset`,
 * top is `z = offset`, side is `x = offset`.
 */
enum class SectionAxis(
    val id: String,
    internal val unit: DoubleArray,
) {
    X("x", doubleArrayOf(1.0, 0.0, 0.0)),
    Y("y", doubleArrayOf(0.0, 1.0, 0.0)),
    Z("z", doubleArrayOf(0.0, 0.0, 1.0)),
    ;

    companion object {
        /** Accepts `x|y|z` and `front|top|side`, case-insensitively and without surrounding space; else `null`. */
        fun parse(id: String): SectionAxis? =
            when (id.lowercase()) {
                "x", "side" -> X
                "y", "front" -> Y
                "z", "top" -> Z
                else -> null
            }

        /** The ids accepted on the command line and in the MCP schema. */
        val IDS: List<String> = listOf("x", "y", "z", "front", "top", "side")

        /** The plane of the standard [view]; the isometric view has none. */
        fun of(view: DrawingView): SectionAxis? =
            when (view) {
                DrawingView.FRONT -> Y
                DrawingView.TOP -> Z
                DrawingView.SIDE -> X
                DrawingView.ISOMETRIC -> null
            }
    }
}

/** A straight cutting line in a parent view, in view millimetres. */
data class SectionTrace(
    /** `true` for a line of constant view x, `false` for a line of constant view y. */
    val vertical: Boolean,
    /** The constant coordinate (view x if [vertical], else view y). */
    val coordinate: Double,
    /** The viewing direction as +1/-1 along view x (vertical line) or view y (horizontal line). */
    val arrowSign: Int,
)

/**
 * One full section (ADR-0176): the plane `axis = offset` cuts the part, the material on the viewer's side of the plane
 * is removed and the cut faces are hatched. [name] is a single capital letter; the view is labelled "A-A".
 */
data class DrawingSection(
    val name: String,
    val axis: SectionAxis,
    val offset: Double,
) {
    init {
        require(isValidName(name)) { "section name must be one capital letter A-Z, got '$name'" }
        require(offset.isFinite() && abs(offset) <= MAX_ABS_OFFSET) {
            "section offset must be finite and within +/-${MAX_ABS_OFFSET.toLong()} mm, got $offset"
        }
    }

    /** The direction of the matching standard view; the viewer looks at the cut face from the removed side. */
    fun viewDirection(method: ProjectionMethod): ViewDirection =
        when (axis) {
            SectionAxis.Y -> ViewDirection.FRONT
            SectionAxis.Z -> ViewDirection.TOP
            SectionAxis.X -> DrawingView.SIDE.direction(method)
        }

    /** A point on the plane. */
    fun planePoint(): DoubleArray = doubleArrayOf(axis.unit[0] * offset, axis.unit[1] * offset, axis.unit[2] * offset)

    /** The unit normal that points into the removed half (towards the viewer). */
    fun removedNormal(method: ProjectionMethod): DoubleArray = viewDirection(method).normal.copyOf()

    /** The command-line form `A:y=12.5` that [parse] reads back (the offset keeps full double precision). */
    fun toSpec(): String = "$name:${axis.id}=$offset"

    /** The views in which the plane appears as a line, most preferred first. */
    fun parentCandidates(): List<DrawingView> =
        when (axis) {
            SectionAxis.Y -> listOf(DrawingView.TOP, DrawingView.SIDE)
            SectionAxis.Z -> listOf(DrawingView.FRONT, DrawingView.SIDE)
            SectionAxis.X -> listOf(DrawingView.FRONT, DrawingView.TOP)
        }

    /** The requested view in which the plane appears as a line, or `null` if none was requested. */
    fun parentView(views: List<DrawingView>): DrawingView? = parentCandidates().firstOrNull { it in views }

    /**
     * The cutting line in a [parent] view. Pure dot products.
     * @throws IllegalArgumentException if the plane is not seen edge-on in [parent].
     */
    fun traceIn(
        parent: ViewDirection,
        method: ProjectionMethod,
    ): SectionTrace {
        val u = axis.unit
        val ax = dot(u, parent.xAxis)
        val ay = dot(u, parent.yAxis())
        val view = removedNormal(method)
        val look = doubleArrayOf(-view[0], -view[1], -view[2])
        return when {
            abs(abs(ax) - 1.0) < EPS && abs(ay) < EPS ->
                SectionTrace(true, ax * offset, if (dot(look, parent.xAxis) > 0) 1 else -1)
            abs(abs(ay) - 1.0) < EPS && abs(ax) < EPS ->
                SectionTrace(false, ay * offset, if (dot(look, parent.yAxis()) > 0) 1 else -1)
            else -> throw IllegalArgumentException("section plane is not seen edge-on in view ${parent.name}")
        }
    }

    /** The view label, e.g. `A-A`. */
    val label: String get() = "$name-$name"

    companion object {
        const val MAX_ABS_OFFSET: Double = 1e7
        private const val EPS = 1e-9

        fun isValidName(s: String): Boolean = s.length == 1 && s[0] in 'A'..'Z'

        private fun dot(
            a: DoubleArray,
            b: DoubleArray,
        ): Double = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

        /**
         * Strict parser for `NAME:PLANE=OFFSET`, e.g. `A:y=12.5` or `A:front=-3`. No whitespace, no regex; the offset
         * uses only digits, sign, dot and exponent. Anything else (including a non-finite or out-of-range offset)
         * gives `null`.
         */
        fun parse(spec: String): DrawingSection? {
            val colon = spec.indexOf(':')
            if (colon != 1 || spec.indexOf(':', colon + 1) >= 0) return null
            val eq = spec.indexOf('=', colon + 1)
            if (eq < 0 || spec.indexOf('=', eq + 1) >= 0) return null
            val name = spec.substring(0, colon)
            val axis = SectionAxis.parse(spec.substring(colon + 1, eq)) ?: return null
            val text = spec.substring(eq + 1)
            if (text.isEmpty() || text.length > 40 || !text.all { it in '0'..'9' || it in "+-.eE" }) return null
            val value = text.toDoubleOrNull() ?: return null
            if (!isValidName(name) || !value.isFinite() || abs(value) > MAX_ABS_OFFSET) return null
            return DrawingSection(name, axis, value)
        }
    }
}

/** Validation of the section list of one drawing (ADR-0178). OCCT-free. */
object DrawingSections {
    /**
     * `null` if [list] is a valid section list, else a message: at most [DrawingLimits.MAX_DRAWING_SECTIONS] sections,
     * unique names, and no two sections on the same plane (same axis and same offset).
     */
    fun validate(list: List<DrawingSection>): String? {
        if (list.size > DrawingLimits.MAX_DRAWING_SECTIONS) {
            return "at most ${DrawingLimits.MAX_DRAWING_SECTIONS} sections"
        }
        for (i in list.indices) {
            for (j in 0 until i) {
                if (list[j].name == list[i].name) return "section ${list[i].name} is declared twice"
                if (list[j].axis == list[i].axis && list[j].offset == list[i].offset) {
                    return "sections ${list[j].name} and ${list[i].name} use the same plane " +
                        "${list[i].axis.id} = ${list[i].offset}"
                }
            }
        }
        return null
    }
}
