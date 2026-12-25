package dev.kstep.cli

import dev.kstep.core.DslViolation
import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.CentroidKind
import dev.kstep.geometry.ShapeMeasurement
import dev.kstep.geometry.select.Point3
import dev.kstep.script.ExpectationFailure
import dev.kstep.script.ExpectationValue
import dev.kstep.script.KStepModel
import dev.kstep.step21.Part21Header
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The measurement report of `kstep export --measure` (ADR-0188), without OCCT. */
class MeasurementReportTest :
    StringSpec({
        fun measurement(
            volume: Double = 6000.0,
            valid: Boolean = true,
        ) = ShapeMeasurement(
            volume,
            2200.0,
            BoundingBox(0.0, 0.0, 0.0, 10.0, 20.0, 30.0),
            Point3(5.0, 10.0, 15.0),
            CentroidKind.VOLUME,
            valid,
            1,
        )

        fun line(
            name: String,
            m: ShapeMeasurement? = measurement(),
        ) = ShapeMeasurementLine(name, "P-D", 4, m, if (m == null) "measurement failed (X)" else null)

        "a model without a shape is reported as not available, with the reason" {
            val model =
                KStepModel(
                    Part21Header(fileName = "x.step", timestamp = "t", schemaIdentifiers = listOf("s")),
                    emptyList(),
                    emptyList<DslViolation>(),
                )
            val report = measureModel(model).shouldBeInstanceOf<MeasurementReport.Unavailable>()
            report.reason shouldContain "no shape"
            val json = measurementJson(report)
            json["available"]!!.jsonPrimitive.boolean shouldBe false
            json["reason"]!!.jsonPrimitive.content shouldContain "no shape"
        }

        "the JSON carries the values, the unit and the totals" {
            val json = measurementJson(MeasurementReport.Available(listOf(line("a"), line("b"))))
            json["available"]!!.jsonPrimitive.boolean shouldBe true
            json["unit"]!!.jsonPrimitive.content shouldBe "mm"
            val first = json["shapes"]!!.jsonArray[0].jsonObject
            first["volume"]!!.jsonPrimitive.content shouldBe "6000.0"
            first["centroidKind"]!!.jsonPrimitive.content shouldBe "volume"
            first["boundingBox"]!!.jsonObject["maxZ"]!!.jsonPrimitive.content shouldBe "30.0"
            val totals = json["totals"]!!.jsonObject
            totals["volume"]!!.jsonPrimitive.content shouldBe "12000.0"
            totals["allValid"]!!.jsonPrimitive.boolean shouldBe true
        }

        "non-finite numbers become null, never NaN or Infinity literals" {
            val bad = measurement(volume = Double.NaN).copy(area = Double.POSITIVE_INFINITY)
            val json = measurementJson(MeasurementReport.Available(listOf(line("a", bad))))
            val shape = json["shapes"]!!.jsonArray[0].jsonObject
            shape["volume"] shouldBe JsonNull
            shape["area"] shouldBe JsonNull
            json.toString().contains("NaN") shouldBe false
            json.toString().contains("Infinity") shouldBe false
        }

        "an unmeasurable shape carries an error, is left out of the totals and allValid is false" {
            val json = measurementJson(MeasurementReport.Available(listOf(line("a"), line("b", null))))
            json["shapes"]!!
                .jsonArray[1]
                .jsonObject["error"]!!
                .jsonPrimitive.content shouldContain "failed"
            json["totals"]!!.jsonObject["volume"]!!.jsonPrimitive.content shouldBe "6000.0"
            json["totals"]!!.jsonObject["allValid"]!!.jsonPrimitive.boolean shouldBe false
        }

        "an invalid shape makes allValid false" {
            val json = measurementJson(MeasurementReport.Available(listOf(line("a", measurement(valid = false)))))
            json["totals"]!!.jsonObject["allValid"]!!.jsonPrimitive.boolean shouldBe false
        }

        "names are cleaned of control characters and cut" {
            val json = measurementJson(MeasurementReport.Available(listOf(line("a\nb" + "x".repeat(500)))))
            val name =
                json["shapes"]!!
                    .jsonArray[0]
                    .jsonObject["name"]!!
                    .jsonPrimitive.content
            name.length shouldBe 200
            name.contains('\n') shouldBe false
        }

        "the text report has one line per shape" {
            val text = measurementText(MeasurementReport.Available(listOf(line("a"), line("b", null))))
            text.size shouldBe 3
            text[1] shouldContain "volume 6000.0"
        }

        "the expectations of a failed script are written with measured and expected values" {
            val array =
                expectationsJson(
                    listOf(
                        ExpectationFailure(
                            "bracket",
                            12,
                            "volume_between",
                            ExpectationValue.Scalar(Double.NaN),
                            ExpectationValue.Range(1.0, 2.0),
                        ),
                    ),
                )
            val o = array[0].jsonObject
            o["check"]!!.jsonPrimitive.content shouldBe "volume_between"
            o["actual"]!!.jsonObject["value"] shouldBe JsonNull
            o["expected"]!!.jsonObject["max"]!!.jsonPrimitive.content shouldBe "2.0"
        }
    })
