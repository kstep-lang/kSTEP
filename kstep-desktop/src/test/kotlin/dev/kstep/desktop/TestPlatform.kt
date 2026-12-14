package dev.kstep.desktop

import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files

/** What the machine running the tests can do; used to skip a test visibly (never to pass it silently). */
internal object TestPlatform {
    val isWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /** A probe, not a guess from the OS: Windows with Developer Mode or an elevated process can create links. */
    val symlinksSupported: Boolean by lazy {
        val dir = Files.createTempDirectory("kstep-symlink-probe")
        val link = dir.resolve("link")
        try {
            Files.createSymbolicLink(link, dir)
            true
        } catch (_: IOException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            Files.deleteIfExists(link)
            Files.deleteIfExists(dir)
        }
    }

    val posixPermissions: Boolean = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    /** Windows: the owner-only ACL cases run here. Not probed on purpose: a Windows without ACLs must fail them. */
    val ownerOnlyAcl: Boolean = isWindows && !posixPermissions
}
