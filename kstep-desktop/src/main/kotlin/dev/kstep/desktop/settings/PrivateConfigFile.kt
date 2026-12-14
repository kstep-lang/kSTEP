package dev.kstep.desktop.settings

import dev.kstep.desktop.fs.OwnerOnlyAcl
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal

private val logger = KotlinLogging.logger {}

/**
 * The two file operations the private config files of the desktop share (ADR-0095): a strict read of a small UTF-8 file
 * and an atomic write that is never group- or world-readable. Neither throws; failures are logged without paths.
 */
internal object PrivateConfigFile {
    /**
     * The text of [file], or `null` when it is not a regular file (a symbolic link is not followed), longer than
     * [maxBytes], not strictly valid UTF-8 or not readable.
     */
    fun readStrictUtf8(
        file: Path,
        maxBytes: Long,
    ): String? =
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > maxBytes) {
                null
            } else {
                val bytes =
                    Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(maxBytes.toInt() + 1) }
                if (bytes.size > maxBytes) {
                    null
                } else {
                    Charsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes))
                        .toString()
                }
            }
        } catch (e: Exception) {
            logger.debug { "private config read failed (${e::class.simpleName})" }
            null
        }

    /**
     * Writes [text] to `dir/name`: the folder is created `rwx------` when it is missing, the temporary file is created
     * `rw-------` where POSIX permissions exist (never widened and narrowed afterwards), then moved over the target
     * atomically. The temporary file is deleted in every case. `false` when anything failed.
     *
     * With [ownerOnly] a file system without POSIX permissions (Windows) gets the same guarantee by an ACL with one
     * entry for the owner: a missing folder and the temporary file are created with it, [verify] is asked before the
     * text goes in and again for the target after the move (a target that fails is deleted). Without any permission
     * model nothing is written.
     */
    fun writeAtomic(
        dir: Path,
        name: String,
        prefix: String,
        text: String,
        ownerOnly: Boolean = false,
        verify: (Path, UserPrincipal) -> Boolean = OwnerOnlyAcl::isOwnerOnly,
    ): Boolean {
        var tmp: Path? = null
        return try {
            if (!Files.isDirectory(dir)) createDir(dir, ownerOnly)
            val posix = Files.getFileStore(dir).supportsFileAttributeView("posix")
            var owner: UserPrincipal? = null
            tmp =
                when {
                    posix ->
                        Files.createTempFile(
                            dir,
                            prefix,
                            ".tmp",
                            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")),
                        )
                    ownerOnly -> {
                        if (!OwnerOnlyAcl.supported(dir)) return false
                        val probed = OwnerOnlyAcl.probeOwner(dir) ?: return false
                        owner = probed
                        Files.createTempFile(dir, prefix, ".tmp", OwnerOnlyAcl.fileAttribute(probed))
                    }
                    else -> Files.createTempFile(dir, prefix, ".tmp")
                }
            if (owner != null && !protectedBy(tmp, owner, verify)) return false
            Files.writeString(tmp, text)
            val target = dir.resolve(name)
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            if (owner != null && !protectedBy(target, owner, verify)) {
                Files.deleteIfExists(target)
                return false
            }
            true
        } catch (e: Exception) {
            logger.debug { "private config write failed (${e::class.simpleName})" }
            false
        } finally {
            try {
                tmp?.let { Files.deleteIfExists(it) }
            } catch (_: Exception) {
                // nothing to do
            }
        }
    }

    private fun protectedBy(
        file: Path,
        owner: UserPrincipal,
        verify: (Path, UserPrincipal) -> Boolean,
    ): Boolean = OwnerOnlyAcl.ownerOf(file) == owner && verify(file, owner)

    /** Creates the missing folder [dir]: `rwx------`, with [ownerOnly] on Windows an owner-only ACL, else plain. */
    private fun createDir(
        dir: Path,
        ownerOnly: Boolean,
    ) {
        if (ownerOnly && "posix" !in dir.fileSystem.supportedFileAttributeViews()) {
            val existing = generateSequence(dir.toAbsolutePath().parent) { it.parent }.firstOrNull(Files::isDirectory)
            val owner = existing?.takeIf(OwnerOnlyAcl::supported)?.let(OwnerOnlyAcl::probeOwner)
            if (owner != null) {
                Files.createDirectories(dir, OwnerOnlyAcl.dirAttribute(owner))
                return
            }
            // no owner or no ACLs: the write below decides, and it refuses
        }
        try {
            Files.createDirectories(
                dir,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
            )
        } catch (_: UnsupportedOperationException) {
            Files.createDirectories(dir)
        }
    }
}
