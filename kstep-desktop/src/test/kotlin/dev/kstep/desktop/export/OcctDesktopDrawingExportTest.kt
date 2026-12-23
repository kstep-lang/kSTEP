package dev.kstep.desktop.export

import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.run.DesktopErrorCodes
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/**
 * The "SVG drawing" export worker end to end (ADR-0168). The class name carries `Occt` so that CI's skip guard covers
 * it; the case that runs without the native bridge carries the marker the guard allows.
 */
class OcctDesktopDrawingExportTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun run(
            fixture: String,
            format: ExportFormat = ExportFormat.DRAWING_SVG,
            block: (ExportWorkerResult) -> Unit,
        ) {
            val dir = TestSupport.newDir()
            try {
                val script = TestSupport.copyFixture(dir, fixture, "model.kstep.kts")
                block(ExportWorkerRunner(dir).run(script, format, 1) { })
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "desktop exports the drawing svg of a script".config(enabled = available, timeout = 600.seconds) {
            run("drawing-blind-hole.kstep.kts") { result ->
                val produced = result.shouldBeInstanceOf<ExportWorkerResult.Produced>()
                ExportOutputValidator
                    .validate(produced.file, ExportFormat.DRAWING_SVG)
                    .shouldBeInstanceOf<ValidationResult.Ok>()
                Files.readString(produced.file) shouldContain "view-front"
                produced.note!! shouldContain "Saved the drawing:"
            }
        }

        "desktop drawing export of a script without a shape fails with a message and writes nothing".config(
            enabled = available,
            timeout = 600.seconds,
        ) {
            run("drawing-no-shape.kstep.kts") { result ->
                val failure = result.shouldBeInstanceOf<ExportWorkerResult.Failure>()
                failure.error.message shouldContain "The drawing could not be made"
            }
        }

        "desktop drawing export fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = 600.seconds,
        ) {
            run("drawing-blind-hole.kstep.kts") { result ->
                result.shouldBeInstanceOf<ExportWorkerResult.Failure>().error.code shouldBe
                    DesktopErrorCodes.EXPORT_UNAVAILABLE
            }
        }

        "desktop exports the drawing pdf of a script".config(enabled = available, timeout = 600.seconds) {
            run("drawing-blind-hole.kstep.kts", ExportFormat.DRAWING_PDF) { result ->
                val produced = result.shouldBeInstanceOf<ExportWorkerResult.Produced>()
                ExportOutputValidator
                    .validate(produced.file, ExportFormat.DRAWING_PDF)
                    .shouldBeInstanceOf<ValidationResult.Ok>()
                val bytes = Files.readAllBytes(produced.file)
                String(bytes, 0, 8, Charsets.US_ASCII) shouldBe "%PDF-1.4"
                produced.note!! shouldContain "Saved the drawing:"
            }
        }

        "desktop pdf drawing export fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = 600.seconds,
        ) {
            run("drawing-blind-hole.kstep.kts", ExportFormat.DRAWING_PDF) { result ->
                result.shouldBeInstanceOf<ExportWorkerResult.Failure>().error.code shouldBe
                    DesktopErrorCodes.EXPORT_UNAVAILABLE
            }
        }

        "desktop exports the drawing dxf of a script".config(enabled = available, timeout = 600.seconds) {
            run("drawing-blind-hole.kstep.kts", ExportFormat.DRAWING_DXF) { result ->
                val produced = result.shouldBeInstanceOf<ExportWorkerResult.Produced>()
                ExportOutputValidator
                    .validate(produced.file, ExportFormat.DRAWING_DXF)
                    .shouldBeInstanceOf<ValidationResult.Ok>()
                val text = String(Files.readAllBytes(produced.file), Charsets.US_ASCII)
                text.startsWith("0\nSECTION") shouldBe true
                text.endsWith("0\nEOF\n") shouldBe true
                text shouldContain "HIDDEN"
            }
        }

        "desktop dxf drawing export fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = 600.seconds,
        ) {
            run("drawing-blind-hole.kstep.kts", ExportFormat.DRAWING_DXF) { result ->
                result.shouldBeInstanceOf<ExportWorkerResult.Failure>().error.code shouldBe
                    DesktopErrorCodes.EXPORT_UNAVAILABLE
            }
        }
    })
