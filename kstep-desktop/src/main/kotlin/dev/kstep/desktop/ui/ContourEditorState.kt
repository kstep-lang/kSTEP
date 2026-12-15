package dev.kstep.desktop.ui

import dev.kstep.desktop.pick.ContourCheck
import dev.kstep.desktop.pick.ContourRules
import kotlin.math.hypot
import kotlin.math.roundToInt

// The contour editor without its drawing (ADR-0155 D11): points in percent of the face, u to the right and v up.

internal data class Pt(
    val u: Double,
    val v: Double,
)

internal class ContourEditorState(
    val points: List<Pt>,
    val closed: Boolean,
    val selected: Int? = null,
    val dragging: Int? = null,
    /** The contour the section has, as `u0, v0, ...`. */
    val applied: DoubleArray,
    val message: String? = null,
) {
    fun flat(): DoubleArray = DoubleArray(points.size * 2) { if (it % 2 == 0) points[it / 2].u else points[it / 2].v }

    fun copy(
        points: List<Pt> = this.points,
        closed: Boolean = this.closed,
        selected: Int? = this.selected,
        dragging: Int? = this.dragging,
        applied: DoubleArray = this.applied,
        message: String? = this.message,
    ) = ContourEditorState(points, closed, selected, dragging, applied, message)

    companion object {
        /** The editor for the contour [points] of the section: closed when there is one. */
        fun of(points: DoubleArray) =
            ContourEditorState(
                List(points.size / 2) { Pt(points[it * 2], points[it * 2 + 1]) },
                points.isNotEmpty(),
                applied = points.copyOf(),
            )
    }
}

/** A closed contour whose points differ from the ones the section has (an invalid edit that was not applied). */
internal fun ContourEditorState.unapplied(): Boolean = closed && !flat().contentEquals(applied)

private const val RESTORE_HINT = " – Esc restores the applied contour."

/** How near a click must be, in percent of each direction. */
internal data class HitRadius(
    val u: Double,
    val v: Double,
)

internal sealed interface ContourEvent {
    data class Click(
        val at: Pt,
        val radius: HitRadius,
    ) : ContourEvent

    data class DragStart(
        val index: Int,
    ) : ContourEvent

    data class DragMove(
        val to: Pt,
    ) : ContourEvent

    data object DragEnd : ContourEvent

    data object Enter : ContourEvent

    data object Delete : ContourEvent

    data object Escape : ContourEvent

    data object Clear : ContourEvent

    data class ApplyText(
        val text: String,
    ) : ContourEvent
}

internal sealed interface ContourEffect {
    /** The section takes these points; empty removes the contour. */
    class Apply(
        val points: DoubleArray,
    ) : ContourEffect

    data object ClosePanel : ContourEffect
}

/** The point of [points] at [at] within [radius], the nearest one, or `null`. */
internal fun contourHit(
    points: List<Pt>,
    at: Pt,
    radius: HitRadius,
): Int? =
    points.indices
        .map { it to hypot((points[it].u - at.u) / radius.u, (points[it].v - at.v) / radius.v) }
        .filter { it.second <= 1.0 }
        .minByOrNull { it.second }
        ?.first

/** The edge of a closed contour at [at] within [radius], as the index of its first point, or `null`. */
internal fun contourEdgeHit(
    points: List<Pt>,
    at: Pt,
    radius: HitRadius,
): Int? =
    points.indices
        .map { i ->
            val a = points[i]
            val b = points[(i + 1) % points.size]
            val du = (b.u - a.u) / radius.u
            val dv = (b.v - a.v) / radius.v
            val pu = (at.u - a.u) / radius.u
            val pv = (at.v - a.v) / radius.v
            val length = du * du + dv * dv
            val s = if (length > 0.0) ((pu * du + pv * dv) / length).coerceIn(0.0, 1.0) else 0.0
            i to hypot(pu - s * du, pv - s * dv)
        }.filter { it.second <= 1.0 }
        .minByOrNull { it.second }
        ?.first

/** The percent point at pixel ([x], [y]) of a canvas, rounded to a tenth and kept on the face. */
internal fun toPercent(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
): Pt = Pt(tenth(x / width * 100.0), tenth((1.0 - y / height) * 100.0))

private fun tenth(value: Double): Double =
    if (value.isFinite()) (value.coerceIn(0.0, 100.0) * 10).roundToInt() / 10.0 else 0.0

internal object ContourEditor {
    fun reduce(
        s: ContourEditorState,
        e: ContourEvent,
    ): Pair<ContourEditorState, ContourEffect?> =
        when (e) {
            is ContourEvent.Click -> click(s, e.at, e.radius)
            is ContourEvent.DragStart ->
                if (e.index in s.points.indices) {
                    s.copy(dragging = e.index, selected = e.index, message = null) to null
                } else {
                    s to null
                }
            is ContourEvent.DragMove ->
                s.dragging?.let { i -> s.copy(points = s.points.toMutableList().also { it[i] = e.to }) to null }
                    ?: (s to null)
            ContourEvent.DragEnd ->
                if (s.dragging == null) {
                    s to null
                } else {
                    val released = s.copy(dragging = null)
                    if (released.closed && !released.flat().contentEquals(released.applied)) {
                        acceptClosed(released)
                    } else {
                        released to null
                    }
                }
            ContourEvent.Enter -> if (s.closed) s to null else close(s)
            ContourEvent.Delete -> delete(s)
            ContourEvent.Escape ->
                if (s.unapplied()) {
                    ContourEditorState.of(s.applied) to null
                } else if (!s.closed && s.points.isNotEmpty()) {
                    ContourEditorState.of(s.applied) to null
                } else if (s.selected != null) {
                    s.copy(selected = null, message = null) to null
                } else {
                    s to ContourEffect.ClosePanel
                }
            ContourEvent.Clear ->
                ContourEditorState.of(DoubleArray(0)) to ContourEffect.Apply(DoubleArray(0))
            is ContourEvent.ApplyText ->
                when (val parsed = parseContourText(e.text)) {
                    is ContourTextResult.Ok ->
                        ContourEditorState.of(parsed.points) to ContourEffect.Apply(parsed.points)
                    is ContourTextResult.Error -> s.copy(message = parsed.message) to null
                }
        }

    private fun click(
        s: ContourEditorState,
        at: Pt,
        radius: HitRadius,
    ): Pair<ContourEditorState, ContourEffect?> {
        val hit = contourHit(s.points, at, radius)
        if (!s.closed) {
            return if (hit == 0 && s.points.size >= ContourRules.MIN_POINTS) {
                close(s)
            } else if (hit != null) {
                s.copy(selected = hit, message = null) to null
            } else if (s.points.size >= ContourRules.MAX_POINTS) {
                s.copy(message = ContourRules.BAD_COUNT) to null
            } else {
                s.copy(points = s.points + at, selected = null, message = null) to null
            }
        }
        if (hit != null) return s.copy(selected = hit, message = null) to null
        val edge = contourEdgeHit(s.points, at, radius) ?: return s.copy(selected = null, message = null) to null
        if (s.points.size >= ContourRules.MAX_POINTS) return s.copy(message = ContourRules.BAD_COUNT) to null
        val points = s.points.toMutableList().also { it.add(edge + 1, at) }
        return acceptClosed(s.copy(points = points, selected = edge + 1))
    }

    private fun close(s: ContourEditorState): Pair<ContourEditorState, ContourEffect?> {
        val (next, effect) = accept(s)
        // an invalid contour stays open
        return if (effect == null) next to null else next.copy(closed = true) to effect
    }

    /** [accept] for an edit of a closed contour: the section keeps the old one, so the message says how to get it back. */
    private fun acceptClosed(s: ContourEditorState): Pair<ContourEditorState, ContourEffect?> {
        val (next, effect) = accept(s)
        return if (effect == null) next.copy(message = next.message + RESTORE_HINT) to null else next to effect
    }

    private fun accept(s: ContourEditorState): Pair<ContourEditorState, ContourEffect?> =
        when (val check = ContourRules.validate(s.flat())) {
            is ContourCheck.Bad -> s.copy(message = check.reason) to null
            is ContourCheck.Ok -> {
                val points = List(check.points.size / 2) { Pt(check.points[it * 2], check.points[it * 2 + 1]) }
                s.copy(
                    points = points,
                    selected = s.selected?.takeIf { it < points.size },
                    applied = check.points,
                    message = null,
                ) to ContourEffect.Apply(check.points)
            }
        }

    private fun delete(s: ContourEditorState): Pair<ContourEditorState, ContourEffect?> {
        if (!s.closed) {
            val index = s.selected ?: s.points.lastIndex
            if (index < 0) return s to null
            return s.copy(points = s.points.filterIndexed { i, _ -> i != index }, selected = null, message = null) to
                null
        }
        val index = s.selected ?: return s to null
        if (s.points.size <= ContourRules.MIN_POINTS) return s.copy(message = ContourRules.BAD_COUNT) to null
        return acceptClosed(s.copy(points = s.points.filterIndexed { i, _ -> i != index }, selected = null))
    }
}
