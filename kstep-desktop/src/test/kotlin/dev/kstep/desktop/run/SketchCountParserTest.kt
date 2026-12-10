package dev.kstep.desktop.run

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class SketchCountParserTest :
    StringSpec({
        "the sketch count is read from a summary and from a geometry result" {
            ErrorParser.sketchCountOf("""{"status":"success","content":"summary","sketchCount":2}""") shouldBe 2
            ErrorParser.sketchCountOf("""{"status":"success","content":"geometry","sketchCount":5}""") shouldBe 5
        }

        "a missing, negative, huge or non-numeric count is bounded to 0..1000000" {
            ErrorParser.sketchCountOf("""{"status":"success","content":"summary"}""") shouldBe 0
            ErrorParser.sketchCountOf("""{"status":"success","sketchCount":-4}""") shouldBe 0
            ErrorParser.sketchCountOf("""{"status":"success","sketchCount":999999999999}""") shouldBe 0
            ErrorParser.sketchCountOf("""{"status":"success","sketchCount":2000000}""") shouldBe 1_000_000
            ErrorParser.sketchCountOf("""{"status":"success","sketchCount":"3"}""") shouldBe 0
            ErrorParser.sketchCountOf("""{"status":"success","sketchCount":1.5}""") shouldBe 0
        }

        "an error result, garbage and a non-object give 0" {
            ErrorParser.sketchCountOf("""{"status":"error","sketchCount":3}""") shouldBe 0
            ErrorParser.sketchCountOf("not json") shouldBe 0
            ErrorParser.sketchCountOf("[1]") shouldBe 0
        }
    })
