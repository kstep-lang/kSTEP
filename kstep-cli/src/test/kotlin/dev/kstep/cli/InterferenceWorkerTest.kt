package dev.kstep.cli

import dev.kstep.geometry.OcctAvailability
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files

/** The work of the interference worker (ADR-0216) without the native bridge: it must run on every platform. */
class InterferenceWorkerTest :
    StringSpec({
        "without OCCT the script is not run and the error names KSTEP-X-004 without paths" {
            val dir = Files.createTempDirectory("kstep-interference-worker")
            try {
                val marker = dir.resolve("ran")
                val script = dir.resolve("s.kstep.kts")
                Files.writeString(
                    script,
                    "java.io.File(\"${marker.toString().replace("\\", "/")}\").writeText(\"x\")\n",
                )
                val report = dir.resolve("report")
                val buffer = ByteArrayOutputStream()
                val code =
                    runInterferenceWork(
                        CliCommand.Interference(script.toString(), 0.0, false),
                        report,
                        PrintStream(buffer, true, "UTF-8"),
                        availability = {
                            OcctAvailability.Unavailable("cannot load /opt/secret/lib/x.so: C:\\secret\\y.dll missing")
                        },
                    )
                code shouldBe 1
                val line = buffer.toString("UTF-8")
                line shouldContain "\"code\":\"KSTEP-X-004\""
                line shouldContain "interference check is not available"
                line shouldNotContain "secret"
                Files.exists(marker) shouldBe false
                Files.exists(report) shouldBe false
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    })
