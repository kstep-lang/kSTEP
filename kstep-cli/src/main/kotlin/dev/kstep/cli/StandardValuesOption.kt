package dev.kstep.cli

import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepStandardsCodes
import dev.kstep.script.StandardValueFiles
import dev.kstep.script.StandardsException
import java.io.File
import java.nio.file.InvalidPathException
import java.nio.file.Path

// `--standard-values <file.json>` of `verify`, `export` and `render` (ADR-0205): the only way values files are loaded.

internal const val STANDARD_VALUES = "--standard-values"

/** Reads all files once, before any script runs. Throws [StandardsException]; its message holds no path. */
internal fun loadStandardValues(paths: List<String>): StandardValueFiles {
    val files =
        paths.mapIndexed { index, path ->
            try {
                Path.of(path)
            } catch (_: InvalidPathException) {
                throw StandardsException(
                    "KSTEP-N-001",
                    "values file ${index + 1}: KSTEP-N-001 the path is not valid on this system",
                )
            }
        }
    return StandardValueFiles.load(files)
}

/** A failed [loadStandardValues] in the form of a script failure, for `export` and `render`. */
internal fun StandardsException.toLoadFailure(): KStepScriptOutcome.RuntimeError =
    KStepScriptOutcome.RuntimeError(
        message = "[$code] ${message.orEmpty()}",
        exceptionClass = StandardsException::class.qualifiedName ?: "unknown",
        code = code,
    )

/** The `KSTEP-N-017` warnings of [values] for the script [scriptPath]; they never change the exit code. */
internal fun projectWarnings(
    values: StandardValueFiles,
    scriptPath: String,
): List<String> {
    if (values.size == 0) return emptyList()
    val folder =
        try {
            File(scriptPath).toPath().toAbsolutePath().parent
        } catch (_: InvalidPathException) {
            null
        } ?: return emptyList()
    return values.numbersInProject(folder).map { number ->
        "${KStepStandardsCodes.VALUES_IN_PROJECT} warning: values file $number lies in the project of the script " +
            "(its folder or Git work tree); keep licensed values outside it"
    }
}
