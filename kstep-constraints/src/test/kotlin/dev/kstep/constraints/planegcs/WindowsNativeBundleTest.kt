package dev.kstep.constraints.planegcs

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** [WindowsNativeBundle] with fake files (ADR-0245): runs on every operating system, nothing is loaded. */
class WindowsNativeBundleTest :
    StringSpec({
        val runtime = listOf("vcruntime140.dll", "vcruntime140_1.dll", "msvcp140.dll")
        val bridge = "bridge.dll"

        fun sha(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        fun line(
            name: String,
            content: String,
            needs: String = "-",
        ) = "library\t$name\t${content.length}\t${sha(content)}\tpkg\t$needs"

        // base <- math <- bridge; other is listed and present, but no part of the closure of bridge.
        val contents = mapOf("base.dll" to "base", "other.dll" to "other", "math.dll" to "math", bridge to "bridge")
        val manifest =
            listOf(WindowsNativeBundle.HEADER) + runtime.map { "runtime\t$it" } +
                listOf(
                    line("base.dll", "base"),
                    line("other.dll", "other"),
                    line("math.dll", "math", "base.dll"),
                    line(bridge, "bridge", "math.dll"),
                )

        class Bundle(
            val root: Path,
            val native: Path,
            val javaHome: Path,
        ) {
            fun write(lines: List<String>) {
                Files.writeString(
                    native.resolve(WindowsNativeBundle.MANIFEST_NAME),
                    lines.joinToString("") { "$it\n" },
                )
            }

            fun plan(
                dir: String = native.toString(),
                home: String? = javaHome.toString(),
            ) = WindowsNativeBundle.loadPlan(dir, bridge, home)

            fun rejected(
                why: String,
                dir: String = native.toString(),
                home: String? = javaHome.toString(),
            ) {
                shouldThrow<IOException> { plan(dir, home) }.message.orEmpty().also {
                    it shouldContain "kstep.native.bundle.dir is not usable: "
                    it shouldContain why
                }
            }
        }

        fun withBundle(body: Bundle.() -> Unit) {
            val root = Files.createTempDirectory("kstep-winbundle-test-").toRealPath()
            try {
                val native = Files.createDirectories(root.resolve("native"))
                val bin = Files.createDirectories(root.resolve("jdk/bin"))
                runtime.forEach { Files.writeString(bin.resolve(it), "runtime") }
                contents.forEach { (name, content) -> Files.writeString(native.resolve(name), content) }
                Bundle(root, native, root.resolve("jdk")).apply {
                    write(manifest)
                    body()
                }
            } finally {
                root.toFile().deleteRecursively()
            }
        }

        "the runtime comes first, then the closure of the bridge in the order of the manifest, the bridge last" {
            withBundle {
                plan() shouldBe
                    runtime.map { javaHome.resolve("bin").resolve(it) } +
                    listOf("base.dll", "math.dll", bridge).map { native.resolve(it) }
            }
        }

        "only the files of the closure are hashed" {
            withBundle {
                Files.writeString(native.resolve("other.dll"), "changed")
                plan().last() shouldBe native.resolve(bridge)
            }
        }

        "a missing library is named" {
            withBundle {
                Files.delete(native.resolve("base.dll"))
                rejected("missing library base.dll")
            }
        }

        "a changed library of the same size is altered" {
            withBundle {
                Files.writeString(native.resolve("math.dll"), "moth")
                rejected("altered library math.dll")
            }
        }

        "a library of another size is altered" {
            withBundle {
                Files.writeString(native.resolve(bridge), "bridge+")
                rejected("altered library $bridge")
            }
        }

        "an additional file is rejected" {
            withBundle {
                Files.writeString(native.resolve("evil.dll"), "x")
                rejected("evil.dll is not listed")
            }
        }

        "an additional directory is rejected" {
            withBundle {
                Files.createDirectory(native.resolve("sub"))
                rejected("sub is not listed")
            }
        }

        "a bridge that the manifest does not list is rejected" {
            withBundle {
                Files.delete(native.resolve(bridge))
                write(manifest.dropLast(1))
                rejected("$bridge is not listed")
            }
        }

        "a broken manifest is rejected" {
            val hash = sha("base")
            val broken =
                mapOf(
                    listOf("# something else") to "does not start with",
                    listOf(WindowsNativeBundle.HEADER, "library\t../base.dll\t4\t$hash\tpkg\t-") to "not a DLL name",
                    listOf(WindowsNativeBundle.HEADER, "library\tsub\\base.dll\t4\t$hash\tpkg\t-") to "not a DLL name",
                    listOf(WindowsNativeBundle.HEADER, line("base.dll", "base"), line("BASE.dll", "base")) to
                        "listed twice",
                    listOf(
                        WindowsNativeBundle.HEADER,
                        line("math.dll", "math", "base.dll"),
                        line("base.dll", "base"),
                    ) to
                        "not listed above",
                    listOf(WindowsNativeBundle.HEADER, "runtime\tkernel32.dll") to "not a Java runtime library",
                    listOf(WindowsNativeBundle.HEADER, line("base.dll", "base"), "runtime\tmsvcp140.dll") to
                        "unreadable",
                    listOf(WindowsNativeBundle.HEADER, "library\tbase.dll\t0\t$hash\tpkg\t-") to "not a file size",
                    listOf(WindowsNativeBundle.HEADER, "library\tbase.dll\t4\tabc\tpkg\t-") to "not a SHA-256",
                    listOf(WindowsNativeBundle.HEADER, "library\tbase.dll") to "unreadable",
                )
            withBundle {
                broken.forEach { (lines, why) ->
                    write(lines)
                    rejected(why)
                }
            }
        }

        "a manifest that is too large or not ASCII is rejected" {
            withBundle {
                write(manifest + List(700) { "x".repeat(100) })
                rejected("larger than")
                write(manifest + "ä")
                rejected("not ASCII")
            }
        }

        "a manifest with Windows line ends is read" {
            withBundle {
                Files.writeString(
                    native.resolve(WindowsNativeBundle.MANIFEST_NAME),
                    manifest.joinToString("") { "$it\r\n" },
                )
                plan().size shouldBe runtime.size + 3
            }
        }

        "network, device and relative paths are rejected before any file access" {
            withBundle {
                listOf("\\\\server\\share\\native", "//server/share/native", "\\\\?\\C:\\native", "/\\server\\x")
                    .forEach { rejected("network and device paths", dir = it) }
                rejected("not an absolute path", dir = "native")
                rejected("not a directory", dir = root.resolve("nowhere").toString())
            }
        }

        "a missing Java runtime library is an error, there is no search for it" {
            withBundle {
                Files.delete(javaHome.resolve("bin/msvcp140.dll"))
                rejected("Java runtime library msvcp140.dll missing in $javaHome\\bin")
                rejected("Java runtime library", home = null)
            }
        }

        // Registered only where links can be created without a privilege; a skipped case would trip the CI guard.
        if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
            "a symbolic link in place of a library is rejected" {
                withBundle {
                    val outside = Files.writeString(root.resolve("outside.dll"), "base")
                    Files.delete(native.resolve("base.dll"))
                    Files.createSymbolicLink(native.resolve("base.dll"), outside)
                    rejected("base.dll is not a regular file")
                }
            }
        }
    })
