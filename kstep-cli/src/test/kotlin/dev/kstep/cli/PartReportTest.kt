package dev.kstep.cli

import dev.kstep.script.FeatureOutcome
import dev.kstep.script.FeatureRecord
import dev.kstep.script.ParamInfo
import dev.kstep.script.ParamType
import dev.kstep.script.PartSummary
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.seconds

/** The `partReport` object of the export worker (ADR-0193). */
class PartReportTest :
    StringSpec({
        fun parameter(
            part: String,
            name: String,
            unit: String = "mm",
        ) = ParamInfo(part, name, ParamType.DOUBLE, 1.5, 2.5, null, null, unit, true)

        fun JsonObject.text(key: String) = this[key]!!.jsonPrimitive.content

        fun JsonObject.parts() = this["parts"]!!.jsonArray.map { it.jsonObject }

        "the form of a part" {
            val report =
                partReportJson(
                    listOf(
                        PartSummary(
                            "P",
                            "plate",
                            listOf(
                                FeatureRecord("a", 1, 7, FeatureOutcome.Ok),
                                FeatureRecord("b", 2, 7, FeatureOutcome.Failed("boom\n" + "x".repeat(400))),
                            ),
                        ),
                    ),
                    listOf(ParamInfo("P", "holes", ParamType.INT, 6, 4, 1, 8, "", false)),
                )
            val part = report.parts().single()
            part.keys shouldBe setOf("id", "name", "parameters", "features")
            val p = part["parameters"]!!.jsonArray.single().jsonObject
            p.keys shouldBe setOf("name", "type", "value", "default", "min", "max", "unit", "overridden")
            p.text("type") shouldBe "int"
            p["value"]!!.jsonPrimitive.content shouldBe "6"
            val (ok, failed) = part["features"]!!.jsonArray.map { it.jsonObject }
            ok.keys shouldBe setOf("name", "index", "outcome")
            failed.text("outcome") shouldBe "failed"
            failed.text("message").length shouldBe 200
            failed.text("message").startsWith("boomx") shouldBe true
            report["partsOmitted"]!!.jsonPrimitive.int shouldBe 0
            report["featuresOmitted"]!!.jsonPrimitive.int shouldBe 0
        }

        "a double without a range has explicit nulls" {
            val p =
                partReportJson(listOf(PartSummary("P", "p", emptyList())), listOf(parameter("P", "w")))
                    .parts()
                    .single()["parameters"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            p["min"] shouldBe JsonNull
            p["max"] shouldBe JsonNull
        }

        "at most 64 parts, and a part with parameters far behind stays in its place".config(timeout = 30.seconds) {
            val parts =
                (1..120).map { PartSummary("P$it", "n", listOf(FeatureRecord("f", 1, 0, FeatureOutcome.Ok))) }
            val report = partReportJson(parts, listOf(parameter("P100", "w")))
            val ids = report.parts().map { it.text("id") }
            ids.size shouldBe 64
            ids.last() shouldBe "P100"
            ids.first() shouldBe "P1"
            report["partsOmitted"]!!.jsonPrimitive.int shouldBe 56
            report["featuresOmitted"]!!.jsonPrimitive.int shouldBe 56
        }

        "at most 512 features across all parts".config(timeout = 30.seconds) {
            val features = (1..200).map { FeatureRecord("f$it", it, 0, FeatureOutcome.Ok) }
            val report = partReportJson((1..4).map { PartSummary("P$it", "n", features) }, emptyList())
            report.parts().sumOf { it["features"]!!.jsonArray.size } shouldBe MAX_REPORTED_FEATURES
            report["featuresOmitted"]!!.jsonPrimitive.int shouldBe 800 - MAX_REPORTED_FEATURES
        }

        "asciiJson escapes every non-ASCII unit and keeps the meaning" {
            val original = """{"a":"ä€😀 \ud800x"}""".replace("\\ud800", "\ud800")
            val escaped = asciiJson(original)
            escaped.all { it.code < 128 } shouldBe true
            Json.parseToJsonElement(escaped) shouldBe Json.parseToJsonElement(original)
            asciiJson("""{"a":1}""") shouldBe """{"a":1}"""
        }

        "the worst case stays well below the 1 MiB the reader accepts".config(timeout = 60.seconds) {
            val wide = "\u00e4"
            val features =
                (1..256).map {
                    FeatureRecord(wide.repeat(128), it, 0, FeatureOutcome.Failed(wide.repeat(512)))
                }
            val parts = (1..100).map { PartSummary("$it" + wide.repeat(197), wide.repeat(256), features) }
            val parameters =
                parts.take(8).flatMap { part ->
                    (1..64).map { parameter(part.id, "p".repeat(62) + "$it", wide.repeat(16)) }
                }
            val size = asciiJson(partReportJson(parts, parameters).toString()).length
            (size < McpScriptRunner.MAX_STDOUT_BYTES * 3 / 4) shouldBe true
        }
    })
