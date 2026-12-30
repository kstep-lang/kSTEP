package dev.kstep.shape

import dev.kstep.core.io.AtomicFileWriter
import dev.kstep.geometry.StepContainer
import java.nio.file.Path

/**
 * The one place that turns STEP text into the bytes of a file (ADR-0241): UTF-8, and for a file name ending in
 * `.stpZ` (any case) packed into a ZIP archive. The name decides, as the caller gave it, not the target of a symbolic
 * link at that place.
 */
object StepFileWriter {
    fun encode(
        fileName: String,
        text: String,
    ): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return if (StepContainer.isCompressedName(fileName)) StepContainer.compress(bytes, fileName) else bytes
    }

    /** [encode] plus an atomic write ([AtomicFileWriter.write]); returns the path actually written. */
    fun write(
        target: Path,
        text: String,
        createParentDirectories: Boolean = true,
    ): Path =
        AtomicFileWriter.write(
            target,
            encode(target.fileName?.toString().orEmpty(), text),
            createParentDirectories = createParentDirectories,
        )
}
