package dev.kstep.desktop.export

import dev.kstep.desktop.run.DesktopModel
import dev.kstep.desktop.run.DesktopState
import dev.kstep.desktop.run.PreviewOrigin
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.time.Instant

class ExportAvailabilityTest :
    StringSpec({
        val states = listOf(SketchAvailability.Present(2), SketchAvailability.Absent, SketchAvailability.Unknown)

        "a solid format is only blocked by a missing native bridge, never by the sketches" {
            for (format in ExportFormat.ALL.filter { it.kind == FormatKind.SOLID }) {
                for (sketches in states) {
                    ExportAvailability.reason(format, false, sketches) shouldBe null
                    ExportAvailability.reason(format, true, sketches) shouldBe
                        "Requires the native geometry bridge (OCCT), which is not available."
                }
            }
        }

        "a sketch format is only blocked when the saved script is known to have no sketch" {
            for (format in listOf(ExportFormat.DXF, ExportFormat.SVG)) {
                for (nativeUnavailable in listOf(false, true)) {
                    ExportAvailability.reason(format, nativeUnavailable, SketchAvailability.Present(1)) shouldBe null
                    ExportAvailability.reason(format, nativeUnavailable, SketchAvailability.Unknown) shouldBe null
                    ExportAvailability.reason(format, nativeUnavailable, SketchAvailability.Absent) shouldBe
                        "This script registers no sketch. Add sketchShape(...) to export DXF or SVG."
                }
            }
        }

        "the hint is only for a sketch format with unknown availability" {
            ExportAvailability.hint(ExportFormat.DXF, SketchAvailability.Unknown) shouldBe
                "Sketch availability is known after the next successful run."
            ExportAvailability.hint(ExportFormat.SVG, SketchAvailability.Absent) shouldBe null
            ExportAvailability.hint(ExportFormat.SVG, SketchAvailability.Present(1)) shouldBe null
            ExportAvailability.hint(ExportFormat.STEP, SketchAvailability.Unknown) shouldBe null
        }

        val script = Path.of("/tmp/a.kstep.kts")

        fun model(
            sketches: Int,
            origin: PreviewOrigin = PreviewOrigin.SavedFile,
        ) = DesktopModel(null, 0, 1, Instant.EPOCH, 1, emptyList(), origin = origin, sketchCount = sketches)

        "the current successful run of the saved file decides" {
            val ok = DesktopState.Ok(script, 1, model(3))
            ExportAvailability.sketchesOf(ok, false, script) shouldBe SketchAvailability.Present(3)
            ExportAvailability.sketchesOf(DesktopState.Ok(script, 1, model(0)), false, script) shouldBe
                SketchAvailability.Absent
        }

        "everything else is unknown" {
            val ok = DesktopState.Ok(script, 1, model(3))
            ExportAvailability.sketchesOf(ok, true, script) shouldBe SketchAvailability.Unknown
            ExportAvailability.sketchesOf(ok, false, null) shouldBe SketchAvailability.Unknown
            ExportAvailability.sketchesOf(ok, false, Path.of("/tmp/other.kstep.kts")) shouldBe
                SketchAvailability.Unknown
            ExportAvailability.sketchesOf(
                DesktopState.Ok(script, 1, model(3, PreviewOrigin.Buffer("x"))),
                false,
                script,
            ) shouldBe SketchAvailability.Unknown
            ExportAvailability.sketchesOf(DesktopState.Idle, false, script) shouldBe SketchAvailability.Unknown
            ExportAvailability.sketchesOf(
                DesktopState.Error(script, 2, emptyList(), model(3), Instant.EPOCH),
                false,
                script,
            ) shouldBe SketchAvailability.Unknown
        }
    })
