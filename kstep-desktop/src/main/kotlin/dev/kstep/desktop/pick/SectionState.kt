package dev.kstep.desktop.pick

import dev.kstep.desktop.menu.MenuReasons
import dev.kstep.desktop.model.PartTable
import dev.kstep.geometry.TriangleMesh
import kotlin.math.abs
import kotlin.math.roundToInt

/** The section view (ADR-0155): what is cut away. [Off] draws the whole model. */
enum class SectionMode { Off, X, Y, Z, Box }

/** Which side of the plane stays: [Below] keeps coordinates `<=` the plane, [Above] `>=`. */
enum class SectionKeep { Below, Above }

private const val AXES = 3
private const val SYMMETRY_TOLERANCE = 1e-9
private const val PERCENT = 100.0
private const val HALF = 50.0

/**
 * The settings of the section view: a view setting only, never stored. All positions are percent of the
 * [SectionFrame]. Immutable; [boxMinPercent] and [boxMaxPercent] are copied on construction and must not be written to.
 */
class SectionState(
    val mode: SectionMode = SectionMode.Off,
    val positionPercent: Double = HALF,
    val keep: SectionKeep = SectionKeep.Below,
    boxMinPercent: DoubleArray = doubleArrayOf(DEFAULT_BOX_MIN, DEFAULT_BOX_MIN, DEFAULT_BOX_MIN),
    boxMaxPercent: DoubleArray = doubleArrayOf(DEFAULT_BOX_MAX, DEFAULT_BOX_MAX, DEFAULT_BOX_MAX),
) {
    val boxMinPercent: DoubleArray = boxMinPercent.copyOf()
    val boxMaxPercent: DoubleArray = boxMaxPercent.copyOf()

    val active: Boolean get() = mode != SectionMode.Off

    /** Whether all three axes have the same side length around the middle. */
    val isSymmetricBox: Boolean get() = boxSizePercent != null

    /** The side length of a symmetric box, or `null` for a custom one. */
    val boxSizePercent: Double?
        get() {
            val size = boxMaxPercent[0] - boxMinPercent[0]
            for (axis in 0 until AXES) {
                if (abs(boxMinPercent[axis] - (HALF - size / 2)) > SYMMETRY_TOLERANCE) return null
                if (abs(boxMaxPercent[axis] - (HALF + size / 2)) > SYMMETRY_TOLERANCE) return null
            }
            return size
        }

    fun copy(
        mode: SectionMode = this.mode,
        positionPercent: Double = this.positionPercent,
        keep: SectionKeep = this.keep,
        boxMinPercent: DoubleArray = this.boxMinPercent,
        boxMaxPercent: DoubleArray = this.boxMaxPercent,
    ) = SectionState(mode, positionPercent, keep, boxMinPercent, boxMaxPercent)

    override fun equals(other: Any?): Boolean =
        other is SectionState &&
            mode == other.mode &&
            positionPercent == other.positionPercent &&
            keep == other.keep &&
            boxMinPercent.contentEquals(other.boxMinPercent) &&
            boxMaxPercent.contentEquals(other.boxMaxPercent)

    override fun hashCode(): Int {
        var h = mode.hashCode()
        h = 31 * h + positionPercent.hashCode()
        h = 31 * h + keep.hashCode()
        h = 31 * h + boxMinPercent.contentHashCode()
        return 31 * h + boxMaxPercent.contentHashCode()
    }

    override fun toString(): String = "SectionState($mode, $positionPercent, $keep)"

    companion object {
        private const val DEFAULT_BOX_MIN = 25.0
        private const val DEFAULT_BOX_MAX = 75.0

        /** The smallest symmetric box the slider can set. */
        const val MIN_BOX_SIZE = 10.0

        /** Where the box size slider stands for a custom box. */
        const val DEFAULT_SLIDER_BOX = 50.0

        /** The smallest side length of a box in percent. */
        const val MIN_BOX_SPAN = 1.0

        val OFF = SectionState()
    }
}

/** The one way the window and the MCP tools change the section (ADR-0155). */
object SectionMachine {
    const val BAD_POSITION = "positionPercent must be a finite number 0..100"
    const val BAD_BOX = "box needs minPercent and maxPercent with 3 finite numbers 0..100 each"
    const val BAD_SPAN = "box maxPercent must exceed minPercent by at least 1 on every axis"

    /**
     * [mode] with the given values; `null` keeps the current one.
     *
     * @throws IllegalArgumentException with a fixed text for a value that is out of range.
     */
    fun apply(
        current: SectionState,
        mode: SectionMode,
        position: Double? = null,
        keep: SectionKeep? = null,
        boxMin: DoubleArray? = null,
        boxMax: DoubleArray? = null,
    ): SectionState {
        require(position == null || isPercent(position)) { BAD_POSITION }
        val min = boxMin ?: current.boxMinPercent
        val max = boxMax ?: current.boxMaxPercent
        require(min.size == AXES && max.size == AXES && min.all(::isPercent) && max.all(::isPercent)) { BAD_BOX }
        require((0 until AXES).all { max[it] - min[it] >= SectionState.MIN_BOX_SPAN }) { BAD_SPAN }
        val next = SectionState(mode, position ?: current.positionPercent, keep ?: current.keep, min, max)
        return if (next == current) current else next
    }

    /** A symmetric box of [sizePercent] (10..100) around the middle. */
    fun withBoxSize(
        current: SectionState,
        sizePercent: Double,
    ): SectionState {
        val size =
            if (sizePercent.isFinite()) sizePercent.coerceIn(SectionState.MIN_BOX_SIZE, PERCENT) else HALF
        val min = HALF - size / 2
        val max = HALF + size / 2
        return current.copy(
            boxMinPercent = doubleArrayOf(min, min, min),
            boxMaxPercent = doubleArrayOf(max, max, max),
        )
    }

    fun flipped(current: SectionState): SectionState =
        current.copy(keep = if (current.keep == SectionKeep.Below) SectionKeep.Above else SectionKeep.Below)

    private fun isPercent(v: Double) = v.isFinite() && v >= 0.0 && v <= PERCENT
}

/** The box the percent values refer to: the whole, uncut and unexploded assembly, hidden parts included. */
class SectionFrame(
    val min: DoubleArray,
    val max: DoubleArray,
) {
    /** The model coordinate at [percent] of the box along [axis]; cannot overflow. */
    fun world(
        axis: Int,
        percent: Double,
    ): Double {
        val t = percent / PERCENT
        return min[axis] * (1.0 - t) + max[axis] * t
    }

    companion object {
        /** The box of all parts with a finite box, without a part list the box of the mesh; `null` if empty. */
        fun of(
            mesh: TriangleMesh,
            parts: PartTable?,
        ): SectionFrame? {
            val min = DoubleArray(AXES) { Double.POSITIVE_INFINITY }
            val max = DoubleArray(AXES) { Double.NEGATIVE_INFINITY }
            var found = false
            parts?.parts?.forEach { p ->
                if (p.triangleCount > 0 && p.bboxMin.all { it.isFinite() } && p.bboxMax.all { it.isFinite() }) {
                    for (a in 0 until AXES) {
                        min[a] = minOf(min[a], p.bboxMin[a])
                        max[a] = maxOf(max[a], p.bboxMax[a])
                    }
                    found = true
                }
            }
            if (!found) {
                val c = mesh.coordinates
                var i = 0
                while (i < c.size) {
                    if (c[i].isFinite() && c[i + 1].isFinite() && c[i + 2].isFinite()) {
                        for (a in 0 until AXES) {
                            min[a] = minOf(min[a], c[i + a])
                            max[a] = maxOf(max[a], c[i + a])
                        }
                        found = true
                    }
                    i += AXES
                }
            }
            return if (found) SectionFrame(min, max) else null
        }
    }
}

/** Why the section controls are disabled, or `null` when they work. */
fun sectionDisabledReason(
    meshShown: Boolean,
    frame: SectionFrame?,
): String? = if (!meshShown || frame == null) MenuReasons.NO_GEOMETRY_SHOWN else null

private fun percentText(v: Double): String = "${v.roundToInt()} %"

/** `"X 40 %"`, `"Box 50 %"`, `"Custom box"` or `"Off"`: the short form for the status line and assistive technology. */
fun sectionSummary(s: SectionState): String =
    when (s.mode) {
        SectionMode.Off -> "Off"
        SectionMode.Box -> s.boxSizePercent?.let { "Box ${percentText(it)}" } ?: "Custom box"
        else -> "${s.mode.name} ${percentText(s.positionPercent)}"
    }
