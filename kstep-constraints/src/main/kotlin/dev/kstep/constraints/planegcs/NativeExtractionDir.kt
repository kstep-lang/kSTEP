package dev.kstep.constraints.planegcs

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal

/**
 * The private folder a bundled native library is extracted into (ADR-0246): mode `rwx------` with POSIX permissions,
 * else an ACL with one entry for the owner, set at creation, inherited by the extracted file and checked. There is no
 * unprotected fallback. No message carries a path.
 *
 * This file exists twice, identical except for the package line, in kstep-geometry and kstep-constraints: the modules
 * share no dependency. A test of the CI scripts compares the two copies. The other modules use `PrivateFiles` of
 * kstep-core.
 */
internal object NativeExtractionDir {
    private const val NOT_APPLIED = "the owner-only protection of the native library folder was not applied"

    /** A new folder below [base]. @throws IOException when it cannot be protected; nothing is left behind. */
    fun create(
        prefix: String,
        base: Path = Path.of(System.getProperty("java.io.tmpdir")),
        posix: Boolean = "posix" in base.fileSystem.supportedFileAttributeViews(),
        verify: (Path, UserPrincipal) -> Boolean = ::isOwnerOnly,
    ): Path {
        if (posix) {
            return Files.createTempDirectory(
                base,
                prefix,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
            )
        }
        if (!Files.getFileStore(base).supportsFileAttributeView(AclFileAttributeView::class.java)) {
            throw IOException("the file system has neither POSIX permissions nor access control lists")
        }
        val owner = probeOwner(base) ?: throw IOException("the owner of new files cannot be determined")
        val dir =
            try {
                Files.createTempDirectory(base, prefix, ownerOnlyAttribute(owner))
            } catch (_: UnsupportedOperationException) {
                throw IOException(NOT_APPLIED)
            }
        var protected = false
        try {
            protected = ownerOf(dir) == owner && verify(dir, owner)
        } finally {
            if (!protected) Files.deleteIfExists(dir)
        }
        if (!protected) throw IOException(NOT_APPLIED)
        return dir
    }

    /** The extracted library, before its path is returned: it must have inherited the entry. No-op with POSIX. */
    fun requireProtected(file: Path) {
        if ("posix" in file.fileSystem.supportedFileAttributeViews()) return
        val owner = ownerOf(file.toAbsolutePath().parent)
        if (ownerOf(file) != owner || !isOwnerOnly(file, owner)) throw IOException(NOT_APPLIED)
    }

    private fun ownerOf(path: Path): UserPrincipal = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS)

    private fun isOwnerOnly(
        path: Path,
        owner: UserPrincipal,
    ): Boolean {
        val view =
            Files.getFileAttributeView(path, AclFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
                ?: return false
        val acl = view.acl
        return acl.isNotEmpty() && acl.all { it.type() == AclEntryType.ALLOW && it.principal() == owner }
    }

    /** The owner of a fresh file in [folder], not the user name: an elevated process may own as Administrators. */
    private fun probeOwner(folder: Path): UserPrincipal? =
        try {
            val probe = Files.createTempFile(folder, ".probe-", ".tmp")
            try {
                ownerOf(probe)
            } finally {
                Files.deleteIfExists(probe)
            }
        } catch (_: Exception) {
            null
        }

    private fun ownerOnlyAttribute(owner: UserPrincipal): FileAttribute<List<AclEntry>> {
        val entry =
            AclEntry
                .newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(*AclEntryPermission.entries.toTypedArray())
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build()
        return object : FileAttribute<List<AclEntry>> {
            override fun name(): String = "acl:acl"

            override fun value(): List<AclEntry> = listOf(entry)
        }
    }
}
