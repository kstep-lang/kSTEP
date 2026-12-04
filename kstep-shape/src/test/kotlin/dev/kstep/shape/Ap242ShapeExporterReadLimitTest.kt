package dev.kstep.shape

import dev.kstep.step21.Part21LimitExceededException
import dev.kstep.step21.Part21ReadLimits
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

private val SOURCE =
    "ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION((''),'2;1');\n" +
        "FILE_NAME('n','t',('a'),('o'),'','','');\nFILE_SCHEMA(('S'));\nENDSEC;\nDATA;\n" +
        "#1=A();\n#2=A();\nENDSEC;\nEND-ISO-10303-21;\n"

/** The exporter's context around a tripped reader limit (ADR-0104), with injected small limits. */
class Ap242ShapeExporterReadLimitTest :
    StringSpec({
        "a shape above the limit is named, the type stays Part21LimitExceededException" {
            val e =
                shouldThrow<Part21LimitExceededException> {
                    Ap242ShapeExporter.readShapeText(SOURCE, "Gear wheel", Part21ReadLimits(10_000, 1))
                }
            e.message shouldContain "geometry of shape 'Gear wheel'"
            e.message shouldContain "1 instances"
            e.message shouldContain "split the part"
        }

        "a long shape name with control characters is shortened and cleaned" {
            val e =
                shouldThrow<Part21LimitExceededException> {
                    Ap242ShapeExporter.readShapeText(SOURCE, "a\n" + "b".repeat(5_000), Part21ReadLimits(10_000, 1))
                }
            (e.message!!.length < 400) shouldBe true
            e.message shouldNotContain "\n"
        }

        "a shape within the limit is read" {
            Ap242ShapeExporter.readShapeText(SOURCE, "ok", Part21ReadLimits(10_000, 2)).instances.size shouldBe 2
        }
    })
