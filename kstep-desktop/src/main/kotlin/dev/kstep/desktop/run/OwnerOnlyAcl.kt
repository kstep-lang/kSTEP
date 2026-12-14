package dev.kstep.desktop.run

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.UserPrincipal

/** The owner-only protection of a folder on a file system with ACLs and without POSIX permissions (Windows, NTFS). */
internal object OwnerOnlyAcl {
    fun supported(dir: Path): Boolean =
        Files.getFileStore(dir).supportsFileAttributeView(AclFileAttributeView::class.java)

    /** Replaces the ACL of [dir] by one entry: everything for [owner], inherited by what is created inside. */
    fun restrict(
        dir: Path,
        owner: UserPrincipal,
    ) {
        val entry =
            AclEntry
                .newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(*AclEntryPermission.entries.toTypedArray())
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build()
        view(dir).acl = listOf(entry)
    }

    /** `true` only for a non-empty ACL whose every entry allows something to [owner] and to nobody else. */
    fun isOwnerOnly(
        path: Path,
        owner: UserPrincipal,
    ): Boolean {
        val acl = view(path).acl
        return acl.isNotEmpty() && acl.all { it.type() == AclEntryType.ALLOW && it.principal() == owner }
    }

    private fun view(path: Path): AclFileAttributeView =
        Files.getFileAttributeView(path, AclFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
            ?: throw IOException("no ACL view")
}
