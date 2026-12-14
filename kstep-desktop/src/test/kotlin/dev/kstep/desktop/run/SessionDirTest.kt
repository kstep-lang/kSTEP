package dev.kstep.desktop.run

import dev.kstep.desktop.TestPlatform
import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.fs.AclTestSupport
import dev.kstep.desktop.fs.OwnerOnlyAcl
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

private fun withBase(
    base: Path,
    block: (Path) -> Unit,
) {
    try {
        block(base)
    } finally {
        base.toFile().deleteRecursively()
    }
}

class SessionDirTest :
    StringSpec({
        "the session folder is rwx------ (POSIX, skipped without POSIX permissions)"
            .config(enabled = TestPlatform.posixPermissions) {
                withBase(TestSupport.newDir()) { base ->
                    val dir = LiveRunController.createSessionDir(base)
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)) shouldBe "rwx------"
                }
            }

        "the session folder and what is created inside are owner-only (ACL, skipped except on Windows)"
            .config(enabled = TestPlatform.ownerOnlyAcl) {
                withBase(AclTestSupport.inheritedBase()) { base ->
                    val dir = LiveRunController.createSessionDir(base)
                    val owner = OwnerOnlyAcl.ownerOf(dir)
                    OwnerOnlyAcl.isOwnerOnly(dir, owner) shouldBe true
                    AclTestSupport.entries(dir) shouldBe 1
                    val inner = Files.createDirectory(dir.resolve("ai"))
                    val file = Files.writeString(inner.resolve("candidate.kstep.kts"), "x")
                    OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe true
                    AclTestSupport.entries(file) shouldBe 1
                    AclTestSupport.names(base) shouldBe listOf(dir.fileName.toString())
                }
            }

        "no folder is left when the ACL is not applied (ACL, skipped except on Windows)"
            .config(enabled = TestPlatform.ownerOnlyAcl) {
                withBase(TestSupport.newDir()) { base ->
                    shouldThrow<IOException> { LiveRunController.createSessionDir(base) { _, _ -> false } }
                    AclTestSupport.names(base) shouldBe emptyList()
                }
            }

        "a junction in place of a child or of the session folder is detected (ACL, skipped except on Windows)"
            .config(enabled = TestPlatform.ownerOnlyAcl) {
                withBase(TestSupport.newDir()) { base ->
                    val elsewhere = Files.createDirectory(base.resolve("elsewhere"))
                    val session = LiveRunController.createSessionDir(base)
                    val guard = SessionDirGuard(session)
                    val child = session.resolve("ai")
                    Files.createDirectory(child)
                    guard.intact(child) shouldBe true
                    Files.delete(child)
                    AclTestSupport.junction(child, elsewhere)
                    try {
                        guard.intact(child) shouldBe false
                    } finally {
                        Files.delete(child)
                    }
                    Files.delete(session)
                    AclTestSupport.junction(session, elsewhere)
                    try {
                        guard.intact() shouldBe false
                        SessionDirGuard(session).intact() shouldBe false
                    } finally {
                        Files.delete(session)
                    }
                }
            }
    })
