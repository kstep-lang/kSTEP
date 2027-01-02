package dev.kstep.core.io

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.UserPrincipal

/**
 * The owner-only protection of files and folders on a file system with ACLs and without POSIX permissions (Windows,
 * NTFS): one ALLOW entry for the owner and nothing else. Passed as an attribute at creation time, the entry replaces
 * what would be inherited from the parent, so there is no moment with wider rights.
 *
 * "Owner" is always the actual owner of a new file ([probeOwner]), not the user name: an elevated process may create
 * files owned by the Administrators group. Privileged accounts (SYSTEM, backup) are not excluded by any ACL.
 *
 * Not API: public only because the kSTEP modules share it.
 */
object OwnerOnlyAcl {
    private const val ACL_ATTRIBUTE = "acl:acl"

    /** True when the file system of the existing [path] has ACLs. */
    fun supported(path: Path): Boolean =
        Files.getFileStore(path).supportsFileAttributeView(AclFileAttributeView::class.java)

    /** Everything for [owner], inherited by what is created inside the folder. */
    fun dirEntry(owner: UserPrincipal): AclEntry =
        entry(owner)
            .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
            .build()

    /** Everything for [owner], for a single file. */
    fun fileEntry(owner: UserPrincipal): AclEntry = entry(owner).build()

    /** The ACL of a new folder, for `createDirectory` and friends. */
    fun dirAttribute(owner: UserPrincipal): FileAttribute<List<AclEntry>> = attribute(dirEntry(owner))

    /** The ACL of a new file, for `createTempFile` and friends. */
    fun fileAttribute(owner: UserPrincipal): FileAttribute<List<AclEntry>> = attribute(fileEntry(owner))

    /** Replaces the ACL of the existing folder [dir] by [dirEntry]. Files already inside keep their own ACL. */
    fun restrict(
        dir: Path,
        owner: UserPrincipal,
    ) {
        view(dir).acl = listOf(dirEntry(owner))
    }

    /** Replaces the ACL of the existing [file] by [fileEntry]. */
    fun restrictFile(
        file: Path,
        owner: UserPrincipal,
    ) {
        view(file).acl = listOf(fileEntry(owner))
    }

    /** `true` only for a non-empty ACL whose every entry allows something to [owner] and to nobody else. */
    fun isOwnerOnly(
        path: Path,
        owner: UserPrincipal,
    ): Boolean {
        val acl = view(path).acl
        return acl.isNotEmpty() && acl.all { it.type() == AclEntryType.ALLOW && it.principal() == owner }
    }

    fun ownerOf(path: Path): UserPrincipal = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS)

    /** The owner of a fresh file in [folder]; `null` if it cannot be determined. No JDK-internal user API (jlink). */
    fun probeOwner(folder: Path): UserPrincipal? =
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

    /**
     * True for a symbolic link and for any other reparse point. A Windows junction is not a symbolic link: it reports
     * `isDirectory` and `isOther`. A directory never reports `isOther` on Linux or macOS.
     */
    fun isReparseDir(attrs: BasicFileAttributes): Boolean = attrs.isSymbolicLink || attrs.isOther

    private fun entry(owner: UserPrincipal): AclEntry.Builder =
        AclEntry
            .newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(owner)
            .setPermissions(*AclEntryPermission.entries.toTypedArray())

    private fun attribute(entry: AclEntry): FileAttribute<List<AclEntry>> =
        object : FileAttribute<List<AclEntry>> {
            override fun name(): String = ACL_ATTRIBUTE

            override fun value(): List<AclEntry> = listOf(entry)
        }

    private fun view(path: Path): AclFileAttributeView =
        Files.getFileAttributeView(path, AclFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
            ?: throw IOException("no ACL view")
}
