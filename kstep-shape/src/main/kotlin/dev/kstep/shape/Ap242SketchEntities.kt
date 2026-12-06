package dev.kstep.shape

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value

/**
 * Handwritten AP242 MIM geometry instances for sketch export (ADR-0116). Like [Ap242ShapeBridgeEntities] these stay
 * untyped Part-21 instances; every id is handed in by the caller so numbering stays deterministic.
 */
internal object Ap242SketchEntities {
    /**
     * A Part-21 REAL for [value]: always with a decimal point (`5.` not `5`), exponent as `E` (`1.E-7`), negative zero as
     * `0.`. Independent of the default locale (`Double.toString` never uses one).
     */
    fun real(value: Double): Part21Value.Num {
        require(value.isFinite()) { "a non-finite number cannot be written" }
        if (value == 0.0) return Part21Value.Num("0.")
        val text = value.toString()
        val e = text.indexOf('E')
        val mantissa = if (e < 0) text else text.substring(0, e)
        val exponent = if (e < 0) "" else text.substring(e)
        val trimmed = if (mantissa.endsWith(".0")) mantissa.dropLast(1) else mantissa
        return Part21Value.Num(trimmed + exponent)
    }

    private fun reals(vararg values: Double): Part21Value = Part21Value.ListValue(values.map { real(it) })

    fun cartesianPoint(
        id: Int,
        x: Double,
        y: Double,
        z: Double = 0.0,
    ): Part21SimpleInstance = Part21SimpleInstance(id, "CARTESIAN_POINT", listOf(Part21Value.Str(""), reals(x, y, z)))

    fun direction(
        id: Int,
        x: Double,
        y: Double,
        z: Double = 0.0,
    ): Part21SimpleInstance = Part21SimpleInstance(id, "DIRECTION", listOf(Part21Value.Str(""), reals(x, y, z)))

    fun vector(
        id: Int,
        directionId: Int,
        magnitude: Double,
    ): Part21SimpleInstance =
        Part21SimpleInstance(id, "VECTOR", listOf(Part21Value.Str(""), Part21Value.Ref(directionId), real(magnitude)))

    fun line(
        id: Int,
        pointId: Int,
        vectorId: Int,
    ): Part21SimpleInstance =
        Part21SimpleInstance(
            id,
            "LINE",
            listOf(Part21Value.Str(""), Part21Value.Ref(pointId), Part21Value.Ref(vectorId)),
        )

    fun axis2Placement3d(
        id: Int,
        locationId: Int,
        axisId: Int,
        refDirectionId: Int,
    ): Part21SimpleInstance =
        Part21SimpleInstance(
            id,
            "AXIS2_PLACEMENT_3D",
            listOf(
                Part21Value.Str(""),
                Part21Value.Ref(locationId),
                Part21Value.Ref(axisId),
                Part21Value.Ref(refDirectionId),
            ),
        )

    fun circle(
        id: Int,
        placementId: Int,
        radius: Double,
    ): Part21SimpleInstance =
        Part21SimpleInstance(id, "CIRCLE", listOf(Part21Value.Str(""), Part21Value.Ref(placementId), real(radius)))

    /**
     * A line trimmed by its parameter: `PARAMETER_VALUE(0.)` to `PARAMETER_VALUE(length)`, same sense as the line. A
     * `LINE` is `point + t * vector` (the vector's magnitude scales t), so [length] is a length only for a unit vector.
     */
    fun trimmedLineByParameter(
        id: Int,
        lineId: Int,
        length: Double,
    ): Part21SimpleInstance =
        Part21SimpleInstance(
            id,
            "TRIMMED_CURVE",
            listOf(
                Part21Value.Str(""),
                Part21Value.Ref(lineId),
                Part21Value.ListValue(listOf(Part21Value.Typed("PARAMETER_VALUE", listOf(real(0.0))))),
                Part21Value.ListValue(listOf(Part21Value.Typed("PARAMETER_VALUE", listOf(real(length))))),
                Part21Value.Enumeration("T"),
                Part21Value.Enumeration("PARAMETER"),
            ),
        )

    /** A circle trimmed by two Cartesian points; [senseAgreement] `true` runs counter-clockwise from start to end. */
    fun trimmedCurveByPoints(
        id: Int,
        basisCurveId: Int,
        startPointId: Int,
        endPointId: Int,
        senseAgreement: Boolean,
    ): Part21SimpleInstance =
        Part21SimpleInstance(
            id,
            "TRIMMED_CURVE",
            listOf(
                Part21Value.Str(""),
                Part21Value.Ref(basisCurveId),
                Part21Value.ListValue(listOf(Part21Value.Ref(startPointId))),
                Part21Value.ListValue(listOf(Part21Value.Ref(endPointId))),
                Part21Value.Enumeration(if (senseAgreement) "T" else "F"),
                Part21Value.Enumeration("CARTESIAN"),
            ),
        )

    fun geometricCurveSet(
        id: Int,
        curveIds: List<Int>,
    ): Part21SimpleInstance =
        Part21SimpleInstance(
            id,
            "GEOMETRIC_CURVE_SET",
            listOf(Part21Value.Str(""), Part21Value.ListValue(curveIds.map { Part21Value.Ref(it) })),
        )

    fun wireframeRepresentation(
        id: Int,
        itemIds: List<Int>,
        contextId: Int,
    ): Part21SimpleInstance =
        Part21SimpleInstance(
            id,
            "GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION",
            listOf(
                Part21Value.Str(""),
                Part21Value.ListValue(itemIds.map { Part21Value.Ref(it) }),
                Part21Value.Ref(contextId),
            ),
        )

    /** Number of instances [unitContext] writes: length unit, angle unit, solid angle unit, uncertainty, context. */
    const val UNIT_CONTEXT_INSTANCES: Int = 5

    /**
     * The geometric representation context with millimetre/radian/steradian units and a `1.E-07` distance uncertainty,
     * mirroring OCCT's own output. Ids `first..first+4`; the context is the LAST one (`first + 4`).
     */
    fun unitContext(first: Int): List<dev.kstep.step21.Part21EntityInstance> {
        val length = first
        val angle = first + 1
        val solidAngle = first + 2
        val uncertainty = first + 3
        val context = first + 4

        fun complex(
            id: Int,
            vararg parts: Part21InstancePart,
        ) = Part21ComplexInstance(id, parts.toList())
        return listOf(
            complex(
                length,
                Part21InstancePart("LENGTH_UNIT", emptyList()),
                Part21InstancePart("NAMED_UNIT", listOf(Part21Value.Derived)),
                Part21InstancePart(
                    "SI_UNIT",
                    listOf(Part21Value.Enumeration("MILLI"), Part21Value.Enumeration("METRE")),
                ),
            ),
            complex(
                angle,
                Part21InstancePart("NAMED_UNIT", listOf(Part21Value.Derived)),
                Part21InstancePart("PLANE_ANGLE_UNIT", emptyList()),
                Part21InstancePart("SI_UNIT", listOf(Part21Value.Unset, Part21Value.Enumeration("RADIAN"))),
            ),
            complex(
                solidAngle,
                Part21InstancePart("NAMED_UNIT", listOf(Part21Value.Derived)),
                Part21InstancePart("SI_UNIT", listOf(Part21Value.Unset, Part21Value.Enumeration("STERADIAN"))),
                Part21InstancePart("SOLID_ANGLE_UNIT", emptyList()),
            ),
            Part21SimpleInstance(
                uncertainty,
                "UNCERTAINTY_MEASURE_WITH_UNIT",
                listOf(
                    Part21Value.Typed("LENGTH_MEASURE", listOf(Part21Value.Num("1.E-07"))),
                    Part21Value.Ref(length),
                    Part21Value.Str("distance_accuracy_value"),
                    Part21Value.Str("confusion accuracy"),
                ),
            ),
            complex(
                context,
                Part21InstancePart("GEOMETRIC_REPRESENTATION_CONTEXT", listOf(Part21Value.Num("3"))),
                Part21InstancePart(
                    "GLOBAL_UNCERTAINTY_ASSIGNED_CONTEXT",
                    listOf(Part21Value.ListValue(listOf(Part21Value.Ref(uncertainty)))),
                ),
                Part21InstancePart(
                    "GLOBAL_UNIT_ASSIGNED_CONTEXT",
                    listOf(
                        Part21Value.ListValue(
                            listOf(Part21Value.Ref(length), Part21Value.Ref(angle), Part21Value.Ref(solidAngle)),
                        ),
                    ),
                ),
                Part21InstancePart(
                    "REPRESENTATION_CONTEXT",
                    listOf(Part21Value.Str("Context #1"), Part21Value.Str("3D Context with UNIT and UNCERTAINTY")),
                ),
            ),
        )
    }
}
