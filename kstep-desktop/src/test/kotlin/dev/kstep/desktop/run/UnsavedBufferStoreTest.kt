package dev.kstep.desktop.run

import dev.kstep.cli.UnsavedBufferInput
import dev.kstep.desktop.TestPlatform
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import java.security.MessageDigest

/** The private folder of "Run Unsaved" (ADR-0086): owner, permissions, links, names and limits. */
class UnsavedBufferStoreTest :
    StringSpec({
        fun sha(bytes: ByteArray) =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun withBase(body: (Path) -> Unit) {
            val base = Files.createTempDirectory("unsaved-store").toRealPath()
            try {
                body(base)
            } finally {
                base.toFile().deleteRecursively()
            }
        }

        fun perms(path: Path) = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))

        fun aclView(path: Path) = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
        val aclOnly = !TestPlatform.posixPermissions && TestPlatform.isWindows

        "a buffer is a 0600 file in a 0700 folder (skipped without POSIX permissions)".config(
            enabled = TestPlatform.posixPermissions,
        ) {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                val ok = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                perms(ok.path) shouldBe "rw-------"
                perms(ok.path.parent) shouldBe "rwx------"
                store.close()
            }
        }

        "a buffer is an owner-only file in an owner-only folder (ACL, skipped except on Windows)".config(
            enabled = aclOnly,
        ) {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                val ok = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                for (path in listOf(ok.path.parent, ok.path)) {
                    val entry = aclView(path).acl.single()
                    entry.type() shouldBe AclEntryType.ALLOW
                    entry.principal() shouldBe Files.getOwner(ok.path.parent)
                }
                store.close()
                Files.exists(ok.path.parent) shouldBe false
            }
        }

        "an extra ACL entry is unsafe and not repaired (skipped except on Windows)".config(enabled = aclOnly) {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                val first = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                val dir = first.path.parent
                // "Everyone" is a well-known SID; its name is the English one on every system Java resolves it on,
                // else the German one
                val lookup = dir.fileSystem.userPrincipalLookupService
                val everyone =
                    runCatching { lookup.lookupPrincipalByName("Everyone") }
                        .getOrElse { lookup.lookupPrincipalByName("Jeder") }
                val extra =
                    AclEntry
                        .newBuilder()
                        .setType(AclEntryType.ALLOW)
                        .setPrincipal(everyone)
                        .setPermissions(AclEntryPermission.LIST_DIRECTORY)
                        .build()
                aclView(dir).acl = aclView(dir).acl + extra
                val widened = aclView(dir).acl
                store.write("b").shouldBeInstanceOf<UnsavedBufferStore.Written.Unsafe>()
                aclView(dir).acl shouldBe widened
                store.close()
            }
        }

        "a buffer that did not inherit the owner-only entry is removed and unsafe (skipped except on Windows)".config(
            enabled = aclOnly,
        ) {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                val first = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                val dir = first.path.parent
                // the folder stays owner-only, so its check passes; without inheritance a new file gets the
                // default ACL of the process instead
                val entry = aclView(dir).acl.single()
                aclView(dir).acl =
                    listOf(
                        AclEntry
                            .newBuilder()
                            .setType(entry.type())
                            .setPrincipal(entry.principal())
                            .setPermissions(entry.permissions())
                            .build(),
                    )
                store.write("b") shouldBe UnsavedBufferStore.Written.Unsafe("permissions of the buffer")
                Files.list(dir).use { it.toList() } shouldBe listOf(first.path)
                store.close()
            }
        }

        "a buffer has a random UUID name in one folder, with the hash of its bytes" {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                val ok = store.write("val x = 1\n").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                UnsavedBufferInput.FILE_NAME.matches(ok.path.fileName.toString()) shouldBe true
                ok.path.parent.parent shouldBe base
                Files.readString(ok.path) shouldBe "val x = 1\n"
                ok.sha256Hex shouldBe sha("val x = 1\n".toByteArray())
                val second = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                second.path.parent shouldBe ok.path.parent
                (second.path != ok.path) shouldBe true
                store.close()
            }
        }

        "the folder is replaced by a link: nothing is written, it is unsafe (skipped without symlink support)".config(
            enabled = TestPlatform.symlinksSupported,
        ) {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                val first = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                val dir = first.path.parent
                val moved = base.resolve("moved")
                Files.move(dir, moved)
                Files.createSymbolicLink(dir, moved)
                store.write("b").shouldBeInstanceOf<UnsavedBufferStore.Written.Unsafe>()
                Files.list(moved).use { it.count() } shouldBe 1L
            }
        }

        "wider permissions are unsafe and are not repaired (skipped without POSIX permissions)".config(
            enabled = TestPlatform.posixPermissions,
        ) {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                val first = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                val dir = first.path.parent
                Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"))
                store.write("b").shouldBeInstanceOf<UnsavedBufferStore.Written.Unsafe>()
                perms(dir) shouldBe "rwxr-xr-x"
                Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"))
            }
        }

        "a folder of another owner is unsafe" {
            withBase { base ->
                val stranger =
                    object : UserPrincipal {
                        override fun getName(): String = "somebody-else"
                    }
                val store = UnsavedBufferStore(base, currentOwner = { stranger })
                store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Unsafe>()
            }
        }

        "an existing file with the next name is never overwritten" {
            withBase { base ->
                val store = UnsavedBufferStore(base, newName = { "same.kstep.kts" })
                val first = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                store.write("again").shouldBeInstanceOf<UnsavedBufferStore.Written.Failed>() // CREATE_NEW refuses
                Files.readString(first.path) shouldBe "a"
                store.close()
            }
        }

        "a pre-planted link with the next name is never followed (skipped without symlink support)".config(
            enabled = TestPlatform.symlinksSupported,
        ) {
            withBase { base ->
                var next = "first.kstep.kts"
                val store = UnsavedBufferStore(base, newName = { next })
                val first = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                val dir = first.path.parent
                val target = base.resolve("target.txt")
                Files.writeString(target, "precious")
                Files.createSymbolicLink(dir.resolve("planted.kstep.kts"), target)
                next = "planted.kstep.kts"
                store.write("evil").shouldBeInstanceOf<UnsavedBufferStore.Written.Failed>()
                Files.readString(target) shouldBe "precious"
            }
        }

        "one MiB is accepted, one byte more is too large and creates nothing" {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                store.write("a".repeat(UnsavedRunPolicy.MAX_BYTES)).shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                val other = UnsavedBufferStore(base)
                other.write("a".repeat(UnsavedRunPolicy.MAX_BYTES + 1)) shouldBe UnsavedBufferStore.Written.TooLarge
                Files.list(base).use { it.count() } shouldBe 1L // only the first store's folder
                store.close()
            }
        }

        "the limits of the desktop and of the worker are the same" {
            UnsavedRunPolicy.MAX_BYTES shouldBe UnsavedBufferInput.MAX_BYTES
        }

        "delete removes a file and close removes the folder" {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                val ok = store.write("a").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                store.delete(ok.path)
                Files.exists(ok.path) shouldBe false
                store.delete(ok.path) // already gone: no failure
                store.close()
                Files.exists(ok.path.parent) shouldBe false
                store.write("b").shouldBeInstanceOf<UnsavedBufferStore.Written.Failed>()
            }
        }

        "after each ended run only the folder remains: at most one buffer file lives at a time" {
            withBase { base ->
                val store = UnsavedBufferStore(base)
                var maxFiles = 0
                repeat(5) { i ->
                    val ok = store.write("run $i").shouldBeInstanceOf<UnsavedBufferStore.Written.Ok>()
                    val count = Files.list(ok.path.parent).use { it.count() }
                    if (count > maxFiles) maxFiles = count.toInt()
                    store.delete(ok.path)
                    Files.list(ok.path.parent).use { it.count() } shouldBe 0L
                }
                maxFiles shouldBe 1
                store.close()
            }
        }
    })
