package dev.kstep.cli

import dev.kstep.script.SketchFailure
import dev.kstep.script.SketchStatus
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** The `sketch` block of a `sketch_failed` error document is bounded: 20 details of 200 characters (ADR-0133). */
class SketchFailureJsonTest :
    StringSpec({
        "details are cut to 20 entries of 200 characters and flagged" {
            val long = "x".repeat(500)
            val failure = SketchFailure(SketchStatus.OVER_CONSTRAINED, "OVER_CONSTRAINED", 0, List(30) { long }, false)
            val json = sketchFailureJson(failure)
            json["details"]!!.jsonArray.size shouldBe 20
            json["details"]!!.jsonArray.all { it.jsonPrimitive.content.length == 200 } shouldBe true
            json["detailsTruncated"]!!.jsonPrimitive.content shouldBe "true"
            json["status"]!!.jsonPrimitive.content shouldBe "over_constrained"
            json["degreesOfFreedom"]!!.jsonPrimitive.int shouldBe 0
        }

        "control characters are replaced and short details are not flagged" {
            val failure = SketchFailure(SketchStatus.FAILED, "SOLVER_FAILED", null, listOf("a\nb\u0007c"), false)
            val json = sketchFailureJson(failure)
            json["details"]!!.jsonArray[0].jsonPrimitive.content shouldBe "a b c"
            json["detailsTruncated"]!!.jsonPrimitive.content shouldBe "false"
        }
    })
