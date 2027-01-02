package dev.kstep.constraints.planegcs

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/**
 * The app-bundle resolution of [PlaneGcsNativeLibrary] (ADR-0154), with fake libraries: only paths, permissions and owners are
 * checked, nothing is loaded. All properties are injected, no system property is changed. macOS temp directories live
 * behind a symlink (/var -> /private/var), so every expected path is compared as a real path.
 */
class PlaneGcsNativeLibraryBundleTest :
    StringSpec({
        val name = PlaneGcsNativeLibrary.libraryFileName(PlaneGcsNativeLibrary.PLATFORM_MACOS_AARCH64)
        val trusted: (Path) -> Boolean = { true }
        // The cases that need POSIX permissions are not registered on Windows: the bundle exists on macOS only, and
        // a skipped case would trip the CI guard of the native jobs (ADR-0244).
        val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

        fun posixOnly(
            title: String,
            body: () -> Unit,
        ) {
            if (posix) title { body() }
        }

        fun mode(
            path: Path,
            mode: String,
        ) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(mode))
        }

        fun withBundle(body: (root: Path, frameworks: Path) -> Unit) {
            val root = Files.createTempDirectory("kstep-bundle-test-").toRealPath()
            try {
                val frameworks = Files.createDirectories(root.resolve("kSTEP.app/Contents/Frameworks"))
                mode(frameworks, "rwxr-xr-x")
                mode(Files.writeString(frameworks.resolve(name), "bridge"), "rw-r--r--")
                body(root, frameworks)
            } finally {
                root.toFile().deleteRecursively()
            }
        }

        fun properties(
            bundle: String,
            override: String? = null,
            os: String = "Mac OS X",
            arch: String = "aarch64",
        ): (String) -> String? =
            {
                when (it) {
                    PlaneGcsNativeLibrary.OVERRIDE_PROPERTY -> override
                    PlaneGcsNativeLibrary.BUNDLE_DIR_PROPERTY -> bundle
                    "os.name" -> os
                    "os.arch" -> arch
                    else -> null
                }
            }

        fun resolve(
            bundle: String,
            owner: (Path) -> Boolean = trusted,
        ): Path = PlaneGcsNativeLibrary.resolveLibraryPath(properties(bundle), owner)

        fun rejected(
            bundle: String,
            why: String,
            owner: (Path) -> Boolean = trusted,
        ) {
            shouldThrow<IOException> { resolve(bundle, owner) }.message.orEmpty() shouldContain why
        }

        posixOnly("the bundle beats the classpath resource, also through a relative segment as in the launcher") {
            withBundle { root, frameworks ->
                Files.createDirectories(root.resolve("kSTEP.app/Contents/app"))
                resolve("$root/kSTEP.app/Contents/app/../Frameworks") shouldBe frameworks.resolve(name)
            }
        }

        posixOnly("the override beats the bundle") {
            withBundle { root, frameworks ->
                val other = Files.writeString(root.resolve("other.dylib"), "x")
                PlaneGcsNativeLibrary
                    .resolveLibraryPath(properties(frameworks.toString(), override = other.toString()), trusted)
                    .shouldBe(other)
            }
        }

        "a relative bundle directory is rejected" {
            rejected("kSTEP.app/Contents/Frameworks", "not an absolute path")
        }

        posixOnly("a directory that is not Contents/Frameworks of an app is rejected") {
            withBundle { root, _ ->
                for (bad in listOf("plain/Contents/Frameworks", "x.app/Contents/Other", "x.app/Frameworks")) {
                    val dir = Files.createDirectories(root.resolve(bad))
                    Files.writeString(dir.resolve(name), "bridge")
                    rejected(dir.toString(), "Contents/Frameworks")
                }
            }
        }

        posixOnly("a missing bridge is rejected, without a fallback to the classpath resource") {
            withBundle { _, frameworks ->
                Files.delete(frameworks.resolve(name))
                rejected(frameworks.toString(), "no regular file")
            }
        }

        posixOnly("a bridge that is a symlink leaving the directory is rejected") {
            withBundle { root, frameworks ->
                val outside = Files.writeString(root.resolve("outside.dylib"), "x")
                Files.delete(frameworks.resolve(name))
                Files.createSymbolicLink(frameworks.resolve(name), outside)
                rejected(frameworks.toString(), "no regular file")
            }
        }

        posixOnly("a symlinked neighbour library is rejected") {
            withBundle { root, frameworks ->
                val outside = Files.writeString(root.resolve("outside.dylib"), "x")
                Files.createSymbolicLink(frameworks.resolve("libdep.dylib"), outside)
                rejected(frameworks.toString(), "symbolic link")
            }
        }

        posixOnly("a group-writable directory is rejected") {
            withBundle { _, frameworks ->
                mode(frameworks, "rwxrwxr-x")
                rejected(frameworks.toString(), "writable by group or others")
            }
        }

        posixOnly("a neighbour library writable by others is rejected") {
            withBundle { _, frameworks ->
                mode(Files.writeString(frameworks.resolve("libdep.dylib"), "x"), "rw-r--rw-")
                rejected(frameworks.toString(), "writable by group or others")
            }
        }

        posixOnly("a foreign owner is rejected, the current user is accepted by default") {
            withBundle { _, frameworks ->
                rejected(frameworks.toString(), "not owned", owner = { false })
                PlaneGcsNativeLibrary.resolveLibraryPath(properties(frameworks.toString())) shouldBe
                    frameworks.resolve(name)
            }
        }

        posixOnly("another platform than macos-aarch64 is rejected") {
            withBundle { _, frameworks ->
                for ((os, arch) in listOf("Linux" to "amd64", "Mac OS X" to "x86_64")) {
                    shouldThrow<IOException> {
                        PlaneGcsNativeLibrary.resolveLibraryPath(
                            properties(frameworks.toString(), os = os, arch = arch),
                            trusted,
                        )
                    }.message.orEmpty() shouldContain "bundle only on macos-aarch64 and windows-x86-64"
                }
            }
        }

        "on Windows the override beats the bundle directory" {
            val root = Files.createTempDirectory("kstep-bundle-test-").toRealPath()
            try {
                val other = Files.writeString(root.resolve("other.dll"), "x")
                PlaneGcsNativeLibrary.resolveLoadPlan(
                    properties(root.toString(), override = other.toString(), os = "Windows 11", arch = "amd64"),
                    trusted,
                ) shouldBe listOf(other)
            } finally {
                root.toFile().deleteRecursively()
            }
        }

        "on Windows a bundle directory without a manifest is an error, without a fallback" {
            val root = Files.createTempDirectory("kstep-bundle-test-").toRealPath()
            try {
                shouldThrow<IOException> {
                    PlaneGcsNativeLibrary.resolveLoadPlan(
                        properties(root.toString(), os = "Windows 11", arch = "amd64"),
                        trusted,
                    )
                }.message.orEmpty() shouldContain "missing kstep-natives.tsv"
            } finally {
                root.toFile().deleteRecursively()
            }
        }
    })
