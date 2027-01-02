package dev.kstep.desktop.settings

import dev.kstep.core.io.OwnerOnlyAcl
import dev.kstep.core.io.PrivateFiles
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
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
     * Writes [text] to `dir/name` through [PrivateFiles.writeAtomic] (ADR-0246): owner-only from creation, atomic,
     * [verify] is asked where an ACL protects the file. `false` when anything failed, also on a file system without
     * any permission model; nothing is thrown.
     */
    fun writeAtomic(
        dir: Path,
        name: String,
        prefix: String,
        text: String,
        verify: (Path, UserPrincipal) -> Boolean = OwnerOnlyAcl::isOwnerOnly,
    ): Boolean =
        try {
            PrivateFiles.writeAtomic(dir, name, prefix, text, verify)
            true
        } catch (e: Exception) {
            logger.debug { "private config write failed (${e::class.simpleName})" }
            false
        }
}
