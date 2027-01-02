package dev.kstep.desktop.fs

import dev.kstep.core.io.OwnerOnlyAcl
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.UserPrincipal
import java.util.concurrent.TimeUnit

/** Helpers of the Windows ACL tests. Every missing precondition fails the test; nothing passes silently. */
internal object AclTestSupport {
    fun view(path: Path): AclFileAttributeView =
        Files.getFileAttributeView(path, AclFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)

    fun entries(path: Path): Int = view(path).acl.size

    fun names(dir: Path): List<String> = Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList().sorted() }

    /**
     * A fresh folder under the user profile (not `%TEMP%`) whose new files inherit several entries (SYSTEM,
     * Administrators, the user). The caller deletes it.
     */
    fun inheritedBase(): Path {
        val base = Files.createTempDirectory(Path.of(System.getProperty("user.home")), "kstep-acl-test-").toRealPath()
        val probe = Files.createFile(base.resolve("probe"))
        val count = entries(probe)
        Files.delete(probe)
        if (count <= 1) {
            Files.delete(base)
            error("a new file under the user profile has only $count ACL entries; these tests need inherited ones")
        }
        return base
    }

    /** A principal that is not [owner], taken from the ACL of an ordinary file (independent of the locale). */
    fun foreignPrincipal(owner: UserPrincipal): UserPrincipal {
        val base = inheritedBase()
        try {
            val file = Files.createFile(base.resolve("default"))
            return view(file).acl.map { it.principal() }.firstOrNull { it != owner }
                ?: error("no principal other than the owner in a default ACL")
        } finally {
            base.toFile().deleteRecursively()
        }
    }

    fun addForeignEntry(
        path: Path,
        owner: UserPrincipal,
    ) {
        val view = view(path)
        view.acl = view.acl + OwnerOnlyAcl.fileEntry(foreignPrincipal(owner))
    }

    /** A directory junction; needs no administrator rights. */
    fun junction(
        link: Path,
        target: Path,
    ) {
        val process =
            ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
        check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) { "mklink /J failed" }
    }
}
