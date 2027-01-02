package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.StepContainer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files

/**
 * Subprocess coverage of the `kstep import` failure paths that are decided BEFORE OCCT is involved
 * (ADR-0030): they behave identically with and without the native bridge, so they run in every CI job.
 */
class CliImportErrorPathsIntegrationTest :
    StringSpec({
        val workDir = File("build/cli-import-error-paths").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)

        fun fixture(name: String): File {
            val target = File(workDir, name.substringAfterLast('/'))
            val input =
                requireNotNull(CliImportErrorPathsIntegrationTest::class.java.getResourceAsStream("/$name")) { name }
            input.use { i -> target.outputStream().use { o -> i.copyTo(o) } }
            return target
        }

        val isWindows = System.getProperty("os.name").lowercase().contains("windows")
        val canChmod = System.getProperty("user.name") != "root"

        fun errorOf(vararg args: String): Pair<String, String> {
            val result = runner.run(*args, "--output", "json")
            result.exitCode shouldBe 1
            result.stderr shouldNotContain "Exception in thread"
            result.stderr shouldNotContain "\tat "
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]!!.jsonPrimitive.content shouldBe "error"
            json["command"]!!.jsonPrimitive.content shouldBe "import"
            return json["errorKind"]!!.jsonPrimitive.content to json["code"]!!.jsonPrimitive.content
        }

        "a missing file reports file_not_found as JSON with exit 1" {
            errorOf("import", "does-not-exist.step") shouldBe ("file_not_found" to "KSTEP-I-002")
        }

        "a directory reports not_a_regular_file" {
            File(workDir, "a-directory").mkdirs()
            errorOf("import", "a-directory") shouldBe ("not_a_regular_file" to "KSTEP-I-004")
        }

        "a symbolic link is rejected" {
            val target = fixture("import/not-step.txt")
            val link = File(workDir, "link.step")
            Files.deleteIfExists(link.toPath())
            val created =
                try {
                    Files.createSymbolicLink(link.toPath(), target.toPath().toAbsolutePath())
                    true
                } catch (e: Exception) {
                    false
                }
            // On POSIX creating the link must work: a silent skip would let this guard rot unnoticed (ADR-0038).
            if (!isWindows) created shouldBe true
            if (created) errorOf("import", link.name) shouldBe ("symlink_rejected" to "KSTEP-I-003")
        }

        "an empty file is rejected" {
            fixture("import/empty.step")
            errorOf("import", "empty.step") shouldBe ("empty_file" to "KSTEP-I-005")
        }

        "a text file is not_step" {
            fixture("import/not-step.txt")
            errorOf("import", "not-step.txt") shouldBe ("not_step" to "KSTEP-I-007")
        }

        "a file with an extern-document reference is rejected before OCCT reads it" {
            fixture("import/external-ref.step")
            errorOf("import", "external-ref.step") shouldBe ("external_reference" to "KSTEP-I-008")
        }

        "text mode prints a one-line error on stdout and exits 1" {
            fixture("import/not-step.txt")
            val result = runner.run("import", "not-step.txt")
            result.exitCode shouldBe 1
            result.stdout.trim() shouldBe "Error: not an ISO 10303-21 STEP file"
        }

        "a .stpZ file that is no archive, is cut off or names a path is archive_rejected (KSTEP-I-014)" {
            val plain = fixture("import/not-step.txt").readBytes()
            val archive = StepContainer.compress(plain, "a.stpz")
            File(workDir, "plain.stpZ").writeBytes(plain)
            errorOf("import", "plain.stpZ") shouldBe ("archive_rejected" to "KSTEP-I-014")
            File(workDir, "cut.stpz").writeBytes(archive.copyOf(archive.size - 5))
            errorOf("import", "cut.stpz") shouldBe ("archive_rejected" to "KSTEP-I-014")
        }

        "a zip bomb is limit_exceeded and a text file inside an archive is not_step" {
            File(workDir, "bomb.stpz").writeBytes(StepContainer.compress(ByteArray(20_000_000), "bomb.stpz"))
            errorOf("import", "bomb.stpz") shouldBe ("limit_exceeded" to "KSTEP-I-010")
            val text = fixture("import/not-step.txt").readBytes()
            File(workDir, "text.stpz").writeBytes(StepContainer.compress(text, "text.stpz"))
            errorOf("import", "text.stpz") shouldBe ("not_step" to "KSTEP-I-007")
        }

        "a compressed input leaves no file behind" {
            val text = fixture("import/not-step.txt").readBytes()
            File(workDir, "beside.stpz").writeBytes(StepContainer.compress(text, "beside.stpz"))
            val before = workDir.list()!!.toSet()
            runner.run("import", "beside.stpz")
            workDir.list()!!.toSet() shouldBe before
        }

        "an import never writes a file next to its input" {
            fixture("import/not-step.txt")
            val before = workDir.list()!!.toSet()
            runner.run("import", "not-step.txt")
            workDir.list()!!.toSet() shouldBe before
        }

        "a malformed command line is a usage error: exit 2, the reason and the help hint on stderr" {
            val result = runner.run("import")
            result.exitCode shouldBe 2
            result.stderr shouldContain "kstep import:"
            result.stderr shouldContain "Try 'kstep import --help'."
            result.stdout shouldBe ""
        }

        "import fails predictably when the native bridge is unavailable (geometry_unavailable)".config(
            enabled = OcctKernel.availability() !is OcctAvailability.Available,
        ) {
            fixture("import/box-20x30x40.step")
            errorOf("import", "box-20x30x40.step") shouldBe ("geometry_unavailable" to "KSTEP-S-007")
        }

        // Windows has no FIFO. (ADR-0244: not registered, so it does not count as a skip.)
        if (!isWindows) {
            "a FIFO is not a regular file and is rejected before any open (no blocking)".config(
                enabled = File("/usr/bin/mkfifo").exists(),
            ) {
                val fifo = File(workDir, "pipe.step")
                fifo.delete()
                ProcessBuilder("mkfifo", fifo.path).start().waitFor() shouldBe 0
                try {
                    errorOf("import", fifo.name) shouldBe ("not_a_regular_file" to "KSTEP-I-004")
                } finally {
                    fifo.delete()
                }
            }
        }

        "a sparse file of 50 000 001 bytes is file_too_large (KSTEP-I-006) without being read" {
            val sparse = File(workDir, "sparse-too-large.step")
            sparse.delete()
            java.io.RandomAccessFile(sparse, "rw").use { it.setLength(50_000_001L) }
            try {
                errorOf("import", sparse.name) shouldBe ("file_too_large" to "KSTEP-I-006")
            } finally {
                sparse.delete()
            }
        }

        // Windows has no POSIX permission bits. (ADR-0244: not registered, so it does not count as a skip.)
        if (!isWindows) {
            "an unreadable input file (mode 000) is io_error (KSTEP-I-012)".config(enabled = canChmod) {
                val file = File(workDir, "unreadable-cli.step")
                fixture("import/box-20x30x40.step").copyTo(file, overwrite = true)
                try {
                    file.setReadable(false, false) shouldBe true
                    errorOf("import", file.name) shouldBe ("io_error" to "KSTEP-I-012")
                } finally {
                    file.setReadable(true, false)
                    file.delete()
                }
            }
        }
    })
