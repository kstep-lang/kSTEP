package dev.kstep.constraints.planegcs

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

private val isWindows = System.getProperty("os.name").startsWith("Windows")

private fun isEmpty(dir: Path): Boolean = Files.list(dir).use { it.findAny().isEmpty }

class NativeExtractionDirTest :
    StringSpec({
        "the folder is private where the file system has POSIX permissions, else owner-only or refused" {
            val base = Files.createTempDirectory("native-dir-test").toRealPath()
            try {
                val dir = NativeExtractionDir.create("n-", base)
                val file = dir.resolve("lib")
                Files.copy("x".byteInputStream(), file)
                NativeExtractionDir.requireProtected(file)
                if (!isWindows) {
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)) shouldBe "rwx------"
                } else {
                    listOf(dir, file).forEach { path ->
                        val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
                        view.acl.single().principal() shouldBe Files.getOwner(path)
                    }
                }
            } finally {
                base.toFile().deleteRecursively()
            }
        }

        if (System.getProperty("os.name").startsWith("Mac")) {
            "without any permission model nothing is created" {
                val base = Files.createTempDirectory("native-dir-test").toRealPath()
                try {
                    runCatching { NativeExtractionDir.create("n-", base, posix = false) }
                        .exceptionOrNull()!!::class shouldBe IOException::class
                    isEmpty(base) shouldBe true
                } finally {
                    base.toFile().deleteRecursively()
                }
            }
        }

        if (isWindows) {
            "Windows: a failing check leaves nothing" {
                val base = Files.createTempDirectory("native-dir-test").toRealPath()
                try {
                    runCatching { NativeExtractionDir.create("n-", base) { _, _ -> false } }.isFailure shouldBe true
                    isEmpty(base) shouldBe true
                } finally {
                    base.toFile().deleteRecursively()
                }
            }
        }
    })
