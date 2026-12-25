package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/** Exit codes of the real process: 0 help, 2 usage error on stderr, 1 stays for run-time errors (ADR-0189 D1). */
class CliUsageExitIntegrationTest :
    StringSpec({
        val runner = CliProcessRunner(Files.createTempDirectory("kstep-usage-exit").toFile())

        "a usage error exits 2 with two lines on stderr and nothing on stdout".config(timeout = 60.seconds) {
            val r = runner.run("export", "--bogus", timeoutSeconds = 30)
            r.exitCode shouldBe 2
            r.stdout shouldBe ""
            r.stderr shouldBe "kstep export: unknown option '--bogus'\nTry 'kstep export --help'.\n"
        }

        "export --help prints the help block, exit 0, empty stderr".config(timeout = 60.seconds) {
            val r = runner.run("export", "--help", timeoutSeconds = 30)
            r.exitCode shouldBe 0
            r.stderr shouldBe ""
            r.stdout shouldStartWith "  kstep export "
        }

        "help prints the full usage, exit 0".config(timeout = 60.seconds) {
            val r = runner.run("help", timeoutSeconds = 30)
            r.exitCode shouldBe 0
            r.stdout shouldStartWith "kSTEP CLI"
            r.stdout shouldContain "kstep drawing"
            r.stdout shouldContain "kstep desktop"
        }

        "an unknown command exits 2".config(timeout = 60.seconds) {
            val r = runner.run("nosuchcmd", timeoutSeconds = 30)
            r.exitCode shouldBe 2
            r.stderr shouldBe "kstep: unknown command 'nosuchcmd'\nTry 'kstep --help'.\n"
        }

        "a hostile argument is echoed shortened and printable".config(timeout = 60.seconds) {
            val r = runner.run("x".repeat(500), timeoutSeconds = 30)
            r.exitCode shouldBe 2
            (r.stderr.length < 200) shouldBe true
        }
    })
