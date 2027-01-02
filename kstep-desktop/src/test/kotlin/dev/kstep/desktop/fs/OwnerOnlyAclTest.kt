package dev.kstep.desktop.fs

import dev.kstep.core.io.OwnerOnlyAcl
import dev.kstep.desktop.TestPlatform
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.BasicFileAttributes

private fun withBase(block: (Path) -> Unit) {
    val base = AclTestSupport.inheritedBase()
    try {
        block(base)
    } finally {
        base.toFile().deleteRecursively()
    }
}

private fun isReparse(path: Path): Boolean =
    OwnerOnlyAcl.isReparseDir(
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS),
    )

class OwnerOnlyAclTest :
    StringSpec({
        "a folder made with the attribute has one inheritable owner entry (ACL, skipped except on Windows)"
            .config(enabled = TestPlatform.ownerOnlyAcl) {
                withBase { base ->
                    val owner = OwnerOnlyAcl.probeOwner(base)!!
                    val dir = Files.createDirectory(base.resolve("d"), OwnerOnlyAcl.dirAttribute(owner))
                    val entry = AclTestSupport.view(dir).acl.single()
                    entry.type() shouldBe AclEntryType.ALLOW
                    entry.principal() shouldBe owner
                    entry.flags().containsAll(
                        listOf(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT),
                    ) shouldBe true
                    val file = Files.createFile(dir.resolve("f"))
                    val sub = Files.createDirectory(dir.resolve("s"))
                    OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe true
                    OwnerOnlyAcl.isOwnerOnly(sub, owner) shouldBe true
                    AclTestSupport.entries(file) shouldBe 1
                }
            }

        "a file made with the attribute inherits nothing (ACL, skipped except on Windows)"
            .config(enabled = TestPlatform.ownerOnlyAcl) {
                withBase { base ->
                    val owner = OwnerOnlyAcl.probeOwner(base)!!
                    val file = Files.createTempFile(base, "f", ".tmp", OwnerOnlyAcl.fileAttribute(owner))
                    AclTestSupport
                        .view(file)
                        .acl
                        .single()
                        .principal() shouldBe owner
                    OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe true
                }
            }

        "a default file is not owner-only until it is restricted (ACL, skipped except on Windows)"
            .config(enabled = TestPlatform.ownerOnlyAcl) {
                withBase { base ->
                    val file = Files.createFile(base.resolve("f"))
                    val owner = OwnerOnlyAcl.ownerOf(file)
                    OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe false
                    OwnerOnlyAcl.restrictFile(file, owner)
                    OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe true
                }
            }

        "a foreign entry, a deny entry and an empty ACL are not owner-only (ACL, skipped except on Windows)"
            .config(enabled = TestPlatform.ownerOnlyAcl) {
                withBase { base ->
                    val file = Files.createFile(base.resolve("f"))
                    val owner = OwnerOnlyAcl.ownerOf(file)
                    val other = AclTestSupport.foreignPrincipal(owner)
                    val own = OwnerOnlyAcl.fileEntry(owner)
                    val view = AclTestSupport.view(file)
                    view.acl = listOf(own, OwnerOnlyAcl.fileEntry(other))
                    OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe false
                    val deny =
                        AclEntry
                            .newBuilder(OwnerOnlyAcl.fileEntry(other))
                            .setType(AclEntryType.DENY)
                            .build()
                    view.acl = listOf(deny, own)
                    OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe false
                    view.acl = emptyList()
                    OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe false
                }
            }

        "a junction is a reparse folder, a plain folder is not (ACL, skipped except on Windows)"
            .config(enabled = TestPlatform.ownerOnlyAcl) {
                withBase { base ->
                    val target = Files.createDirectory(base.resolve("t"))
                    val link = base.resolve("j")
                    AclTestSupport.junction(link, target)
                    try {
                        isReparse(link) shouldBe true
                        isReparse(target) shouldBe false
                    } finally {
                        Files.delete(link)
                    }
                }
            }

        "a symbolic link is a reparse folder, a plain folder is not (skipped without symlink support)"
            .config(enabled = TestPlatform.symlinksSupported) {
                val base = Files.createTempDirectory("acl-link")
                try {
                    val target = Files.createDirectory(base.resolve("t"))
                    val link = Files.createSymbolicLink(base.resolve("l"), target)
                    isReparse(link) shouldBe true
                    isReparse(target) shouldBe false
                    Files.delete(link)
                } finally {
                    base.toFile().deleteRecursively()
                }
            }
    })
