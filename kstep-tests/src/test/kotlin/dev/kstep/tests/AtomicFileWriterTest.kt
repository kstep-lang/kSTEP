package dev.kstep.tests

import dev.kstep.core.io.AtomicFileWriter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

private fun Path.leftovers(): List<String> =
    Files.list(this).use { s -> s.map { it.fileName.toString() }.filter { it.startsWith(".kstep-") }.toList() }

private fun withRoot(block: (Path) -> Unit) {
    val root = Files.createTempDirectory("kstep-atomic-")
    try {
        block(root)
    } finally {
        root.toFile().deleteRecursively()
    }
}

/** Creates a symbolic link or returns false where the platform or its privileges do not allow it. */
private fun tryLink(
    link: Path,
    to: Path,
): Boolean =
    try {
        Files.createSymbolicLink(link, to)
        true
    } catch (_: UnsupportedOperationException) {
        false
    } catch (_: IOException) {
        false
    }

class AtomicFileWriterTest :
    StringSpec({
        "writes the bytes and returns the absolute normalized path" {
            withRoot { root ->
                val written = AtomicFileWriter.writeString(root.resolve("a/../out.txt"), "hello \u00e4")
                written shouldBe root.resolve("out.txt").toAbsolutePath().normalize()
                written.isAbsolute shouldBe true
                String(Files.readAllBytes(written), Charsets.UTF_8) shouldBe "hello \u00e4"
                root.leftovers().shouldBeEmpty()
            }
        }

        "creates missing parent directories" {
            withRoot { root ->
                val written = AtomicFileWriter.write(root.resolve("x/y/z.bin"), byteArrayOf(1, 2, 3))
                Files.readAllBytes(written).toList() shouldBe listOf<Byte>(1, 2, 3)
                root.resolve("x/y").leftovers().shouldBeEmpty()
            }
        }

        "replaces an existing file" {
            withRoot { root ->
                val target = root.resolve("out.txt")
                Files.writeString(target, "old content that is longer")
                AtomicFileWriter.writeString(target, "new")
                Files.readString(target) shouldBe "new"
                root.leftovers().shouldBeEmpty()
            }
        }

        "a target that is a directory fails, leaves the directory and no temporary file" {
            withRoot { root ->
                val target = root.resolve("dir")
                Files.createDirectory(target)
                Files.writeString(target.resolve("keep.txt"), "keep")
                shouldThrow<IOException> { AtomicFileWriter.writeString(target, "x") }
                Files.isDirectory(target) shouldBe true
                Files.readString(target.resolve("keep.txt")) shouldBe "keep"
                root.leftovers().shouldBeEmpty()
            }
        }

        "a parent that is a file fails and leaves that file untouched" {
            withRoot { root ->
                val blocker = root.resolve("blocker")
                Files.writeString(blocker, "keep")
                shouldThrow<IOException> { AtomicFileWriter.writeString(blocker.resolve("child.txt"), "x") }
                Files.readString(blocker) shouldBe "keep"
                root.leftovers().shouldBeEmpty()
            }
        }

        "a failure right before the move removes the temporary file and keeps the old target" {
            withRoot { root ->
                val target = root.resolve("out.txt")
                Files.writeString(target, "old")
                val hooks = AtomicFileWriter.Hooks(beforeMove = { throw IOException("boom") })
                shouldThrow<IOException> { AtomicFileWriter.writeString(target, "new", hooks = hooks) }
                Files.readString(target) shouldBe "old"
                root.leftovers().shouldBeEmpty()
            }
        }

        "a failure before the move does not create a missing target" {
            withRoot { root ->
                val target = root.resolve("out.txt")
                val hooks = AtomicFileWriter.Hooks(beforeMove = { throw IOException("boom") })
                shouldThrow<IOException> { AtomicFileWriter.writeString(target, "new", hooks = hooks) }
                Files.exists(target) shouldBe false
                root.leftovers().shouldBeEmpty()
            }
        }

        "the temporary file lives next to the target and is hidden" {
            withRoot { root ->
                val seen = mutableListOf<Path>()
                val hooks = AtomicFileWriter.Hooks(beforeMove = { seen.add(it) })
                AtomicFileWriter.writeString(root.resolve("out.txt"), "x", hooks = hooks)
                seen.size shouldBe 1
                seen[0].parent shouldBe root.toAbsolutePath().normalize()
                seen[0].fileName.toString() shouldStartWith ".kstep-"
                seen[0].fileName.toString().endsWith(".tmp") shouldBe true
            }
        }

        "falls back to a replacing move when atomic moves are unsupported" {
            withRoot { root ->
                val target = root.resolve("out.txt")
                Files.writeString(target, "old")
                val attempts = mutableListOf<StandardCopyOption>()
                val hooks =
                    AtomicFileWriter.Hooks(
                        move = { source, dest, options ->
                            attempts += options.map { it as StandardCopyOption }
                            if (StandardCopyOption.ATOMIC_MOVE in options) {
                                throw AtomicMoveNotSupportedException("s", "d", "no")
                            }
                            Files.move(source, dest, *options)
                        },
                    )
                AtomicFileWriter.writeString(target, "new", hooks = hooks)
                attempts shouldBe listOf(StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                Files.readString(target) shouldBe "new"
                root.leftovers().shouldBeEmpty()
            }
        }

        "replaceExisting = false creates a missing file" {
            withRoot { root ->
                val written = AtomicFileWriter.writeString(root.resolve("new.txt"), "fresh", replaceExisting = false)
                Files.readString(written) shouldBe "fresh"
                root.leftovers().shouldBeEmpty()
            }
        }

        "replaceExisting = false never overwrites an existing file" {
            withRoot { root ->
                val target = root.resolve("out.txt")
                Files.writeString(target, "mine")
                shouldThrow<FileAlreadyExistsException> {
                    AtomicFileWriter.writeString(target, "theirs", replaceExisting = false)
                }
                Files.readString(target) shouldBe "mine"
                root.leftovers().shouldBeEmpty()
            }
        }

        "replaceExisting = false never follows or replaces a symbolic link" {
            withRoot { root ->
                val real = root.resolve("real.txt")
                Files.writeString(real, "real")
                val link = root.resolve("link.txt")
                if (!tryLink(link, real)) return@withRoot
                shouldThrow<FileAlreadyExistsException> {
                    AtomicFileWriter.writeString(link, "x", replaceExisting = false)
                }
                Files.readString(real) shouldBe "real"
                Files.isSymbolicLink(link) shouldBe true
                root.leftovers().shouldBeEmpty()
            }
        }

        "a symbolic link at the target is followed: the file behind it is replaced, the link stays" {
            withRoot { root ->
                val real = root.resolve("real.txt")
                Files.writeString(real, "old")
                val link = root.resolve("link.txt")
                if (!tryLink(link, real.fileName)) return@withRoot
                AtomicFileWriter.writeString(link, "new")
                Files.isSymbolicLink(link) shouldBe true
                Files.readString(real) shouldBe "new"
                root.leftovers().shouldBeEmpty()
            }
        }

        "a dangling symbolic link at the target is followed and its target is created" {
            withRoot { root ->
                val real = root.resolve("later.txt")
                val link = root.resolve("link.txt")
                if (!tryLink(link, real.fileName)) return@withRoot
                AtomicFileWriter.writeString(link, "created")
                Files.isSymbolicLink(link) shouldBe true
                Files.readString(real) shouldBe "created"
            }
        }

        "the new file gets the default permissions, not the owner-only mode of a temp file" {
            withRoot { root ->
                if (!root.fileSystem.supportedFileAttributeViews().contains("posix")) return@withRoot
                val plain = Files.createFile(root.resolve("plain.txt"))
                val written = AtomicFileWriter.writeString(root.resolve("out.txt"), "x")
                Files.getPosixFilePermissions(written) shouldBe Files.getPosixFilePermissions(plain)
                Files.getPosixFilePermissions(written).contains(PosixFilePermission.OWNER_READ) shouldBe true
            }
        }

        "createParentDirectories = false fails for a missing directory and creates nothing" {
            withRoot { root ->
                val target = root.resolve("missing/out.txt")
                shouldThrow<IOException> {
                    AtomicFileWriter.writeString(target, "x", createParentDirectories = false)
                }
                Files.exists(root.resolve("missing")) shouldBe false
                root.leftovers().shouldBeEmpty()
            }
        }

        "createParentDirectories = false still writes into an existing directory" {
            withRoot { root ->
                val target = root.resolve("out.txt")
                val written = AtomicFileWriter.writeString(target, "ok", createParentDirectories = false)
                Files.readString(written) shouldBe "ok"
            }
        }
    })
