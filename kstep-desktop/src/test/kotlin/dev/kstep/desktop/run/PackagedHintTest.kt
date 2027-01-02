package dev.kstep.desktop.run

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/** The note of the packaged JVM-only app (ADR-0082). */
class PackagedHintTest :
    StringSpec({
        "the packaged hint names the JVM-only build and does not start with a Gradle command" {
            val lines = PackagedHint.lines(bundleConfigured = false, packageKind = null)
            lines.first() shouldContain "ADR-0082"
            lines.first() shouldNotContain "gradlew"
            lines.first() shouldNotContain "-Pkstep"
        }

        "only a packaged location counts as packaged" {
            val packaged = WorkerLocation("/j", "/c", WorkerLocation.Source.PACKAGED)
            val dev = WorkerLocation("/j", "/c", WorkerLocation.Source.GRADLE)
            PackagedHint.active(WorkerLocationResult.Found(packaged)) shouldBe true
            PackagedHint.active(WorkerLocationResult.Found(dev)) shouldBe false
            PackagedHint.active(WorkerLocationResult.Broken("KSTEP-D-038", "x")) shouldBe false
        }

        "with bundled natives the hint names the cause and the way out" {
            val lines =
                PackagedHint.lines(
                    bundleConfigured = true,
                    cause = "the signature is broken",
                    packageKind = null,
                )
            lines.first() shouldBe "The bundled geometry libraries could not be loaded: the signature is broken."
            lines[1] shouldContain "-Dkstep.occt.bridge.library"
            lines.joinToString() shouldNotContain "JVM-only"
        }

        "the Debian package names the cause and the reinstall command of the local file" {
            val lines =
                PackagedHint.lines(
                    bundleConfigured = false,
                    cause = "libTKernel is missing",
                    packageKind = "deb",
                )
            lines shouldBe
                listOf(
                    "The geometry libraries of this package could not be loaded: libTKernel is missing.",
                    "Reinstall the package with its dependencies: " +
                        "sudo apt install --reinstall ./kstep-desktop_<version>_amd64.deb",
                )
        }

        "the Debian package hint without a cause says so" {
            val lines = PackagedHint.lines(bundleConfigured = false, cause = null, packageKind = "deb")
            lines.first() shouldContain "unknown cause"
        }

        "the Debian package wins over a bundle directory and never names a dmg or a repository package" {
            val text = PackagedHint.lines(bundleConfigured = true, packageKind = "deb").joinToString("\n")
            text shouldContain "of this package"
            text shouldNotContain "dmg"
            text shouldNotContain "apt install --reinstall kstep-desktop"
        }
    })
