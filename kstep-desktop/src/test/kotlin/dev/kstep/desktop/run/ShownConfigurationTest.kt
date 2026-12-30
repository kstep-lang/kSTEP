package dev.kstep.desktop.run

import dev.kstep.desktop.ui.ConfigurationSample
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.time.Instant

private val file: Path = Path.of("a.kstep.kts")

private fun model(
    sourceText: String? = "text",
    origin: PreviewOrigin = PreviewOrigin.SavedFile,
    data: ConfigurationData = ConfigurationData.None,
) = DesktopModel(
    null,
    0,
    1,
    Instant.EPOCH,
    1,
    emptyList(),
    origin = origin,
    sourceText = sourceText,
    configurationData = data,
)

/** One function for the dialog and the MCP tool (ADR-0240): which data is shown and how current it is. */
class ShownConfigurationTest :
    StringSpec({
        val good = model()

        fun shown(
            state: DesktopState,
            text: String? = "text",
            dirty: Boolean = false,
            sameFile: Boolean = true,
        ) = shownConfiguration(state, text, dirty, sameFile)

        "every row of the table" {
            data class Row(
                val state: DesktopState,
                val data: Boolean,
                val lastRun: LastRun,
                val line: String,
                val stale: Boolean,
            )
            val error = emptyList<DesktopError>()
            val rows =
                listOf(
                    Row(DesktopState.Idle, false, LastRun.NONE, "Run the script to see its configuration data.", false),
                    Row(DesktopState.Ok(file, 1, good), true, LastRun.OK, "The latest run finished.", false),
                    Row(
                        DesktopState.Running(file, 2, good, 0),
                        true,
                        LastRun.RUNNING,
                        "The preview is running.",
                        true,
                    ),
                    Row(
                        DesktopState.Running(file, 2, null, 0),
                        false,
                        LastRun.RUNNING,
                        "The preview is running.",
                        false,
                    ),
                    Row(
                        DesktopState.Error(file, 2, error, good, Instant.EPOCH),
                        true,
                        LastRun.FAILED,
                        "The last run failed.",
                        true,
                    ),
                    Row(
                        DesktopState.Error(file, 2, error, null, Instant.EPOCH),
                        false,
                        LastRun.FAILED,
                        "The last run failed. There is no configuration data to show.",
                        false,
                    ),
                    Row(
                        DesktopState.Waiting(file, 2, "h", good),
                        true,
                        LastRun.WAITING,
                        "The script was not run again.",
                        true,
                    ),
                    Row(
                        DesktopState.Waiting(file, 2, "h", null),
                        false,
                        LastRun.WAITING,
                        "Run the script to see its configuration data.",
                        false,
                    ),
                    Row(
                        DesktopState.NativeUnavailable(file, 2, "no", good),
                        false,
                        LastRun.UNAVAILABLE,
                        "Geometry is unavailable, so the script gave no result.",
                        false,
                    ),
                )
            for (row in rows) {
                withClue(row.line) {
                    val result = shown(row.state)
                    (result.data != null) shouldBe row.data
                    result.lastRun shouldBe row.lastRun
                    result.line shouldBe row.line
                    result.stale shouldBe row.stale
                }
            }
        }

        "with data to show the line names the run it is shown from" {
            val model = model(data = ConfigurationSample.data())
            val error = emptyList<DesktopError>()
            val rows =
                listOf(
                    DesktopState.Ok(file, 1, model) to "Shown: the latest run.",
                    DesktopState.Running(file, 2, model, 0) to
                        "The preview is running. Shown: the last successful run.",
                    DesktopState.Error(file, 2, error, model, Instant.EPOCH) to
                        "The last run failed. Shown: the last successful run.",
                    DesktopState.Waiting(file, 2, "h", model) to
                        "The script was not run again. Shown: the last successful run.",
                )
            for ((state, line) in rows) {
                withClue(line) { shown(state).line shouldBe line }
            }
        }

        "the text changed since the run, also when it was saved without a new run" {
            val result = shown(DesktopState.Ok(file, 1, good), text = "other", dirty = false)
            result.textChangedSinceRun shouldBe true
            result.line shouldBe "The script has changed since this run."
            result.stale shouldBe true
        }

        "without the source text a file run uses dirty, a buffer run is unknown" {
            shown(DesktopState.Ok(file, 1, model(null)), dirty = true).textChangedSinceRun shouldBe true
            shown(DesktopState.Ok(file, 1, model(null)), dirty = false).textChangedSinceRun shouldBe false
            val buffer = model(null, PreviewOrigin.Buffer("b"))
            shown(DesktopState.Ok(file, 1, buffer), dirty = true).textChangedSinceRun shouldBe null
        }

        "another file or no editor says nothing about changes" {
            shown(DesktopState.Ok(file, 1, good), text = "other", sameFile = false).textChangedSinceRun shouldBe null
            shown(DesktopState.Ok(file, 1, good), text = null).textChangedSinceRun shouldBe null
            shown(DesktopState.Idle).textChangedSinceRun shouldBe null
        }
    })
