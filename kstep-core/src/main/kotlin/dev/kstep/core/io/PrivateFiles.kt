package dev.kstep.core.io

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal

/**
 * A private file or folder could not be made owner-only (ADR-0246). Extends [IOException] on purpose: existing catch
 * blocks turn it into their structured error. Never holds a path.
 */
class PrivateFileException(
    val reason: Reason,
    cause: Throwable? = null,
) : IOException(reason.text, cause) {
    enum class Reason(
        val text: String,
    ) {
        NO_PERMISSION_MODEL("the file system has neither POSIX permissions nor access control lists"),
        OWNER_UNKNOWN("the owner of new files cannot be determined"),
        NOT_APPLIED("the owner-only protection was not applied"),
    }
}

/**
 * Files and folders that only their owner may access, protected from the moment of creation (ADR-0246): mode
 * `rwx------` / `rw-------` where POSIX permissions exist, else an ACL with one entry for the owner ([OwnerOnlyAcl]),
 * checked after creation. There is no unprotected fallback: a file system with neither model is refused. Only what a
 * call created itself is ever deleted by it. Nothing here logs.
 *
 * Not API: public only because the kSTEP modules share it.
 */
object PrivateFiles {
    // A temporary folder is judged by its file system, an existing (configuration) folder by its file store.
    private val temporary =
        PrivateFileCreator({ "posix" in it.fileSystem.supportedFileAttributeViews() }, JdkAclOps)
    private val stored =
        PrivateFileCreator({ Files.getFileStore(it).supportsFileAttributeView("posix") }, JdkAclOps)

    /** A new, randomly named folder below [base]. [verify] is asked only where an ACL protects the folder. */
    fun createTempDirectory(
        prefix: String,
        base: Path = Path.of(System.getProperty("java.io.tmpdir")),
        verify: (Path, UserPrincipal) -> Boolean = OwnerOnlyAcl::isOwnerOnly,
    ): Path = temporary.createTempDirectory(prefix, base, verify)

    /** A new, empty, randomly named file in the existing folder [dir]. */
    fun createTempFile(
        dir: Path,
        prefix: String,
        suffix: String,
    ): Path = stored.createTempFile(dir, prefix, suffix)

    /** Creates the empty file [file]; like `CREATE_NEW`, an existing file or link fails and stays untouched. */
    fun createFile(file: Path): Path = stored.createFile(file)

    /** Creates the missing folders of [dir]; an existing folder is left alone, whatever its permissions are. */
    fun createDirectories(dir: Path) = stored.createDirectories(dir)

    /**
     * Writes [text] to `dir/name`: temporary file, check, write, atomic move over the target, check of the target.
     * A target that fails the last check is deleted. The temporary file is deleted in every case.
     *
     * @throws IOException when anything failed; [PrivateFileException] when the protection is the reason.
     */
    fun writeAtomic(
        dir: Path,
        name: String,
        prefix: String,
        text: String,
        verify: (Path, UserPrincipal) -> Boolean = OwnerOnlyAcl::isOwnerOnly,
    ) = stored.writeAtomic(dir, name, prefix, text, verify)
}

/** Seam for macOS tests; production is [OwnerOnlyAcl]. */
internal interface AclOps {
    fun supported(path: Path): Boolean

    fun probeOwner(folder: Path): UserPrincipal?

    fun ownerOf(path: Path): UserPrincipal

    fun isOwnerOnly(
        path: Path,
        owner: UserPrincipal,
    ): Boolean

    fun dirAttributes(owner: UserPrincipal): Array<FileAttribute<*>>

    fun fileAttributes(owner: UserPrincipal): Array<FileAttribute<*>>
}

private object JdkAclOps : AclOps {
    override fun supported(path: Path): Boolean = OwnerOnlyAcl.supported(path)

    override fun probeOwner(folder: Path): UserPrincipal? = OwnerOnlyAcl.probeOwner(folder)

    override fun ownerOf(path: Path): UserPrincipal = OwnerOnlyAcl.ownerOf(path)

    override fun isOwnerOnly(
        path: Path,
        owner: UserPrincipal,
    ): Boolean = OwnerOnlyAcl.isOwnerOnly(path, owner)

    override fun dirAttributes(owner: UserPrincipal): Array<FileAttribute<*>> =
        arrayOf(OwnerOnlyAcl.dirAttribute(owner))

    override fun fileAttributes(owner: UserPrincipal): Array<FileAttribute<*>> =
        arrayOf(OwnerOnlyAcl.fileAttribute(owner))
}

internal class PrivateFileCreator(
    private val posix: (Path) -> Boolean,
    private val acl: AclOps,
) {
    private val dirMode: Array<FileAttribute<*>>
        get() = arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))

    private val fileMode: Array<FileAttribute<*>>
        get() = arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))

    fun createTempDirectory(
        prefix: String,
        base: Path,
        verify: (Path, UserPrincipal) -> Boolean = acl::isOwnerOnly,
    ): Path {
        if (posix(base)) return Files.createTempDirectory(base, prefix, *dirMode)
        val owner = requireOwner(base)
        val dir = applying { Files.createTempDirectory(base, prefix, *acl.dirAttributes(owner)) }
        requireProtected(dir, owner, verify) { Files.deleteIfExists(dir) }
        return dir
    }

    fun createTempFile(
        dir: Path,
        prefix: String,
        suffix: String,
    ): Path {
        if (posix(dir)) return Files.createTempFile(dir, prefix, suffix, *fileMode)
        return aclTempFile(dir, prefix, suffix, requireOwner(dir), acl::isOwnerOnly)
    }

    fun createFile(file: Path): Path {
        val parent = file.toAbsolutePath().parent ?: file.toAbsolutePath()
        if (posix(parent)) return Files.createFile(file, *fileMode)
        val owner = requireOwner(parent)
        // Fails on an existing file or link before anything could be deleted.
        applying { Files.createFile(file, *acl.fileAttributes(owner)) }
        requireProtected(file, owner, acl::isOwnerOnly) { Files.deleteIfExists(file) }
        return file
    }

    fun createDirectories(dir: Path) {
        if (Files.isDirectory(dir)) return
        val missing = ArrayDeque<Path>()
        var existing: Path? = dir.toAbsolutePath()
        while (existing != null && !Files.isDirectory(existing)) {
            missing.addFirst(existing)
            existing = existing.parent
        }
        val anchor = existing ?: throw IOException("no existing parent folder")
        val isPosix = posix(anchor)
        val owner = if (isPosix) null else requireOwner(anchor)
        val created = ArrayDeque<Path>()
        var done = false
        try {
            for (next in missing) {
                try {
                    if (owner == null) {
                        Files.createDirectory(next, *dirMode)
                    } else {
                        applying { Files.createDirectory(next, *acl.dirAttributes(owner)) }
                    }
                } catch (e: FileAlreadyExistsException) {
                    // somebody else made it meanwhile: not ours, left alone
                    if (Files.isDirectory(next)) continue
                    throw e
                }
                created.addFirst(next)
                if (owner != null) requireProtected(next, owner, acl::isOwnerOnly) {}
            }
            done = true
        } finally {
            // deepest first; a folder somebody filled meanwhile stays
            if (!done) created.forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    fun writeAtomic(
        dir: Path,
        name: String,
        prefix: String,
        text: String,
        verify: (Path, UserPrincipal) -> Boolean = acl::isOwnerOnly,
    ) {
        createDirectories(dir)
        val owner = if (posix(dir)) null else requireOwner(dir)
        // checked before the text goes in
        val tmp =
            if (owner == null) {
                Files.createTempFile(dir, prefix, ".tmp", *fileMode)
            } else {
                aclTempFile(dir, prefix, ".tmp", owner, verify)
            }
        try {
            Files.writeString(tmp, text)
            val target = dir.resolve(name)
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            if (owner != null) requireProtected(target, owner, verify) { Files.deleteIfExists(target) }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private fun aclTempFile(
        dir: Path,
        prefix: String,
        suffix: String,
        owner: UserPrincipal,
        verify: (Path, UserPrincipal) -> Boolean,
    ): Path {
        val file = applying { Files.createTempFile(dir, prefix, suffix, *acl.fileAttributes(owner)) }
        requireProtected(file, owner, verify) { Files.deleteIfExists(file) }
        return file
    }

    private fun requireOwner(folder: Path): UserPrincipal {
        if (!acl.supported(folder)) throw PrivateFileException(PrivateFileException.Reason.NO_PERMISSION_MODEL)
        return acl.probeOwner(folder) ?: throw PrivateFileException(PrivateFileException.Reason.OWNER_UNKNOWN)
    }

    /** A provider that cannot set the ACL at creation time says so with an [UnsupportedOperationException]. */
    private fun <T> applying(create: () -> T): T =
        try {
            create()
        } catch (_: UnsupportedOperationException) {
            throw PrivateFileException(PrivateFileException.Reason.NOT_APPLIED)
        }

    /** Runs [discard] and throws unless [path] is owned by [owner] and owner-only; also when the check itself fails. */
    private fun requireProtected(
        path: Path,
        owner: UserPrincipal,
        verify: (Path, UserPrincipal) -> Boolean,
        discard: () -> Unit,
    ) {
        var protected = false
        try {
            protected =
                try {
                    acl.ownerOf(path) == owner && verify(path, owner)
                } catch (_: Exception) {
                    false // the cause would carry a path
                }
        } finally {
            if (!protected) runCatching { discard() }
        }
        if (!protected) throw PrivateFileException(PrivateFileException.Reason.NOT_APPLIED)
    }
}
