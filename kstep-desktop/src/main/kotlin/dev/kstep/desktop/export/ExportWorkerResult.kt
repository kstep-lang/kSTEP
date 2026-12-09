package dev.kstep.desktop.export

import dev.kstep.desktop.run.DesktopError
import java.nio.file.Path

/** What one export worker run produced (ADR-0057). The caller owns [Produced.file] and deletes it. */
sealed interface ExportWorkerResult {
    data class Produced(
        val file: Path,
        /** One plain line for the success message, e.g. the number of sketches (ADR-0133); `null` for none. */
        val note: String? = null,
    ) : ExportWorkerResult

    data class Failure(
        val error: DesktopError,
    ) : ExportWorkerResult
}
