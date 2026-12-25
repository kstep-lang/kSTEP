package dev.kstep.geometry.select

/**
 * Common supertype of the three selector hierarchies ([EdgeSelector], [FaceSelector], [VertexSelector]). It exists so
 * that code which must bound a selector tree before anything hashes or compares it (see `SelectorTree.validate`) can
 * hold a typed list of roots instead of `Any` (ADR-0189 D5).
 */
sealed interface GeometrySelector
