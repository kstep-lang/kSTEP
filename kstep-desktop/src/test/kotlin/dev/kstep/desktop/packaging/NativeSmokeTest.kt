package dev.kstep.desktop.packaging

import dev.kstep.desktop.run.WorkerSandbox
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Path

/** The pure parts of the package smoke check (ADR-0154, ADR-0243). */
class NativeSmokeTest :
    StringSpec({
        "one argument is the work directory" {
            parseSmokeArgs(arrayOf("work")) shouldBe SmokeOptions(Path.of("work"), null, false)
        }
        "a second argument is the script, with or without the sandbox requirement" {
            parseSmokeArgs(arrayOf("work", "a.kstep.kts")) shouldBe
                SmokeOptions(Path.of("work"), Path.of("a.kstep.kts"), false)
            parseSmokeArgs(arrayOf("work", "a.kstep.kts", "--require-sandbox")) shouldBe
                SmokeOptions(Path.of("work"), Path.of("a.kstep.kts"), true)
        }
        "the font option stands alone or beside the sandbox requirement and does not imply it" {
            parseSmokeArgs(arrayOf("work", "--awt-fonts-first")) shouldBe
                SmokeOptions(Path.of("work"), null, requireSandbox = false, awtFontsFirst = true)
            parseSmokeArgs(arrayOf("work", "a.kstep.kts", "--awt-fonts-first")) shouldBe
                SmokeOptions(Path.of("work"), Path.of("a.kstep.kts"), requireSandbox = false, awtFontsFirst = true)
            parseSmokeArgs(arrayOf("work", "a.kstep.kts", "--require-sandbox", "--awt-fonts-first")) shouldBe
                SmokeOptions(Path.of("work"), Path.of("a.kstep.kts"), requireSandbox = true, awtFontsFirst = true)
        }
        "no argument, too many, an unknown option or the requirement without a script are refused" {
            listOf(
                emptyArray(),
                arrayOf("work", "a.kstep.kts", "third"),
                arrayOf("work", "--other"),
                arrayOf("work", "--require-sandbox"),
            ).forEach { args -> shouldThrow<IllegalArgumentException> { parseSmokeArgs(args) } }
        }

        "the Debian package must load the bridges from its own directory through the override property" {
            val own = "override property (kstep.occt.bridge.library=/usr/lib/kstep-desktop/lib/native/x.so)"
            sourceAccepted(own, "deb") shouldBe true
            sourceAccepted("override property (kstep.occt.bridge.library=/tmp/x.so)", "deb") shouldBe false
            sourceAccepted("app bundle (/a)", "deb") shouldBe false
        }
        "every other package must load the bridges from the app bundle" {
            sourceAccepted("app bundle (/a/Frameworks/x.dylib)", null) shouldBe true
            sourceAccepted("override property (kstep.occt.bridge.library=/usr/lib/kstep-desktop/x.so)", null) shouldBe
                false
            sourceAccepted("system library", null) shouldBe false
        }

        "the sandbox is used when there is one and its absence fails only when required" {
            val bwrap = WorkerSandbox.Bubblewrap(Path.of("/usr/bin/bwrap"), Path.of("/s"), Path.of("/s"), false)
            decideSandbox(bwrap, false) shouldBe SandboxDecision.Use(bwrap)
            decideSandbox(bwrap, true) shouldBe SandboxDecision.Use(bwrap)
            val none = WorkerSandbox.Unavailable("no bwrap")
            decideSandbox(none, false) shouldBe SandboxDecision.Without("no bwrap")
            decideSandbox(none, true) shouldBe SandboxDecision.Fail("no bwrap")
        }
    })
