package dev.kstep.shape.validation

import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.CentroidKind
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.shape.Vec3

/** What OCCT says about one part, or why it cannot be used. */
internal sealed interface MeasuredProperties {
    class Known(
        val properties: PartProperties,
        val boundingBox: BoundingBox?,
    ) : MeasuredProperties

    /** [reason] is one of a few fixed texts without numbers. */
    class Unusable(
        val reason: String,
    ) : MeasuredProperties
}

/** The native limit of [OcctKernel.solidSummaries]. */
private const val MAX_SOLIDS = 1024

/**
 * The values of one part, used by export and import alike (ADR-0223). Only a part that consists of valid solids has
 * them. Solids sharing faces count as "geometry beside the solids" as well, because the face counts do not add up.
 */
internal fun measuredProperties(shape: OcctShape): MeasuredProperties {
    val topology = shape.topology
    if (topology.solids < 1) return MeasuredProperties.Unusable("the part has no solid")
    // checked first: solidSummaries throws above its limit
    if (topology.solids > MAX_SOLIDS) return MeasuredProperties.Unusable("the part has too many solids")
    if (OcctKernel.solidSummaries(shape).sumOf { it.faces.toLong() } != topology.faces.toLong()) {
        return MeasuredProperties.Unusable("the part has geometry beside its solids")
    }
    val m = shape.measurement
    if (!m.valid) return MeasuredProperties.Unusable("the shape is not valid")
    if (!m.volume.isFinite() || m.volume <= 0.0 || !m.area.isFinite() || m.area <= 0.0) {
        return MeasuredProperties.Unusable("volume or area is not a positive number")
    }
    val centroid = m.centroid
    // for a volume near zero measurement reports the centroid of the surface instead
    if (centroid == null || m.centroidKind != CentroidKind.VOLUME) {
        return MeasuredProperties.Unusable("the part has no volume centroid")
    }
    return MeasuredProperties.Known(
        PartProperties(m.volume, m.area, Vec3(centroid.x, centroid.y, centroid.z)),
        m.boundingBox,
    )
}
