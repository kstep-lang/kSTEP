package dev.kstep.core.io

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Writes a user-visible output file so that a failure never leaves a truncated or half-written file
 * behind and never damages an already existing file (ADR-0184).
 *
 * The bytes go to a hidden temporary file in the *same directory* as the target (so the final rename
 * cannot cross a file system), are forced to disk, and are then moved into place with
 * `ATOMIC_MOVE`. The temporary file is always removed again.
 *
 * Behaviour deliberately kept identical to the former `Files.writeString` / `File.writeBytes` calls:
 * missing parent directories are created (unless `createParentDirectories` is false, as for the CLI and
 * MCP outputs that never created them), an existing file is replaced, a symbolic link at the target is
 * followed (the file it points to is replaced, the link stays), and the new file gets the default
 * permissions of a freshly created file (not the owner-only mode of `Files.createTempFile`).
 * Not covered: the permissions and ownership of an *existing* target are not carried over to its
 * replacement.
 */
object AtomicFileWriter {
    /**
     * Test seam. [beforeMove] runs after the temporary file is complete and before it is moved into
     * place; [move] performs the move and may be replaced to simulate a file system without atomic moves.
     */
    class Hooks(
        val beforeMove: (Path) -> Unit = {},
        val move: (Path, Path, Array<CopyOption>) -> Unit = ::defaultMove,
    )

    private fun defaultMove(
        source: Path,
        target: Path,
        options: Array<CopyOption>,
    ) {
        Files.move(source, target, *options)
    }

    private val DEFAULT_HOOKS = Hooks()

    /**
     * Writes [bytes] to [target] atomically and returns the absolute, normalized path actually written.
     *
     * With [replaceExisting] `false` an existing target (also a dangling symbolic link) is never touched
     * and a [FileAlreadyExistsException] is thrown. This no-clobber form uses a hard link, which is
     * atomic; on file systems without hard links it falls back to a plain move without replacement,
     * which leaves a small race window between the existence check and the move.
     */
    fun write(
        target: Path,
        bytes: ByteArray,
        replaceExisting: Boolean = true,
        hooks: Hooks = DEFAULT_HOOKS,
        createParentDirectories: Boolean = true,
    ): Path {
        var destination = target.toAbsolutePath().normalize()
        if (replaceExisting) destination = followSymbolicLink(destination)
        val parent = destination.parent ?: throw IOException("target has no parent directory: $destination")
        if (createParentDirectories) Files.createDirectories(parent)
        val temp = Files.createFile(parent.resolve(".kstep-${UUID.randomUUID()}.tmp"))
        try {
            FileChannel.open(temp, StandardOpenOption.WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            hooks.beforeMove(temp)
            if (replaceExisting) replace(temp, destination, hooks) else createNew(temp, destination, hooks)
        } finally {
            Files.deleteIfExists(temp)
        }
        return destination
    }

    /** [write] of [text] encoded as UTF-8. */
    fun writeString(
        target: Path,
        text: String,
        replaceExisting: Boolean = true,
        hooks: Hooks = DEFAULT_HOOKS,
        createParentDirectories: Boolean = true,
    ): Path = write(target, text.toByteArray(Charsets.UTF_8), replaceExisting, hooks, createParentDirectories)

    private fun replace(
        temp: Path,
        destination: Path,
        hooks: Hooks,
    ) {
        try {
            hooks.move(temp, destination, arrayOf(StandardCopyOption.ATOMIC_MOVE))
        } catch (_: AtomicMoveNotSupportedException) {
            // Some file systems cannot rename atomically; a plain replacing move is the best remaining option.
            hooks.move(temp, destination, arrayOf(StandardCopyOption.REPLACE_EXISTING))
        }
    }

    private fun createNew(
        temp: Path,
        destination: Path,
        hooks: Hooks,
    ) {
        try {
            Files.createLink(destination, temp)
        } catch (e: FileAlreadyExistsException) {
            throw e
        } catch (_: IOException) {
            hooks.move(temp, destination, emptyArray())
        } catch (_: UnsupportedOperationException) {
            hooks.move(temp, destination, emptyArray())
        }
    }

    /** A symbolic link at the target is resolved so that the file it points to is replaced, not the link. */
    private fun followSymbolicLink(path: Path): Path {
        var current = path
        repeat(MAX_LINK_DEPTH) {
            if (!Files.isSymbolicLink(current)) return current
            current = current.parent.resolve(Files.readSymbolicLink(current)).normalize()
        }
        throw IOException("too many levels of symbolic links: $path")
    }

    private const val MAX_LINK_DEPTH = 32
}
