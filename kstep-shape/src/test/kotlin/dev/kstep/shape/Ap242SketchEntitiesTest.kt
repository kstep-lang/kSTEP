package dev.kstep.shape

import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21Document
import dev.kstep.step21.Part21Value
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class Ap242SketchEntitiesTest :
    StringSpec({
        fun render(vararg instances: dev.kstep.step21.Part21EntityInstance): List<String> =
            Part21Document(SketchFixtures.header(), instances.toList())
                .render()
                .lines()
                .filter { it.startsWith("#") }

        "real writes a decimal point, E exponents and no negative zero" {
            Ap242SketchEntities.real(0.0) shouldBe Part21Value.Num("0.")
            Ap242SketchEntities.real(-0.0) shouldBe Part21Value.Num("0.")
            Ap242SketchEntities.real(5.0) shouldBe Part21Value.Num("5.")
            Ap242SketchEntities.real(-2.5) shouldBe Part21Value.Num("-2.5")
            Ap242SketchEntities.real(1e-7) shouldBe Part21Value.Num("1.E-7")
            Ap242SketchEntities.real(1e21) shouldBe Part21Value.Num("1.E21")
            Ap242SketchEntities.real(0.1 + 0.2) shouldBe Part21Value.Num("0.30000000000000004")
            Ap242SketchEntities.real(123456.789) shouldBe Part21Value.Num("123456.789")
        }

        "real is independent of the default locale" {
            val saved = java.util.Locale.getDefault()
            try {
                java.util.Locale.setDefault(java.util.Locale.GERMANY)
                Ap242SketchEntities.real(2.5) shouldBe Part21Value.Num("2.5")
            } finally {
                java.util.Locale.setDefault(saved)
            }
        }

        "point, direction, vector and line render the expected text" {
            render(
                Ap242SketchEntities.cartesianPoint(1, 0.0, 0.0),
                Ap242SketchEntities.direction(2, 0.6, 0.8),
                Ap242SketchEntities.vector(3, 2, 50.0),
                Ap242SketchEntities.line(4, 1, 3),
            ) shouldBe
                listOf(
                    "#1=CARTESIAN_POINT('',(0.,0.,0.));",
                    "#2=DIRECTION('',(0.6,0.8,0.));",
                    "#3=VECTOR('',#2,50.);",
                    "#4=LINE('',#1,#3);",
                )
        }

        "placement and circle render the expected text" {
            render(
                Ap242SketchEntities.axis2Placement3d(5, 1, 2, 3),
                Ap242SketchEntities.circle(6, 5, 5.0),
            ) shouldBe listOf("#5=AXIS2_PLACEMENT_3D('',#1,#2,#3);", "#6=CIRCLE('',#5,5.);")
        }

        "trimmed curves render parameter and cartesian trimming" {
            render(
                Ap242SketchEntities.trimmedLineByParameter(7, 4, 50.0),
                Ap242SketchEntities.trimmedCurveByPoints(8, 6, 1, 2, true),
                Ap242SketchEntities.trimmedCurveByPoints(9, 6, 1, 2, false),
            ) shouldBe
                listOf(
                    "#7=TRIMMED_CURVE('',#4,(PARAMETER_VALUE(0.)),(PARAMETER_VALUE(50.)),.T.,.PARAMETER.);",
                    "#8=TRIMMED_CURVE('',#6,(#1),(#2),.T.,.CARTESIAN.);",
                    "#9=TRIMMED_CURVE('',#6,(#1),(#2),.F.,.CARTESIAN.);",
                )
        }

        "curve set and wireframe representation render the expected text" {
            render(
                Ap242SketchEntities.geometricCurveSet(10, listOf(7, 8)),
                Ap242SketchEntities.wireframeRepresentation(11, listOf(5, 10), 20),
            ) shouldBe
                listOf(
                    "#10=GEOMETRIC_CURVE_SET('',(#7,#8));",
                    "#11=GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION('',(#5,#10),#20);",
                )
        }

        "the unit context mirrors the OCCT output" {
            val instances = Ap242SketchEntities.unitContext(20)
            instances.size shouldBe Ap242SketchEntities.UNIT_CONTEXT_INSTANCES
            instances.last().shouldBeComplex()
            render(*instances.toTypedArray()) shouldBe
                listOf(
                    "#20=(LENGTH_UNIT() NAMED_UNIT(*) SI_UNIT(.MILLI.,.METRE.));",
                    "#21=(NAMED_UNIT(*) PLANE_ANGLE_UNIT() SI_UNIT(\$,.RADIAN.));",
                    "#22=(NAMED_UNIT(*) SI_UNIT(\$,.STERADIAN.) SOLID_ANGLE_UNIT());",
                    "#23=UNCERTAINTY_MEASURE_WITH_UNIT(LENGTH_MEASURE(1.E-07),#20,'distance_accuracy_value','confusion accuracy');",
                    "#24=(GEOMETRIC_REPRESENTATION_CONTEXT(3) GLOBAL_UNCERTAINTY_ASSIGNED_CONTEXT((#23)) " +
                        "GLOBAL_UNIT_ASSIGNED_CONTEXT((#20,#21,#22)) " +
                        "REPRESENTATION_CONTEXT('Context #1','3D Context with UNIT and UNCERTAINTY'));",
                )
        }
    })

private fun dev.kstep.step21.Part21EntityInstance.shouldBeComplex() {
    (this is Part21ComplexInstance) shouldBe true
}
