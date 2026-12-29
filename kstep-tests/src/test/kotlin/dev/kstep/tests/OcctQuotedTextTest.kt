package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.style.ShapeStyle
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImporter
import dev.kstep.step21.Part21Writer
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private const val TIMESTAMP = "2026-01-01T00:00:00"

/** Text whose apostrophes stand before `)` / `,`: OCCT's own reader ends the string there (ADR-0233). */
private class Hostile(
    val text: String,
    // layer names are printable ASCII without a backslash
    val layer: String,
)

private val TEXTS =
    listOf(
        Hostile("a');#99=X('", "a');#99=X('"),
        Hostile("5', 6'", "5', 6'"),
        Hostile("Ä');#99=X('\\Ω\uD83D\uDE00", "A');#99=X('"),
    )

private fun literal(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""

// an assembly TOP > {PLATE, SLIDER} with a revision, layers, PMI, instance colour and a mechanism
private fun assembly(h: Hostile): String {
    val t = literal(h.text)
    val l = literal(h.layer)
    return """
        val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
        val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
        val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
        fun raw(id: String, title: String, revision: String, about: String): ProductDefinition {
            val p = product(id) { name = title; frameOfReference = setOf(prodCtx) }.getOrThrow()
            val f = productDefinitionFormation(revision) { ofProduct = p; description = about }.getOrThrow()
            return productDefinition(id + "-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
        }
        val top = raw("TOP", "top", "TOP-F", "")
        val plate = raw("PLATE", $t, $t, $t)
        val slider = raw("SLIDER", "slider", "SLIDER-F", "")
        fun usage(id: String, child: ProductDefinition) =
            nextAssemblyUsageOccurrence(id) { name = id; relatingProductDefinition = top; relatedProductDefinition = child }.getOrThrow()
        stepFile(fileName = "q.step", timestamp = "$TIMESTAMP") {
            val uPlate = usage("U-PLATE", plate)
            val uSlider = usage("U-SLIDER", slider)
            roots(uPlate, uSlider)
            shape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0), layer = $l)
            styleFaces(plate, Faces.atMax(Direction3.Z), layer = $l + " f")
            shape(slider, OcctKernel.makeBox(10.0, 10.0, 10.0))
            pmi(plate) { datum("A", Faces.atMin(Direction3.Z)) }
            styleInstance(uSlider, StepColour.rgb(1.0, 0.0, 0.0))
            place(uSlider, translation = vec(0.0, 0.0, 10.0))
            mechanism(of = top, name = $t) {
                val g = ground(uPlate)
                val c = link($t, uSlider)
                prismatic("slide", g, c, at = vec(0.0, 0.0, 10.0), axis = Vec3.X, rangeMm = 0.0..20.0)
            }
        }
        """.trimIndent()
}

private fun evaluate(
    directory: File,
    name: String,
    text: String,
): KStepModel {
    val outcome = KStepScriptHost.eval(File(directory, name).apply { writeText(text) })
    check(outcome is KStepScriptOutcome.Success) { "script failed: $outcome" }
    return outcome.model
}

private fun export(
    model: KStepModel,
    full: Boolean,
): String =
    Ap242ShapeExporter.export(
        model.header,
        model.roots,
        model.shapes,
        model.placements,
        model.usageStyles,
        model.sketches,
        model.pmi,
        if (full) model.mechanisms else emptyList(),
        full,
        model.revisionStatuses,
    )

private fun imported(text: String): ImportedStepModel {
    val result = StepImporter.read(text.toByteArray(Charsets.UTF_8))
    check(result is StepImportResult.Success) { "import failed: $result" }
    return result.model
}

private fun structureOf(model: ImportedStepModel): List<String> =
    model.parts.map { "${it.volume} ${it.topology} ${it.boundingBox}" } +
        model.occurrences.map { "${it.partIndex} ${it.global.matrix.toList()}" }

private val SIMPLE =
    """
    stepFile(fileName = "s.step", timestamp = "$TIMESTAMP") {
        part("P1", "a');#999999=X('") { result(OcctKernel.makeBox(10.0, 20.0, 30.0)) }
    }
    """.trimIndent()

/** OCCT's reader and strings that hold an apostrophe before `)` or `,` (ADR-0233). */
class OcctQuotedTextTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-quoted-occt").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)

        afterSpec { workDir.deleteRecursively() }

        fun cliImport(
            name: String,
            text: String,
        ): Pair<Int, JsonObject> {
            File(workDir, name).writeText(text)
            val result = runner.run("import", name, "--output", "json")
            return result.exitCode to Json.parseToJsonElement(result.stdout.trim()).jsonObject
        }

        // Subprocess first: before ADR-0233 such a file could kill the reading JVM with SIGSEGV.
        "a file in the old spelling that displaces a used DIRECTION is read with the right name"
            .config(enabled = available, timeout = limit) {
                val exported = export(evaluate(workDir, "tamper.kstep.kts", SIMPLE), full = false)
                val old = exported.replace("\\X\\27", "''")
                old shouldContain "a'');#999999=X('''"
                val directions = Regex("#(\\d+)\\s*=\\s*DIRECTION").findAll(old).map { it.groupValues[1] }.toList()
                directions.shouldNotBeEmpty()
                for (number in directions.take(8)) {
                    withClue("#$number") {
                        val (exit, json) = cliImport("old-$number.step", old.replace("999999", number))
                        exit shouldBe 0
                        json["parts"]!!
                            .jsonArray
                            .single()
                            .jsonObject["name"]!!
                            .jsonPrimitive.content shouldBe
                            "a');#$number=X('"
                    }
                }
            }

        "part name, revision, layers and mechanism texts come back from a merged export"
            .config(enabled = available, timeout = limit) {
                val plain = imported(export(evaluate(workDir, "plain.kstep.kts", assembly(Hostile("p", "p"))), true))
                for ((index, h) in TEXTS.withIndex()) {
                    withClue("text $index") {
                        val model = evaluate(workDir, "full-$index.kstep.kts", assembly(h))
                        val text = export(model, full = true)
                        val read = imported(text)
                        read.stats.unknownEntityTypes shouldBe plain.stats.unknownEntityTypes
                        val plate = read.parts.single { it.productId == "PLATE" }
                        plate.name shouldBe h.text
                        plate.revision!!.id shouldBe h.text
                        plate.revision!!.description shouldBe h.text
                        plate.layers shouldBe listOf(h.layer)
                        plate.faceStyles.flatMap { it.layers } shouldBe listOf(h.layer + " f")
                        val mechanism = read.kinematics!!.mechanisms.single()
                        mechanism.name shouldBe h.text
                        mechanism.links.map { it.name }.filter { it == h.text } shouldBe listOf(h.text)
                        structureOf(read) shouldBe structureOf(plain)
                    }
                }
            }

        "sketch merge and structure-only files are read without unknown entities"
            .config(enabled = available, timeout = limit) {
                val h = TEXTS[0]
                val t = literal(h.text)
                val script =
                    """
                    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
                    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
                    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
                    val p = product("SK") { name = $t; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val f = productDefinitionFormation("SK-F") { ofProduct = p }.getOrThrow()
                    val d = productDefinition("SK-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "sk.step", timestamp = "$TIMESTAMP") {
                        root(d)
                        part("BOX", $t) { result(OcctKernel.makeBox(10.0, 10.0, 10.0), name = $t) }
                        sketchShape(SketchAssignment(d, listOf(SketchCurve.Line(ProfilePoint(0.0, 0.0), ProfilePoint(30.0, 40.0))), $t))
                    }
                    """.trimIndent()
                val model = evaluate(workDir, "sketch.kstep.kts", script)
                val merged = imported(export(model, full = false))
                merged.stats.unknownEntityTypes.shouldBeEmpty()
                merged.parts.filter { it.shape != null }.map { it.name } shouldContain h.text

                val structure = Part21Writer.write(model.header, model.roots)
                val result = StepImporter.read(structure.toByteArray(Charsets.UTF_8))
                if (result is StepImportResult.Success) {
                    result.model.stats.unknownEntityTypes
                        .shouldBeEmpty()
                }
            }

        "writeStepFile writes an affected layer name readably, also a long one"
            .config(enabled = available, timeout = limit) {
                for (layer in listOf("a');#99=X('", "5', 6'", "x".repeat(60) + "' )".repeat(20))) {
                    val file = File(workDir, "layer.step")
                    OcctKernel.makeBox(10.0, 10.0, 10.0).use {
                        it.writeStepFile(file.toPath(), style = ShapeStyle(layer = layer))
                    }
                    val raw = file.readText(Charsets.ISO_8859_1)
                    raw shouldContain "\\X\\27"
                    val read = imported(raw)
                    read.stats.unknownEntityTypes.shouldBeEmpty()
                    read.parts.single().layers shouldBe listOf(layer)
                }
            }

        "an unaffected layer name leaves the written file alone".config(enabled = available, timeout = limit) {
            val file = File(workDir, "plain-layer.step")
            OcctKernel.makeBox(10.0, 10.0, 10.0).use {
                it.writeStepFile(file.toPath(), style = ShapeStyle(layer = "O'Brien"))
            }
            val raw = file.readText(Charsets.ISO_8859_1)
            raw shouldContain "O''Brien"
            raw shouldNotContain "\\X\\27"
        }

        // The remaining limit: this is not a general guard against broken references; the CLI worker contains it.
        "a missing DIRECTION without any apostrophe ends in one structured error"
            .config(enabled = available, timeout = limit) {
                val script =
                    """
                    stepFile(fileName = "m.step", timestamp = "$TIMESTAMP") {
                        part("P1", "plain") { result(OcctKernel.makeBox(10.0, 20.0, 30.0)) }
                    }
                    """.trimIndent()
                val exported = export(evaluate(workDir, "missing.kstep.kts", script), full = false)
                val directions = Regex("#(\\d+)\\s*=\\s*DIRECTION\\([^;]*;").findAll(exported).toList()
                directions.shouldNotBeEmpty()
                val outcomes =
                    directions.take(8).map { match ->
                        val number = match.groupValues[1]
                        cliImport("missing-$number.step", exported.replace(match.value, "#$number=X('');"))
                    }
                val failed = outcomes.filter { it.first != 0 }
                failed.shouldNotBeEmpty()
                failed.forEach {
                    it.first shouldBe 1
                    it.second["status"]!!.jsonPrimitive.content shouldBe "error"
                }
            }
    })
