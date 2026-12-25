package dev.kstep.script

import dev.kstep.geometry.ShapeMeasurement

/**
 * The material of a part (ADR-0194): a label and a density in kg/m³. It is not written to STEP, has no catalogue and no
 * norm values. Experimental until 1.0.
 */
data class Material(
    val name: String,
    val densityKgPerM3: Double,
)

/** Why a part has no mass (ADR-0194). [id] is the stable name used in machine-readable output. */
enum class MassReason(
    val id: String,
) {
    NO_MATERIAL("no_material"),
    MEASUREMENT_FAILED("measurement_failed"),
    INVALID_SHAPE("invalid_shape"),
    NO_SOLID("no_solid"),
    MULTIPLE_SOLIDS("multiple_solids"),
    NO_VOLUME("no_volume"),
    OUT_OF_RANGE("out_of_range"),
}

/** Model units are millimetres: one mm³ is 1e-9 m³. */
private const val MM3_TO_M3 = 1e-9

/** The mass of a part (ADR-0194): computed, or not specified with a [MassReason]. Never zero as a placeholder. */
sealed interface PartMass {
    data class Computed(
        val kg: Double,
        val volumeMm3: Double,
    ) : PartMass

    data class NotSpecified(
        val reason: MassReason,
    ) : PartMass

    companion object {
        /**
         * The mass of a shape with [material]: density times volume. [measure] is only called when there is a material.
         * A mass is computed for exactly one valid solid with a positive volume.
         */
        fun of(
            material: Material?,
            measure: () -> ShapeMeasurement,
        ): PartMass {
            if (material == null) return NotSpecified(MassReason.NO_MATERIAL)
            val measurement =
                try {
                    measure()
                } catch (e: RuntimeException) {
                    return NotSpecified(MassReason.MEASUREMENT_FAILED)
                }
            return when {
                !measurement.valid -> NotSpecified(MassReason.INVALID_SHAPE)
                measurement.solidCount == 0 -> NotSpecified(MassReason.NO_SOLID)
                measurement.solidCount > 1 -> NotSpecified(MassReason.MULTIPLE_SOLIDS)
                else -> fromVolume(material, measurement.volume)
            }
        }

        private fun fromVolume(
            material: Material,
            volume: Double,
        ): PartMass {
            if (!volume.isFinite() || volume <= 0.0) return NotSpecified(MassReason.NO_VOLUME)
            val kg = material.densityKgPerM3 * volume * MM3_TO_M3
            if (!kg.isFinite() || kg <= 0.0) return NotSpecified(MassReason.OUT_OF_RANGE)
            return Computed(kg, volume)
        }
    }
}
