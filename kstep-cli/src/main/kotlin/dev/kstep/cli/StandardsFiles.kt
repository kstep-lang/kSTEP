package dev.kstep.cli

import dev.kstep.cli.okf.ConvertFiles
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

/** A file of `kstep standards` that cannot be used; the message names no path and no content. */
internal class StandardsFileException(
    val code: String,
    message: String,
) : RuntimeException(message)

/**
 * The file-system side of `kstep standards` (ADR-0207): only the named files, never through a link as the file, atomic
 * writes, new files readable by the owner only.
 */
internal object StandardsFiles {
    private const val NOT_USABLE = "KSTEP-N-002"
    private const val TOO_LARGE = "KSTEP-N-003"
    private const val NOT_WRITTEN = "KSTEP-N-020"
    private const val TEMP_PREFIX = ".kstep-standards-"

    private val OWNER_ONLY = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)

    fun path(
        text: String,
        what: String,
    ): Path =
        try {
            Path.of(text)
        } catch (_: InvalidPathException) {
            throw StandardsFileException("KSTEP-N-001", "$what: the path is not valid on this system")
        }

    /** Strict UTF-8; a byte order mark stays in the text. [encodingCode] is the code for another encoding. */
    fun readText(
        path: Path,
        what: String,
        maxBytes: Int,
        encodingCode: String = "KSTEP-N-004",
    ): String =
        when (val result = ConvertFiles.readBounded(path.toAbsolutePath(), maxBytes.toLong())) {
            is ConvertFiles.ReadResult.Ok -> result.text
            is ConvertFiles.ReadResult.Failed -> {
                val message = "$what: " + result.message.replace("the input", "the file")
                throw when (result.kind) {
                    ConvertFiles.ReadFailure.TOO_LARGE -> StandardsFileException(TOO_LARGE, message)
                    ConvertFiles.ReadFailure.NOT_UTF8 ->
                        StandardsFileException(encodingCode, "$message (save it as UTF-8, for CSV \"CSV UTF-8\")")
                    else -> StandardsFileException(NOT_USABLE, message)
                }
            }
        }

    /** Writes a new file; an existing one, of any kind, is left alone. No folder is created. */
    fun createNew(
        target: Path,
        bytes: ByteArray,
    ) {
        val (folder, name) = split(target)
        finish(
            ConvertFiles.writeAtomic(
                folder,
                name,
                bytes,
                replace = false,
                tempPrefix = TEMP_PREFIX,
                permissions = OWNER_ONLY,
                exclusive = true,
            ),
        )
    }

    /** Replaces the file if it still holds [expected]; its permissions are kept. */
    fun replace(
        target: Path,
        bytes: ByteArray,
        expected: String,
        beforeCheck: () -> Unit = {},
    ) {
        val (folder, name) = split(target)
        val file = folder.resolve(name)
        val permissions =
            try {
                if ("posix" in folder.fileSystem.supportedFileAttributeViews()) {
                    Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)
                } else {
                    null
                }
            } catch (_: IOException) {
                throw StandardsFileException(NOT_WRITTEN, "the file cannot be checked; nothing was written")
            }
        finish(
            ConvertFiles.writeAtomic(
                folder,
                name,
                bytes,
                replace = true,
                tempPrefix = TEMP_PREFIX,
                permissions = permissions,
            ) {
                beforeCheck()
                val now = ConvertFiles.readBounded(file, expected.length * MAX_BYTES_PER_CHAR + 1L)
                if (now !is ConvertFiles.ReadResult.Ok || now.text != expected) {
                    throw StandardsFileException(
                        NOT_WRITTEN,
                        "the file changed since it was read; nothing was written",
                    )
                }
            },
        )
    }

    /** Whether [file] lies in [skeletonFolder] or below it, or in a Git work tree. Real paths are compared. */
    fun liesInProject(
        file: Path,
        skeletonFolder: Path,
    ): Boolean =
        try {
            val folder = file.toAbsolutePath().parent.toRealPath()
            folder.startsWith(skeletonFolder.toRealPath()) ||
                generateSequence(folder) { it.parent }.any { Files.exists(it.resolve(".git")) }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }

    private fun split(target: Path): Pair<Path, String> {
        val absolute = target.toAbsolutePath()
        val parent = absolute.parent
        val name = absolute.fileName
        if (parent == null || name == null) throw StandardsFileException(NOT_WRITTEN, "the target is not a file")
        return when (val folder = ConvertFiles.resolveOutDir(parent)) {
            is ConvertFiles.DirResult.Ok -> folder.real to name.toString()
            is ConvertFiles.DirResult.Failed -> throw StandardsFileException(NOT_WRITTEN, folder.message)
        }
    }

    private fun finish(result: ConvertFiles.WriteResult) {
        when (result) {
            ConvertFiles.WriteResult.Written -> Unit
            ConvertFiles.WriteResult.AlreadyExists ->
                throw StandardsFileException(NOT_WRITTEN, "the target exists; nothing was overwritten")
            is ConvertFiles.WriteResult.Failed -> throw StandardsFileException(NOT_WRITTEN, result.message)
        }
    }

    private const val MAX_BYTES_PER_CHAR = 3L
}
