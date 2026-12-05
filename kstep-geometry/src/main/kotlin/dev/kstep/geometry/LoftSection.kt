package dev.kstep.geometry

/**
 * One cross section of `OcctKernel.loft` (ADR-0108): a single closed [loop] without holes, in the plane parallel to
 * XY at height [z].
 */
data class LoftSection(
    val loop: ProfileLoop,
    val z: Double,
)
