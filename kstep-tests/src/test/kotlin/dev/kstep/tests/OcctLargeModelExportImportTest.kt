package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.importer.ImportValidationOutcome
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImportValidation
import dev.kstep.shape.importer.StepImporter
import dev.kstep.step21.Part21Reader
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * ADR-0104: a part whose OCCT output is far above the former 10 000-instance cap exports, imports with its product
 * identifiers and validates. The class name carries `Occt` so the CI skip gate sees these tests.
 */
class OcctLargeModelExportImportTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        "a 300-segment extrusion exports, imports with ids and validates".config(
            enabled = available,
            timeout = 180.seconds,
        ) {
            val workDir = File("build/large-model").apply { mkdirs() }
            val script = File(workDir, "large-model.kstep.kts")
            val input = requireNotNull(javaClass.getResourceAsStream("/export-large-prism.kstep.kts"))
            input.use { i -> script.outputStream().use { o -> i.copyTo(o) } }
            val outcome = KStepScriptHost.eval(script)
            val model = (outcome as? KStepScriptOutcome.Success)?.model ?: error("script failed: $outcome")
            try {
                val text = Ap242ShapeExporter.export(model.header, model.roots, model.shapes, model.placements)
                Part21Reader.readRawDocument(text).instances.size shouldBeGreaterThan 10_000
                val out = File(workDir, "large-model.step").apply { writeText(text) }

                val result = StepImporter.read(out.path)
                val imported = (result as? StepImportResult.Success)?.model ?: error("import failed: $result")
                imported.use {
                    it.warnings.joinToString().contains("product identifiers not read") shouldBe false
                    it.parts.single().productId shouldBe "PRISM-001"
                }

                val validation = StepImportValidation.validate(out.readBytes())
                validation.shouldBeInstanceOf<ImportValidationOutcome.Validated>().clean shouldBe true
            } finally {
                model.shapes.forEach { it.shape.close() }
            }
        }
    })
