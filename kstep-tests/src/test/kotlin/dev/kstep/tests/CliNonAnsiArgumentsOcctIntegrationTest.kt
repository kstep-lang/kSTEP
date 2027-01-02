package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

// Names as \u escapes. None of them fits windows-1252: on Windows they reach the CLI only through the real command
// line, and reach the worker JVM only through the ASCII transport (ADR-0244).
private const val SCRIPT = "\u90E8\u54C1.kstep.kts"
private const val STEP = "\u51FA\u529B.step"
private const val DRAWING = "\u56F3\u9762.svg"

/** End-to-end proof that the CLI and its workers use exactly the file names the user typed. */
class CliNonAnsiArgumentsOcctIntegrationTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 360.seconds

        fun json(result: CliInvocationResult): JsonObject =
            withClue(result.stdout + result.stderr) { Json.parseToJsonElement(result.stdout.trim()).jsonObject }

        fun JsonObject.text(key: String): String? = get(key)?.jsonPrimitive?.content

        fun inFreshFolder(block: (File, CliProcessRunner) -> Unit) {
            val dir = Files.createTempDirectory("kstep-non-ansi").toFile()
            try {
                block(dir, CliProcessRunner(dir))
            } finally {
                dir.deleteRecursively()
            }
        }

        fun copyBox(
            dir: File,
            name: String,
        ) {
            val stream =
                requireNotNull(
                    CliNonAnsiArgumentsOcctIntegrationTest::class.java
                        .getResourceAsStream("/export-golden-box.step"),
                )
            stream.use { input -> File(dir, name).outputStream().use { input.copyTo(it) } }
        }

        "export, import and drawing keep names outside the ANSI code page"
            .config(enabled = available, timeout = timeout) {
                inFreshFolder { dir, runner ->
                    val script =
                        requireNotNull(
                            CliNonAnsiArgumentsOcctIntegrationTest::class.java
                                .getResourceAsStream("/export-box-20x30x40.kstep.kts"),
                        )
                    script.use { input -> File(dir, SCRIPT).outputStream().use { input.copyTo(it) } }

                    val export = runner.run("export", SCRIPT, "--out", STEP, timeoutSeconds = 240)
                    withClue(export.stdout + export.stderr) { export.exitCode shouldBe 0 }
                    File(dir, STEP).isFile shouldBe true

                    val import = runner.run("import", STEP, "--output", "json", timeoutSeconds = 240)
                    val report = json(import)
                    import.exitCode shouldBe 0
                    report.text("status") shouldBe "success"
                    report.text("file") shouldBe STEP

                    val drawing =
                        runner.run("drawing", STEP, "--out", DRAWING, "--output", "json", timeoutSeconds = 240)
                    val drawn = json(drawing)
                    drawing.exitCode shouldBe 0
                    drawn.text("status") shouldBe "ok"
                    drawn.text("out") shouldBe DRAWING
                    File(dir, DRAWING).isFile shouldBe true

                    dir.list().orEmpty().toSet() shouldBe setOf(SCRIPT, STEP, DRAWING)
                }
            }

        // Read in the ANSI code page the missing name would be "?.step" (which the launcher expands to a.step) or,
        // by best-fit mapping, "a.step" itself: in both cases a different, existing file.
        for ((what, missing) in listOf("a CJK name" to "\u4E2D.step", "a macron name" to "\u0101.step")) {
            "a missing file with $what is not replaced by a look-alike"
                .config(enabled = available, timeout = timeout) {
                    inFreshFolder { dir, runner ->
                        copyBox(dir, "a.step")

                        val result = runner.run("import", missing, "--output", "json", timeoutSeconds = 240)

                        val report = json(result)
                        result.exitCode shouldBe 1
                        report.text("status") shouldBe "error"
                        report.text("errorKind") shouldBe "file_not_found"
                    }
                }
        }
    })
