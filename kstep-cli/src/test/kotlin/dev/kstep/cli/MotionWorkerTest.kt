package dev.kstep.cli

import dev.kstep.geometry.OcctAvailability
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.StandardValueFiles
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

private const val MOTION_SKELETON =
    """{"schema":"rule-skeleton/0","id":"demo-klipper","edition":"2026-03","title":"invented","coverage":""" +
        """"invented","validFrom":"2026-03-01","jurisdictions":["DE"],"sectors":["machinery"],"tables":[""" +
        """{"id":"demo-screws","keys":["size"],"columns":[{"id":"p","unit":"mm"}],"rows":[["a"]]}]}"""

private const val MOTION_VALUES =
    """{"schema":"rule-values/0","skeleton":{"id":"demo-klipper","edition":"2026-03"},""" +
        """"source":{"document":"invented","licensee":"invented"},"tables":[{"id":"demo-screws",""" +
        """"keys":["size"],"columns":[{"id":"p","unit":"mm"}],"cells":[{"row":["a"],"column":"p",""" +
        """"status":"verified","value":4.375,"origin":{"place":"x","by":"one","on":"2026-03-02",""" +
        """"method":"typed"},"verification":{"by":"two","on":"2026-03-03","method":"double-entry"}}]}]}"""

/** A model whose script read a licensed value, which it must not show (ADR-0205). */
private fun withheldModel(dir: Path): KStepModel {
    Files.writeString(dir.resolve("demo.kstep-skeleton.json"), MOTION_SKELETON)
    val values = Files.writeString(dir.resolve("demo.values.json"), MOTION_VALUES)
    val source =
        "stepFile(fileName = \"v.step\", timestamp = \"2026-01-01T00:00:00\") {\n" +
            "standards(\"DE\", \"machinery\") {\n" +
            "use(\"demo-klipper\", \"2026-03\", \"demo.kstep-skeleton.json\")\n}\n" +
            "val p = standard(\"demo-klipper\", \"demo-screws\", \"size\" to \"a\", " +
            "column = \"p\", unit = \"mm\").value\n" +
            "check(p > 4.0)\n}\n"
    val outcome =
        KStepScriptHost
            .evalRecording(
                source,
                "v.kstep.kts",
                dir.toFile(),
                standardValues = StandardValueFiles.load(listOf(values)),
            ).outcome
    return outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model
}

/** The work of the motion worker (ADR-0219) without the native bridge. */
class MotionWorkerTest :
    StringSpec({
        "a model with withheld values is not checked".config(timeout = 180.seconds) {
            val dir = Files.createTempDirectory("kstep-motion-withheld").toRealPath()
            try {
                val model = withheldModel(dir)
                shouldThrow<AssemblyCheckFailure> { checkMotionModel(model, null) { true } }.problem shouldContain
                    "withheld values"
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "the joint list takes exactly a script and --list-joints" {
            MotionWorker.parseJointList(listOf("s.kts", "--list-joints")) shouldBe "s.kts"
            for (bad in listOf(
                emptyList(),
                listOf("s.kts"),
                listOf("--list-joints", "s.kts"),
                listOf("-x", "--list-joints"),
                listOf(" ", "--list-joints"),
                listOf("s.kts", "--list-joints", "--joint"),
            )) {
                MotionWorker.parseJointList(bad) shouldBe null
            }
        }

        "a model with withheld values gives no joint list".config(timeout = 180.seconds) {
            val dir = Files.createTempDirectory("kstep-motion-withheld-list").toRealPath()
            try {
                val model = withheldModel(dir)
                shouldThrow<AssemblyCheckFailure> { jointList(model) }.problem shouldContain "withheld values"
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "without OCCT the joint list does not run the script" {
            val dir = Files.createTempDirectory("kstep-motion-list")
            try {
                val marker = dir.resolve("ran")
                val script = dir.resolve("s.kstep.kts")
                Files.writeString(
                    script,
                    "java.io.File(\"${marker.toString().replace("\\", "/")}\").writeText(\"x\")\n",
                )
                val buffer = ByteArrayOutputStream()
                val code =
                    runJointList(
                        script.toString(),
                        PrintStream(buffer, true, "UTF-8"),
                        availability = { OcctAvailability.Unavailable("none") },
                    )
                code shouldBe 1
                buffer.toString("UTF-8") shouldContain "\"command\":\"motion-joints\""
                buffer.toString("UTF-8") shouldContain "KSTEP-X-004"
                Files.exists(marker) shouldBe false
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "without OCCT the script is not run and the error names KSTEP-X-004 without paths" {
            val dir = Files.createTempDirectory("kstep-motion-worker")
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
                    runMotionWork(
                        CliCommand.Motion(script.toString(), null, false),
                        report,
                        PrintStream(buffer, true, "UTF-8"),
                        availability = { OcctAvailability.Unavailable("cannot load /opt/secret/lib/x.so") },
                    )
                code shouldBe 1
                val line = buffer.toString("UTF-8")
                line shouldContain "\"code\":\"KSTEP-X-004\""
                line shouldContain "motion check is not available"
                line shouldNotContain "secret"
                Files.exists(marker) shouldBe false
                Files.exists(report) shouldBe false
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    })
