package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Subprocess-level coverage of the DXF/SVG export targets of `kstep export` (ADR-0136) with hand-built curves: neither
 * OCCT nor PlaneGCS is needed, so it runs everywhere.
 */
class CliExportSketchVectorIntegrationTest :
    StringSpec({
        val root =
            File(
                "build/cli-export-sketch-vector-test",
            ).absoluteFile.apply { deleteRecursively() }.apply { mkdirs() }
        val runner = CliProcessRunner(root)
        var counter = 0

        fun case(resource: String): File {
            val dir = File(root, "case-${counter++}").apply { mkdirs() }
            val text =
                requireNotNull(
                    CliExportSketchVectorIntegrationTest::class.java.getResourceAsStream("/$resource"),
                ) { resource }
                    .use { String(it.readBytes(), Charsets.UTF_8) }
            File(dir, "s.kstep.kts").writeText(text)
            return dir
        }

        "--all-targets writes STEP, DXF and SVG in one run and the JSON report lists them" {
            val dir = case("export-sketch-vector.kstep.kts")
            val r =
                runner.run(
                    "export",
                    File(dir, "s.kstep.kts").path,
                    "--all-targets",
                    "--output",
                    "json",
                    timeoutSeconds = 60,
                )
            r.exitCode shouldBe 0
            val dxf = File(dir, "sv.dxf").readText()
            dxf shouldStartWith "0\r\nSECTION"
            dxf shouldContain "AC1009"
            dxf shouldContain "\r\nARC\r\n"
            val svg = File(dir, "sv.svg").readText()
            svg shouldStartWith "<?xml"
            svg shouldContain "<circle cx=\"10\" cy=\"-10\" r=\"5\"/>"
            File(dir, "sv.step").readText().lines().first() shouldBe "ISO-10303-21;"
            val targets = Json.parseToJsonElement(r.stdout.trim()).jsonObject["targets"]!!.jsonArray
            targets.map { it.jsonObject["format"]!!.jsonPrimitive.content } shouldBe listOf("step", "dxf", "svg")
            targets[1].jsonObject["byteLength"]!!.jsonPrimitive.int shouldBe File(dir, "sv.dxf").length().toInt()
            targets[2].jsonObject["byteLength"]!!.jsonPrimitive.int shouldBe File(dir, "sv.svg").length().toInt()
            File(dir, "sv.dxf").readBytes().none { it < 0 } shouldBe true
        }

        "--target svg writes only the drawing, text output says Wrote" {
            val dir = case("export-sketch-vector.kstep.kts")
            val r = runner.run("export", File(dir, "s.kstep.kts").path, "--target", "svg", timeoutSeconds = 60)
            r.exitCode shouldBe 0
            r.stdout shouldContain "Wrote "
            File(dir, "sv.svg").isFile shouldBe true
            File(dir, "sv.dxf").exists() shouldBe false
            File(dir, "sv.step").exists() shouldBe false
        }

        "a DXF target without a sketch fails with sketch_required and writes nothing" {
            val dir = case("export-sketch-vector-nosketch.kstep.kts")
            val r =
                runner.run(
                    "export",
                    File(dir, "s.kstep.kts").path,
                    "--all-targets",
                    "--output",
                    "json",
                    timeoutSeconds = 60,
                )
            r.exitCode shouldBe 1
            Json
                .parseToJsonElement(r.stdout.trim())
                .jsonObject["errorKind"]!!
                .jsonPrimitive.content shouldBe
                "sketch_required"
            File(dir, "ns.dxf").exists() shouldBe false
            dir.list().orEmpty().filter { it.endsWith(".tmp") } shouldBe emptyList()
        }
    })
