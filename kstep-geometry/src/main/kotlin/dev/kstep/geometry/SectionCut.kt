package dev.kstep.geometry

import dev.kstep.geometry.drawing.SectionFace

/**
 * The result of [OcctKernel.sectionCut] (ADR-0176). [kept] is the shape that remains on the kept side (a compound is
 * possible; it is only projected), `null` when everything lies on the removed side. [faces] are the cut faces' loops
 * in the section view's coordinates; empty when the plane does not cut into the material. [cutAreaMm2] is the area of
 * the cut faces (holes subtracted). The caller owns [kept] and closes it with [close].
 */
class SectionCut(
    val kept: OcctShape?,
    val faces: List<SectionFace>,
    val cutAreaMm2: Double,
) : AutoCloseable {
    override fun close() {
        kept?.close()
    }
}
