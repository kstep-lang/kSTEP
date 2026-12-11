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
import kotlinx.serialization.json.jsonArray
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

        "single-sketch JSON keeps exactly the v0.8.0 shape: no sketchCount key" {
            val script = copyFixture("export-sketch-handbuilt.kstep.kts")
            val out = File(workDir, "handbuilt-keys.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 0
            val geometry = Json.parseToJsonElement(result.stdout.trim()).jsonObject["geometry"]!!.jsonObject
            geometry.keys shouldBe
                setOf("merged", "shapeCount", "placementCount", "usageCount", "curveCount", "sketch", "occt")
            geometry["merged"]!!.jsonPrimitive.content shouldBe "true"
        }

        "two sketches are exported as two products, text and JSON" {
            val script = copyFixture("export-sketch-two.kstep.kts")
            val out = File(workDir, "two.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--require-geometry")
            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe "Exported 2 sketch(es) with 3 curve(s) as wireframe geometry to ${out.name}"
            val text = out.readText()
            Regex("GEOMETRIC_CURVE_SET").findAll(text).count() shouldBe 2
            Regex("APPLICATION_PROTOCOL_DEFINITION").findAll(text).count() shouldBe 1

            out.delete()
            val json = runner.run("export", script.name, "--out", out.name, "--output", "json")
            json.exitCode shouldBe 0
            val geometry = Json.parseToJsonElement(json.stdout.trim()).jsonObject["geometry"]!!.jsonObject
            geometry["sketchCount"]!!.jsonPrimitive.int shouldBe 2
            geometry["curveCount"]!!.jsonPrimitive.int shouldBe 3
            geometry["shapeCount"]!!.jsonPrimitive.int shouldBe 0
        }

        "a sketch next to root(...) writes the product structure and the wireframe" {
            val script = copyFixture("export-sketch-with-root.kstep.kts")
            val out = File(workDir, "with-root.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name)
            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe
                "Exported 1 root(s) and 1 sketch(es) with 2 curve(s) as wireframe geometry to ${out.name}"
            val text = out.readText()
            text shouldContain "PRODUCT_DEFINITION('PLAIN-D'"
            text shouldContain "PRODUCT_DEFINITION('SK-A-D'"
            text shouldContain "GEOMETRIC_CURVE_SET"
        }

        "the same product definition in two sketches exits 1 and writes no file" {
            val script = copyFixture("export-sketch-duplicate-pd.kstep.kts")
            val out = File(workDir, "dup.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["errorKind"]!!.jsonPrimitive.content shouldBe "geometry_export_failed"
            json["message"]!!.jsonPrimitive.content shouldContain "SK-DUP-D"
            out.exists() shouldBe false
        }

        "a sketch and a box are written as two products in one file".config(enabled = occt) {
            val script = copyFixture("export-sketch-and-box.kstep.kts")
            val out = File(workDir, "and-box.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--require-geometry")
            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe
                "Exported 1 root(s) with 1 geometric shape(s) and 1 sketch(es) (2 curve(s)) to ${out.name}"
            val text = out.readText()
            text shouldContain "MANIFOLD_SOLID_BREP"
            text shouldContain "GEOMETRIC_CURVE_SET"
            Regex("=PRODUCT_DEFINITION_SHAPE\\(").findAll(text).count() shouldBe 2
            Regex("=APPLICATION_PROTOCOL_DEFINITION\\(").findAll(text).count() shouldBe 1
            text shouldNotContain "CONTEXT_DEPENDENT_SHAPE_REPRESENTATION"

            out.delete()
            val json = runner.run("export", script.name, "--out", out.name, "--output", "json")
            val geometry = Json.parseToJsonElement(json.stdout.trim()).jsonObject["geometry"]!!.jsonObject
            geometry["sketchCount"]!!.jsonPrimitive.int shouldBe 1
            geometry["shapeCount"]!!.jsonPrimitive.int shouldBe 1
            geometry["curveCount"]!!.jsonPrimitive.int shouldBe 2
        }

        "a placed and coloured sketch product is exported without any native bridge (ADR-0144)" {
            val script = copyFixture("export-sketch-placed-only.kstep.kts")
            val out = File(workDir, "placed-only.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json", "--require-geometry")
            result.exitCode shouldBe 0
            val geometry = Json.parseToJsonElement(result.stdout.trim()).jsonObject["geometry"]!!.jsonObject
            geometry["usageCount"]!!.jsonPrimitive.int shouldBe 1
            geometry["placementCount"]!!.jsonPrimitive.int shouldBe 1
            geometry["curveCount"]!!.jsonPrimitive.int shouldBe 2
            val text = out.readText()
            Regex("=CONTEXT_DEPENDENT_SHAPE_REPRESENTATION\\(").findAll(text).count() shouldBe 1
            Regex("=CURVE_STYLE\\(").findAll(text).count() shouldBe 1
            Regex("=STYLED_ITEM\\(").findAll(text).count() shouldBe 2
        }

        "the same sketch usage placed twice fails closed and writes no file" {
            val script = copyFixture("export-sketch-placed-twice.kstep.kts")
            val out = File(workDir, "placed-twice.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["errorKind"]!!.jsonPrimitive.content shouldBe "geometry_export_failed"
            json["message"]!!.jsonPrimitive.content shouldContain "placed more than once"
            out.exists() shouldBe false
        }

        "a placed and coloured sketch product beside a placed box is written (ADR-0144)".config(enabled = occt) {
            val script = copyFixture("export-sketch-placed.kstep.kts")
            val out = File(workDir, "placed.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 0
            val geometry = Json.parseToJsonElement(result.stdout.trim()).jsonObject["geometry"]!!.jsonObject
            geometry["usageCount"]!!.jsonPrimitive.int shouldBe 2
            val text = out.readText()
            text shouldContain "MANIFOLD_SOLID_BREP"
            Regex("=CURVE_STYLE\\(").findAll(text).count() shouldBe 1
        }

        "one product definition bound to a sketch and a shape is rejected and writes no file".config(enabled = occt) {
            val script = copyFixture("export-sketch-with-shape.kstep.kts")
            val out = File(workDir, "mixed.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["errorKind"]!!.jsonPrimitive.content shouldBe "geometry_export_failed"
            json["message"]!!.jsonPrimitive.content shouldContain "both a shape and a sketch"
            out.exists() shouldBe false
        }

        "an under-constrained sketch reports sketch_failed with a sketch block and writes no file" {
            val script = copyFixture("hello-sketch-unconstrained.kstep.kts")
            val out = File(workDir, "under.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["errorKind"]!!.jsonPrimitive.content shouldBe "sketch_failed"
            json["code"]!!.jsonPrimitive.content shouldBe "KSTEP-S-010"
            val sketch = json["sketch"]!!.jsonObject
            sketch["status"]!!.jsonPrimitive.content shouldBe "under_constrained"
            sketch["kind"]!!.jsonPrimitive.content shouldBe "UNDER_CONSTRAINED"
            sketch["degreesOfFreedom"]!!.jsonPrimitive.int shouldBe 2
            out.exists() shouldBe false
        }

        "an over-constrained sketch reports sketch_failed with status over_constrained and writes no file" {
            val script = copyFixture("export-sketch-over-constrained.kstep.kts")
            val out = File(workDir, "over.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["errorKind"]!!.jsonPrimitive.content shouldBe "sketch_failed"
            json["sketch"]!!.jsonObject["status"]!!.jsonPrimitive.content shouldBe "over_constrained"
            out.exists() shouldBe false
        }

        "render reports the same sketch_failed error document" {
            val script = copyFixture("export-sketch-over-constrained.kstep.kts")
            val out = File(workDir, "over-render.glb").apply { delete() }
            val result = runner.run("render", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["errorKind"]!!.jsonPrimitive.content shouldBe "sketch_failed"
            json["command"]!!.jsonPrimitive.content shouldBe "render"
        }

        "the success report lists sketches with their status".config(enabled = planeGcs) {
            val script = copyFixture("export-sketch-status.kstep.kts")
            val out = File(workDir, "status.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["sketchCount"]!!.jsonPrimitive.int shouldBe 2
            val sketches = json["sketches"]!!.jsonArray
            sketches.size shouldBe 2
            sketches[0].jsonObject["status"]!!.jsonPrimitive.content shouldBe "fully_constrained"
            sketches[0].jsonObject["name"]!!.jsonPrimitive.content shouldBe "full"
            sketches[1].jsonObject["status"]!!.jsonPrimitive.content shouldBe "under_constrained"
            (sketches[1].jsonObject["degreesOfFreedom"]!!.jsonPrimitive.int > 0) shouldBe true
        }

        "a hand-built sketch is listed as fully constrained" {
            val script = copyFixture("export-sketch-handbuilt.kstep.kts")
            val out = File(workDir, "hb-list.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["sketchCount"]!!.jsonPrimitive.int shouldBe 1
            json["curveCount"]!!.jsonPrimitive.int shouldBe 2
            json["sketches"]!!
                .jsonArray[0]
                .jsonObject["curveCount"]!!
                .jsonPrimitive.int shouldBe 2
        }

        "more than 64 sketches are listed up to 64 and flagged as truncated" {
            val script = copyFixture("export-sketch-many.kstep.kts")
            val out = File(workDir, "many.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["sketchCount"]!!.jsonPrimitive.int shouldBe 65
            json["sketches"]!!.jsonArray.size shouldBe 64
            json["sketchesTruncated"]!!.jsonPrimitive.content shouldBe "true"
        }

        "render --output json carries sketchCount" {
            val script = copyFixture("export-sketch-handbuilt.kstep.kts")
            val out = File(workDir, "hb-render.glb").apply { delete() }
            val result = runner.run("render", script.name, "--out", out.name, "--output", "json")
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["sketchCount"]!!.jsonPrimitive.int shouldBe 1
        }
    })
