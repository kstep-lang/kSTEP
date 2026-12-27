package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/** `kstep interference` (ADR-0216) in real processes with a native bridge that cannot be loaded. */
class CliInterferenceIntegrationTest :
    StringSpec({
        val workDir = Files.createTempDirectory("kstep-interference-cli").toFile().canonicalFile
        val runner = CliProcessRunner(workDir)
        File(workDir, "a.kstep.kts").writeText("println(\"from the script\")\n")
        val noBridge = listOf("-Dkstep.occt.bridge.library=/nonexistent/libkstep-none")

        afterSpec { workDir.deleteRecursively() }

        "without the bridge: exit 1, nothing on stdout, KSTEP-X-004".config(timeout = 180.seconds) {
            val result = runner.run("interference", "a.kstep.kts", jvmArgs = noBridge)
            result.exitCode shouldBe 1
            result.stdout shouldBe ""
            result.stderr shouldContain "kstep interference: KSTEP-X-004"
            result.stderr shouldContain "not available"
            result.stderr shouldNotContain workDir.name
            result.stderr shouldNotContain "libkstep-none"
        }

        "a missing script and a usage error".config(timeout = 180.seconds) {
            val missing = runner.run("interference", "absent.kstep.kts", jvmArgs = noBridge)
            missing.exitCode shouldBe 1
            missing.stdout shouldBe ""
            missing.stderr shouldContain "not a readable script file"
            val usage = runner.run("interference", "a.kstep.kts", "--clearance", "NaN")
            usage.exitCode shouldBe 2
            usage.stdout shouldBe ""
        }
    })
