package dev.kstep.cli

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

class StandardsFilesTest :
    FunSpec({
        fun tmp(): Path = Files.createTempDirectory("kstep-standards-files").toRealPath()

        fun names(folder: Path): List<String> =
            Files.list(folder).use { s -> s.map { it.fileName.toString() }.sorted().toList() }

        fun posix(path: Path): Boolean = "posix" in path.fileSystem.supportedFileAttributeViews()

        fun link(
            link: Path,
            to: Path,
        ): Boolean =
            try {
                Files.createSymbolicLink(link, to)
                true
            } catch (_: Exception) {
                false
            }

        fun refused(block: () -> Unit): StandardsFileException = shouldThrow<StandardsFileException> { block() }

        test("a new file is never written over anything, and no temp file stays") {
            val d = tmp()
            val target = d.resolve("v.kstep-values.json")
            StandardsFiles.createNew(target, "one".toByteArray())
            refused { StandardsFiles.createNew(target, "two".toByteArray()) }.code shouldBe "KSTEP-N-020"
            Files.readString(target) shouldBe "one"
            val folder = Files.createDirectory(d.resolve("folder.kstep-values.json"))
            refused { StandardsFiles.createNew(folder, "x".toByteArray()) }.code shouldBe "KSTEP-N-020"
            val missing = d.resolve("no").resolve("x")
            val error = refused { StandardsFiles.createNew(missing, "x".toByteArray()) }
            error.message!! shouldNotContain d.fileName.toString()
            Files.exists(d.resolve("no")) shouldBe false
            names(d) shouldBe listOf("folder.kstep-values.json", "v.kstep-values.json")
        }

        test("a new file is readable by the owner only and replace keeps the permissions") {
            val d = tmp()
            if (posix(d)) {
                val target = d.resolve("v")
                StandardsFiles.createNew(target, "one".toByteArray())
                PosixFilePermissions.toString(Files.getPosixFilePermissions(target)) shouldBe "rw-------"
                StandardsFiles.replace(target, "two".toByteArray(), "one")
                PosixFilePermissions.toString(Files.getPosixFilePermissions(target)) shouldBe "rw-------"
                val open = PosixFilePermissions.fromString("rw-rw-r--")
                Files.setPosixFilePermissions(target, open)
                StandardsFiles.replace(target, "three".toByteArray(), "two")
                Files.getPosixFilePermissions(target) shouldBe open
                Files.getPosixFilePermissions(target).contains(PosixFilePermission.OTHERS_WRITE) shouldBe false
            }
        }

        test("a change between reading and writing is seen, and nothing is written") {
            val d = tmp()
            val target = Files.writeString(d.resolve("v"), "read")
            refused {
                StandardsFiles.replace(target, "mine".toByteArray(), "read") { Files.writeString(target, "other") }
            }.code shouldBe "KSTEP-N-020"
            Files.readString(target) shouldBe "other"
            refused {
                StandardsFiles.replace(target, "mine".toByteArray(), "other") { Files.delete(target) }
            }.code shouldBe "KSTEP-N-020"
            Files.exists(target) shouldBe false
            names(d) shouldBe emptyList()
        }

        test("a link is neither read nor written through") {
            val d = tmp()
            val victim = Files.writeString(d.resolve("victim"), "keep")
            val link = d.resolve("l.kstep-values.json")
            if (link(link, victim)) {
                refused { StandardsFiles.readText(link, "values file", 100) }.code shouldBe "KSTEP-N-002"
                refused { StandardsFiles.createNew(link, "x".toByteArray()) }.code shouldBe "KSTEP-N-020"
                refused { StandardsFiles.replace(link, "x".toByteArray(), "keep") }.code shouldBe "KSTEP-N-020"
                Files.readString(victim) shouldBe "keep"
                Files.isSymbolicLink(link) shouldBe true
            }
        }

        test("the codes of reading") {
            val d = tmp()
            val file = Files.writeString(d.resolve("f"), "12345")
            refused { StandardsFiles.readText(d.resolve("no"), "x", 10) }.code shouldBe "KSTEP-N-002"
            refused { StandardsFiles.readText(d, "x", 10) }.code shouldBe "KSTEP-N-002"
            refused { StandardsFiles.readText(file, "x", 4) }.code shouldBe "KSTEP-N-003"
            StandardsFiles.readText(file, "x", 5) shouldBe "12345"
            Files.write(file, byteArrayOf(0xE4.toByte()))
            refused { StandardsFiles.readText(file, "x", 10) }.code shouldBe "KSTEP-N-004"
            refused { StandardsFiles.path("a\u0000b", "x") }.code shouldBe "KSTEP-N-001"
        }

        test("the folder of the skeleton and a Git work tree are a project, the working folder is not") {
            val d = tmp()
            val skeleton = Files.createDirectories(d.resolve("project"))
            val sub = Files.createDirectories(skeleton.resolve("sub"))
            val outside = Files.createDirectories(d.resolve("outside"))
            StandardsFiles.liesInProject(skeleton.resolve("v"), skeleton) shouldBe true
            StandardsFiles.liesInProject(sub.resolve("v"), skeleton) shouldBe true
            StandardsFiles.liesInProject(outside.resolve("v"), skeleton) shouldBe false
            val repo = Files.createDirectories(d.resolve("repo").resolve("deep"))
            Files.createDirectory(d.resolve("repo").resolve(".git"))
            StandardsFiles.liesInProject(repo.resolve("v"), skeleton) shouldBe true
            val tree = Files.createDirectories(d.resolve("worktree"))
            Files.writeString(tree.resolve(".git"), "gitdir: x")
            StandardsFiles.liesInProject(tree.resolve("v"), skeleton) shouldBe true
            val linked = d.resolve("linked")
            if (link(linked, skeleton)) StandardsFiles.liesInProject(linked.resolve("v"), skeleton) shouldBe true
        }
    })
