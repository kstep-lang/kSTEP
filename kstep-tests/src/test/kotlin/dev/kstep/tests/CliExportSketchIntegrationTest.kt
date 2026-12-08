package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** `kstep export` of a script that registers `sketchShape(...)` (ADR-0130), through the real CLI subprocess. */
class CliExportSketchIntegrationTest :
    StringSpec({
        val workDir = File("build/cli-export-sketch-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val planeGcs = PlaneGcsSolver.availability() is PlaneGcsAvailability.Available

        fun copyFixture(name: String): File {
            val target = File(workDir, name)
            requireNotNull(CliExportSketchIntegrationTest::class.java.getResourceAsStream("/$name")) {
                "test resource /$name not found on classpath"
            }.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
            return target
        }

        "hand-built curves are exported as wireframe geometry without any native bridge" {
            val script = copyFixture("export-sketch-handbuilt.kstep.kts")
            val out = File(workDir, "handbuilt.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--require-geometry")
            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe "Exported 2 sketch curve(s) as wireframe geometry to ${out.name}"
            val text = out.readText()
            text shouldContain "GEOMETRIC_CURVE_SET"
            text shouldContain "GEOMETRICALLY_BOUNDED_WIREFRAME_SHAPE_REPRESENTATION"
        }

        "--output json reports curveCount and the sketch flag" {
            val script = copyFixture("export-sketch-handbuilt.kstep.kts")
            val out = File(workDir, "handbuilt-json.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]!!.jsonPrimitive.content shouldBe "success"
            val geometry = json["geometry"]!!.jsonObject
            geometry["curveCount"]!!.jsonPrimitive.int shouldBe 2
            geometry["sketch"]!!.jsonPrimitive.content shouldBe "true"
            geometry["shapeCount"]!!.jsonPrimitive.int shouldBe 0
        }

        "a solved sketch is exported as four wireframe lines".config(enabled = planeGcs) {
            val script = copyFixture("export-sketch-wireframe.kstep.kts")
            val out = File(workDir, "wireframe.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name)
            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe "Exported 4 sketch curve(s) as wireframe geometry to ${out.name}"
            out.readText() shouldContain "GEOMETRIC_CURVE_SET"
        }

        listOf(
            "export-sketch-nan" to "non-finite",
            "export-sketch-huge" to "limit",
            "export-sketch-empty" to "",
        ).forEach { (name, _) ->
            "$name exits 1, writes no file and reports a structured error" {
                val script = copyFixture("$name.kstep.kts")
                val out = File(workDir, "$name.step").apply { delete() }
                val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
                result.exitCode shouldBe 1
                val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
                json["status"]!!.jsonPrimitive.content shouldBe "error"
                json["errorKind"]!!.jsonPrimitive.content shouldBe "geometry_export_failed"
                (result.stdout + result.stderr) shouldNotContain "\tat "
                out.exists() shouldBe false
            }
        }

        "a sketch together with shape(...) is rejected and writes no file".config(enabled = occt) {
            val script = copyFixture("export-sketch-with-shape.kstep.kts")
            val out = File(workDir, "mixed.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["errorKind"]!!.jsonPrimitive.content shouldBe "sketch_with_shapes_unsupported"
            out.exists() shouldBe false
        }
    })
