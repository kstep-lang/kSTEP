package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.sketch.SketchCurve

/** The length unit the numbers of a sketch are written in. Sketch numbers are unitless; ADR-0116 fixes millimetres. */
enum class SketchLengthUnit { MILLIMETRE, }

/**
 * One AP242 product definition coupled to the curves of one solved sketch (ADR-0116), the sketch counterpart of
 * [ShapeAssignment]. [productDefinition] must already be a fully validated instance; [Ap242SketchExporter] performs no
 * `kstep-core` validation of its own, only checks of the numbers.
 */
data class SketchAssignment(
    val productDefinition: ProductDefinition,
    val curves: List<SketchCurve>,
    /** The `name` of the emitted `PRODUCT_DEFINITION_SHAPE`; printable ASCII without a backslash. */
    val shapeName: String = "",
    val unit: SketchLengthUnit = SketchLengthUnit.MILLIMETRE,
    /** Free degrees of freedom the solved sketch had left (0 for a fully constrained one); informational only. */
    val degreesOfFreedom: Int = 0,
) {
    init {
        require(degreesOfFreedom >= 0) { "degreesOfFreedom must not be negative" }
    }
}
