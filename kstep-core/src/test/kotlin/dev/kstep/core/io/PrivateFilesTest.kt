package dev.kstep.core.io

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal

private val isWindows = System.getProperty("os.name").startsWith("Windows")

private class Principal(
    private val value: String,
) : UserPrincipal {
    override fun getName(): String = value
}

/** An ACL model that exists only in the test: attributes are empty, the answers are chosen per case. */
private class FakeAcl(
    val supported: Boolean = true,
    val owner: UserPrincipal? = Principal("me"),
    val actualOwner: UserPrincipal? = owner,
    val check: (Path) -> Boolean = { true },
) : AclOps {
    override fun supported(path: Path): Boolean = supported

    override fun probeOwner(folder: Path): UserPrincipal? = owner

    override fun ownerOf(path: Path): UserPrincipal = checkNotNull(actualOwner)

    override fun isOwnerOnly(
        path: Path,
        owner: UserPrincipal,
    ): Boolean = check(path)

    override fun dirAttributes(owner: UserPrincipal): Array<FileAttribute<*>> = emptyArray()

    override fun fileAttributes(owner: UserPrincipal): Array<FileAttribute<*>> = emptyArray()
}

private fun creator(acl: AclOps) = PrivateFileCreator({ false }, acl)

private fun entries(dir: Path): List<String> =
    Files.walk(dir).use { walk -> walk.filter { it != dir }.map { dir.relativize(it).toString() }.toList() }

private fun scratch(): Path = Files.createTempDirectory("private-files-test").toRealPath()

private fun refusals(): Map<String, Pair<FakeAcl, PrivateFileException.Reason>> =
    mapOf(
        "no permission model" to (FakeAcl(supported = false) to PrivateFileException.Reason.NO_PERMISSION_MODEL),
        "owner unknown" to (FakeAcl(owner = null) to PrivateFileException.Reason.OWNER_UNKNOWN),
        "foreign owner" to (FakeAcl(actualOwner = Principal("them")) to PrivateFileException.Reason.NOT_APPLIED),
        "not owner-only" to (FakeAcl(check = { false }) to PrivateFileException.Reason.NOT_APPLIED),
        "the check throws" to
            (FakeAcl(check = { throw IOException(it.toString()) }) to PrivateFileException.Reason.NOT_APPLIED),
    )

class PrivateFilesTest :
    StringSpec({
        "the platform detection of this spec is right" {
            isWindows shouldBe (File.separatorChar == '\\')
        }

        refusals().forEach { (case, expected) ->
            val (acl, reason) = expected
            "refused, nothing left behind, no path in the message: $case" {
                val base = scratch()
                val private = creator(acl)
                listOf<() -> Unit>(
                    { private.createTempDirectory("d-", base) },
                    { private.createTempFile(base, "f-", ".tmp") },
                    { private.createFile(base.resolve("f")) },
                    { private.createDirectories(base.resolve("a/b")) },
                    { private.writeAtomic(base, "target", "t-", "text") },
                ).forEach { call ->
                    val failure = runCatching { call() }.exceptionOrNull() as PrivateFileException
                    failure.reason shouldBe reason
                    failure.message.orEmpty() shouldNotContain base.fileName.toString()
                    failure.cause shouldBe null
                    entries(base).shouldBeEmpty()
                }
            }
        }

        "a failing check before the write leaves the old target and no temporary file" {
            val base = scratch()
            Files.writeString(base.resolve("target"), "old")
            runCatching {
                creator(FakeAcl()).writeAtomic(base, "target", "t-", "new") { _, _ -> false }
            }.isFailure shouldBe true
            Files.readString(base.resolve("target")) shouldBe "old"
            entries(base) shouldBe listOf("target")
        }

        "a failing check after the move removes the target" {
            val base = scratch()
            Files.writeString(base.resolve("target"), "old")
            runCatching {
                creator(FakeAcl()).writeAtomic(base, "target", "t-", "new") { path, _ ->
                    path.fileName.toString() != "target"
                }
            }.isFailure shouldBe true
            entries(base).shouldBeEmpty()
        }

        "createFile on an existing file throws and does not delete it" {
            val base = scratch()
            val file = base.resolve("f")
            Files.writeString(file, "keep")
            listOf(creator(FakeAcl()), PrivateFileCreator({ false }, FakeAcl(check = { false }))).forEach {
                runCatching { it.createFile(file) }.exceptionOrNull()!!::class shouldBe
                    FileAlreadyExistsException::class
                Files.readString(file) shouldBe "keep"
            }
            runCatching { PrivateFiles.createFile(file) }.isFailure shouldBe true
            Files.readString(file) shouldBe "keep"
        }

        "an existing folder is left alone" {
            val base = scratch()
            creator(FakeAcl(supported = false)).createDirectories(base)
            PrivateFiles.createDirectories(base)
            Files.isDirectory(base) shouldBe true
        }

        "the public functions work and write the text" {
            val base = scratch()
            val dir = base.resolve("with blank & Umlaut äöü 漢字").resolve("nested")
            PrivateFiles.createDirectories(dir)
            PrivateFiles.writeAtomic(dir, "t.json", "t", "text")
            PrivateFiles.writeAtomic(dir, "t.json", "t", "other")
            Files.readString(dir.resolve("t.json")) shouldBe "other"
            entries(dir) shouldBe listOf("t.json")
        }

        if (!isWindows) {
            fun mode(path: Path): String = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))

            "POSIX: folders are rwx------ and files rw-------" {
                val base = scratch()
                val dir = PrivateFiles.createTempDirectory("d-", base)
                mode(dir) shouldBe "rwx------"
                mode(PrivateFiles.createTempFile(dir, "f-", ".tmp")) shouldBe "rw-------"
                mode(PrivateFiles.createFile(dir.resolve("f"))) shouldBe "rw-------"
                PrivateFiles.createDirectories(dir.resolve("a/b"))
                mode(dir.resolve("a")) shouldBe "rwx------"
                mode(dir.resolve("a/b")) shouldBe "rwx------"
                PrivateFiles.writeAtomic(dir, "t", "t", "text")
                mode(dir.resolve("t")) shouldBe "rw-------"
            }
        }

        if (System.getProperty("os.name").startsWith("Mac")) {
            "the real ACL implementation refuses a file system without ACLs" {
                val base = scratch()
                val failure =
                    runCatching {
                        PrivateFileCreator({ false }, RealAclProbe).createTempDirectory("d-", base)
                    }.exceptionOrNull() as PrivateFileException
                failure.reason shouldBe PrivateFileException.Reason.NO_PERMISSION_MODEL
                entries(base).shouldBeEmpty()
            }
        }

        if (isWindows) {
            // Below the user profile, with inherited entries: the helper must replace them.
            fun profileFolder(): Path =
                Files.createTempDirectory(Path.of(System.getProperty("user.home")), "kstep private & äöü 漢字 ")

            fun acl(path: Path): List<AclEntry> = Files.getFileAttributeView(path, AclFileAttributeView::class.java).acl

            fun ownerOnly(path: Path) {
                val entry = acl(path).single()
                entry.type() shouldBe AclEntryType.ALLOW
                entry.principal() shouldBe Files.getOwner(path)
            }

            "Windows: everything the helper creates has exactly one entry for the owner" {
                val base = profileFolder()
                try {
                    val dir = PrivateFiles.createTempDirectory("d-", base)
                    ownerOnly(dir)
                    ownerOnly(PrivateFiles.createTempFile(dir, "f-", ".tmp"))
                    ownerOnly(PrivateFiles.createTempFile(base, "f-", ".tmp"))
                    ownerOnly(PrivateFiles.createFile(base.resolve("single file")))
                    PrivateFiles.createDirectories(base.resolve("a & b/ü/漢"))
                    ownerOnly(base.resolve("a & b"))
                    ownerOnly(base.resolve("a & b/ü"))
                    ownerOnly(base.resolve("a & b/ü/漢"))
                    // a child created without any attribute inherits the entry
                    ownerOnly(Files.createFile(dir.resolve("child")))
                } finally {
                    base.toFile().deleteRecursively()
                }
            }

            "Windows: an existing wide target is replaced by a protected one" {
                val base = profileFolder()
                try {
                    val target = base.resolve("settings & ü.json")
                    Files.writeString(target, "old")
                    val view = Files.getFileAttributeView(target, AclFileAttributeView::class.java)
                    val everyone =
                        target.fileSystem.userPrincipalLookupService.lookupPrincipalByGroupName("Everyone")
                    view.acl =
                        view.acl +
                        AclEntry
                            .newBuilder()
                            .setType(AclEntryType.ALLOW)
                            .setPrincipal(everyone)
                            .setPermissions(AclEntryPermission.READ_DATA)
                            .build()
                    PrivateFiles.writeAtomic(base, target.fileName.toString(), "t", "new")
                    ownerOnly(target)
                    Files.readString(target) shouldBe "new"
                } finally {
                    base.toFile().deleteRecursively()
                }
            }
        }
    })

private object RealAclProbe : AclOps {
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
