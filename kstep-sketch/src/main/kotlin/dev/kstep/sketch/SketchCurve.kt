package dev.kstep.sketch

import dev.kstep.geometry.ProfilePoint

/**
 * One drawn curve of a solved sketch as plain data (ADR-0116): the read model that lets other modules
 * (for example the AP242 sketch export) see the solved geometry without reaching into the sketch internals.
 * Construction lines are never part of it.
 */
sealed interface SketchCurve {
    /** A straight segment from [start] to [end]. */
    data class Line(
        val start: ProfilePoint,
        val end: ProfilePoint,
    ) : SketchCurve

    /** A full circle around [center]. */
    data class Circle(
        val center: ProfilePoint,
        val radius: Double,
    ) : SketchCurve

    /**
     * A circular arc around [center] from [start] to [end], travelled counter-clockwise when [ccw], else
     * clockwise. [radius] is the solved radius; [start] and [end] lie on the circle within solver tolerance.
     */
    data class Arc(
        val center: ProfilePoint,
        val start: ProfilePoint,
        val end: ProfilePoint,
        val radius: Double,
        val ccw: Boolean,
    ) : SketchCurve
}
