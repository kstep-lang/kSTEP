package dev.kstep.shape

import dev.kstep.shape.pmi.millimetreContext
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21InstancePart
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

private fun complex(
    id: Int,
    vararg parts: Pair<String, List<Part21Value>>,
) = Part21ComplexInstance(id, parts.map { Part21InstancePart(it.first, it.second) })

private fun metre(
    id: Int,
    prefix: Part21Value = Part21Value.Unset,
) = complex(
    id,
    "LENGTH_UNIT" to emptyList(),
    "NAMED_UNIT" to listOf(Part21Value.Derived),
    "SI_UNIT" to listOf(prefix, Part21Value.Enumeration("METRE")),
)

private fun conversion(
    id: Int,
    measureId: Int,
) = complex(
    id,
    "CONVERSION_BASED_UNIT" to listOf(Part21Value.Str("INCH"), Part21Value.Ref(measureId)),
    "LENGTH_UNIT" to emptyList(),
    "NAMED_UNIT" to listOf(Part21Value.Unset),
)

private fun measure(
    id: Int,
    lexeme: String,
    baseId: Int,
) = Part21SimpleInstance(
    id,
    "LENGTH_MEASURE_WITH_UNIT",
    listOf(Part21Value.Typed("LENGTH_MEASURE", listOf(Part21Value.Num(lexeme))), Part21Value.Ref(baseId)),
)

private fun map(vararg instances: Part21EntityInstance) = instances.associateBy { it.id }

class Ap242UnitsFactorTest :
    StringSpec({
        "SI prefixes give millimetres per unit" {
            Ap242Units.lengthFactorToMm(map(metre(1)), 1) shouldBe 1000.0
            Ap242Units.lengthFactorToMm(map(metre(1, Part21Value.Enumeration("MILLI"))), 1) shouldBe 1.0
            Ap242Units.lengthFactorToMm(map(metre(1, Part21Value.Enumeration("CENTI"))), 1) shouldBe 10.0
            Ap242Units.lengthFactorToMm(map(metre(1, Part21Value.Enumeration("NONSENSE"))), 1) shouldBe null
        }

        "a conversion based unit on an SI metre is resolved, one level only" {
            val inch = map(conversion(1, 2), measure(2, "25.4", 3), metre(3, Part21Value.Enumeration("MILLI")))
            Ap242Units.lengthFactorToMm(inch, 1)!! shouldBe (25.4 plusOrMinus 1e-12)
            // a cycle: the base is the conversion unit itself
            Ap242Units.lengthFactorToMm(map(conversion(1, 2), measure(2, "25.4", 1)), 1) shouldBe null
        }

        "zero, negative and infinite factors are not usable" {
            for (lexeme in listOf("0.0", "-1.0", "1E999")) {
                val units = map(conversion(1, 2), measure(2, lexeme, 3), metre(3))
                Ap242Units.lengthFactorToMm(units, 1) shouldBe null
            }
        }

        "overlong lexemes and complex instances with very many parts are not resolved" {
            val long = map(conversion(1, 2), measure(2, "1".repeat(65), 3), metre(3))
            Ap242Units.lengthFactorToMm(long, 1) shouldBe null
            val filler = Array(20) { "FILLER_$it" to emptyList<Part21Value>() }
            val wide =
                complex(
                    1,
                    "LENGTH_UNIT" to emptyList(),
                    "SI_UNIT" to listOf(Part21Value.Unset, Part21Value.Enumeration("METRE")),
                    *filler,
                )
            Ap242Units.lengthFactorToMm(map(wide), 1) shouldBe null
        }

        "a context needs exactly one resolvable length unit" {
            val ok = millimetreContext(1, 2).associateBy { it.id }
            Ap242Units.contextLengthFactorToMm(ok, 1) shouldBe 1.0
            Ap242Units.contextLengthFactorToMm(ok, 2) shouldNotBe 1.0

            fun context(vararg units: Int) =
                complex(
                    1,
                    "GLOBAL_UNIT_ASSIGNED_CONTEXT" to
                        listOf(Part21Value.ListValue(units.map { Part21Value.Ref(it) })),
                )
            Ap242Units.contextLengthFactorToMm(map(context(), metre(2)), 1) shouldBe null
            Ap242Units.contextLengthFactorToMm(map(context(2, 3), metre(2), metre(3)), 1) shouldBe null
            Ap242Units.contextLengthFactorToMm(map(context(9)), 1) shouldBe null
        }

        "plane angle units: radian and degree are resolved, a prefix, two units and a cycle are not" {
            fun radian(
                id: Int,
                prefix: Part21Value = Part21Value.Unset,
            ) = complex(
                id,
                "NAMED_UNIT" to listOf(Part21Value.Derived),
                "PLANE_ANGLE_UNIT" to emptyList(),
                "SI_UNIT" to listOf(prefix, Part21Value.Enumeration("RADIAN")),
            )

            fun degree(
                id: Int,
                measureId: Int,
            ) = complex(
                id,
                "CONVERSION_BASED_UNIT" to listOf(Part21Value.Str("DEGREE"), Part21Value.Ref(measureId)),
                "NAMED_UNIT" to listOf(Part21Value.Unset),
                "PLANE_ANGLE_UNIT" to emptyList(),
            )

            fun angle(
                id: Int,
                baseId: Int,
            ) = Part21SimpleInstance(
                id,
                "PLANE_ANGLE_MEASURE_WITH_UNIT",
                listOf(
                    Part21Value.Typed("PLANE_ANGLE_MEASURE", listOf(Part21Value.Num("0.017453292519943295"))),
                    Part21Value.Ref(baseId),
                ),
            )

            fun context(vararg units: Int) =
                complex(
                    100,
                    "GLOBAL_UNIT_ASSIGNED_CONTEXT" to
                        listOf(Part21Value.ListValue(units.map { Part21Value.Ref(it) })),
                )

            Ap242Units.contextAngleFactorToDegrees(map(radian(1), context(1)), 100)!! shouldBe
                (57.29577951308232 plusOrMinus 1e-9)
            val converted = map(degree(1, 2), angle(2, 3), radian(3), context(1))
            Ap242Units.contextAngleFactorToDegrees(converted, 100)!! shouldBe (1.0 plusOrMinus 1e-12)
            val milli = map(radian(1, Part21Value.Enumeration("MILLI")), context(1))
            Ap242Units.contextAngleFactorToDegrees(milli, 100) shouldBe null
            Ap242Units.contextAngleFactorToDegrees(map(radian(1), radian(2), context(1, 2)), 100) shouldBe null
            Ap242Units.contextAngleFactorToDegrees(map(degree(1, 2), angle(2, 1), context(1)), 100) shouldBe null
            Ap242Units.contextAngleFactorToDegrees(map(metre(1), context(1)), 100) shouldBe null
        }
    })
