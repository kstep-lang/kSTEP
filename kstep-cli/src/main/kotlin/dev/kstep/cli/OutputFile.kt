package dev.kstep.cli

import dev.kstep.core.io.AtomicFileWriter
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

// Shared by `kstep verify` (ADR-0198) and `kstep bom` (ADR-0212): a result file never replaces an input, and a script
// cannot end the process with a success code.

/** A refused or failed output; [message] names only the problem, never a full path. */
internal class OutputFileException(
    message: String,
) : RuntimeException(message)

internal object OutputFile {
    /**
     * The absolute, normalised path of [path]. Normalised here, so that the check and [AtomicFileWriter] (which
     * normalises lexically) see the same file: `link/../x` is otherwise checked behind the link and written next to it.
     */
    fun target(
        path: String,
        what: String,
    ): Path =
        try {
            Path.of(path).toAbsolutePath().normalize()
        } catch (_: InvalidPathException) {
            throw OutputFileException("'${shown(path)}' is not a valid path for the $what")
        }

    /** The output never replaces a link, a non-regular file or one of [protected] (the script and its inputs). */
    fun check(
        target: Path,
        protected: List<Path>,
        what: String,
    ) {
        if (Files.isSymbolicLink(target)) throw OutputFileException("the $what path is a symbolic link")
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw OutputFileException("the $what path is not a regular file")
        }
        val isInput =
            try {
                protected.any { Files.exists(it) && Files.isSameFile(target, it) }
            } catch (e: IOException) {
                throw OutputFileException("the $what path cannot be checked (${e::class.simpleName})")
            }
        if (isInput) {
            throw OutputFileException("the $what would overwrite the script or one of its input files")
        }
    }

    /** [check] again (the script ran in between), then an atomic write without creating folders. */
    fun write(
        target: Path,
        text: String,
        protected: List<Path>,
        what: String,
    ) {
        check(target, protected, what)
        try {
            AtomicFileWriter.writeString(target, text, createParentDirectories = false)
        } catch (e: IOException) {
            throw OutputFileException("the $what file was not written (${e::class.simpleName})")
        }
    }
}

/**
 * Runs [block] guarded against a script that ends the process itself: without the shutdown hook an `exitProcess(0)` in
 * a script would report success without any result. `Runtime.halt` in a script stays unguarded (ADR-0198).
 */
internal fun guardAgainstScriptExit(
    onAbort: () -> Unit,
    block: () -> Int,
): Int {
    val finished = AtomicBoolean(false)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            if (!finished.get()) {
                onAbort()
                System.out.flush()
                System.err.flush()
                Runtime.getRuntime().halt(SCRIPT_EXIT_CODE)
            }
        },
    )
    try {
        return block()
    } finally {
        System.out.flush()
        System.err.flush()
        finished.set(true)
    }
}

private const val SCRIPT_EXIT_CODE = 1
