package dev.kstep.geometry

/**
 * What a revolve rotates about: a coordinate axis ([RevolveAxis]) or an arbitrary line in the profile's XY plane
 * ([RevolveAxisLine]), see ADR-0107. The two are never equal to each other, even when they describe the same line.
 */
sealed interface RevolveAxisSpec
