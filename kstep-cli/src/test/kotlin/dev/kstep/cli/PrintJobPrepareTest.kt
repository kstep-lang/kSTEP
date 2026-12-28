package dev.kstep.cli

import dev.kstep.preview.PreviewContentKind
import dev.kstep.preview.PreviewOutcome
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/** `print-job prepare` from the model to the job folder, without OCCT and without a real slicer (ADR-0222). */
class PrintJobPrepareTest :
    StringSpec({
        val support = PrintJobTestSupport
        val limit = 180.seconds
        val spaces = mutableListOf<PrintJobTestSupport.Workspace>()

        afterSpec { spaces.forEach { it.delete() } }

        fun space() = PrintJobTestSupport.Workspace().also { spaces += it }

        fun prepare(
            space: PrintJobTestSupport.Workspace,
            outcome: (File) -> PreviewOutcome = { support.rendered() },
            slicer: SlicerRunner = support.fakeSlicer("ok"),
            command: CliCommand.PrintJobPrepare = space.command(),
        ) = support.captured { PrintJobPreparer(outcome, slicer).prepare(command) }

        fun files(folder: Path): List<String> =
            Files.list(folder).use { s -> s.map { it.fileName.toString() }.sorted().toList() }

        val untouched = listOf("part.kstep.kts", "profile.ini", "slicer-program")

        "a passing job gives a self-contained folder and no absolute path".config(timeout = limit) {
            val space = space()
            val result = prepare(space)
            result.err shouldBe ""
            result.exit shouldBe 0
            val job = space.dir.resolve("job")
            files(job) shouldBe
                listOf("job.gcode", "model.stl", "profile.ini", "report.json", "script.kstep.kts", "slicer.log")
            space.entries() shouldBe (untouched + "job").sorted()
            val report = Files.readString(job.resolve("report.json"))
            report shouldNotContain space.dir.toString()
            report shouldNotContain "2026-12-28 at"
            report shouldContain "\"name\": \"slicer-program\""
            result.out shouldContain "verdict passed"
            result.out.replace(PRINT_JOB_NOTICE, "") shouldNotContain "is safe"
            result.out shouldNotContain space.dir.toString()
            // The same input gives the same report.
            prepare(space, command = space.command("again")).exit shouldBe 0
            Files.readString(space.dir.resolve("again").resolve("report.json")) shouldBe report
        }

        "a failed check keeps the folder and gives 3, an open check gives 4".config(timeout = limit) {
            val space = space()
            val low = support.LIMITS.copy(maxNozzle = 100.0)
            prepare(space, command = space.command("low", low)).exit shouldBe 3
            Files.readString(space.dir.resolve("low/report.json")) shouldContain "\"verdict\": \"failed\""
            val open = support.fakeSlicer("ok", support.GCODE + "START_MACRO\n")
            val result = prepare(space, slicer = open, command = space.command("open"))
            result.exit shouldBe 4
            result.out shouldContain "START_MACRO"
        }

        "every error leaves no folder and no staging rest".config(timeout = limit) {
            val space = space()
            for (mode in listOf("fail", "silent-zero", "empty", "tamper-model", "flood")) {
                val result = prepare(space, slicer = support.fakeSlicer(mode, maxLogBytes = 4096))
                result.exit shouldBe 1
                result.err shouldContain "KSTEP-J-005"
                result.err shouldNotContain space.dir.toString()
                space.entries() shouldBe untouched
            }
            prepare(space, slicer = support.fakeSlicer("silent-zero")).err shouldContain "exit code 0 proves nothing"
        }

        // What the Ctrl-C hook of `runPrintJobPrepareGuarded` does.
        "abort ends the slicer with its children and leaves nothing behind".config(timeout = limit) {
            val space = space()
            // Outside the workspace, so that the workspace shows only what the run left.
            val pidFile = space().dir.resolve("child.pid")
            val slicer = support.fakeSlicer("spawn-and-sleep", pidFile = pidFile.toString())
            val preparer = PrintJobPreparer({ support.rendered() }, slicer)
            var result: PrintJobTestSupport.Captured? = null
            val run = thread { result = support.captured { preparer.prepare(space.command()) } }
            try {
                val deadline = System.nanoTime() + 60.seconds.inWholeNanoseconds
                while (!Files.exists(pidFile) && run.isAlive && System.nanoTime() < deadline) Thread.sleep(50)
                val child = ProcessHandle.of(Files.readString(pidFile).toLong())
                preparer.abort()
                // Well below the timeout of the runner, which would end the slicer as well.
                run.join(20_000)
                run.isAlive shouldBe false
                repeat(100) { if (child.map { it.isAlive }.orElse(false)) Thread.sleep(100) }
                child.map { it.isAlive }.orElse(false) shouldBe false
                result?.exit shouldBe 1
                space.entries() shouldBe untouched
            } finally {
                preparer.abort()
                run.join()
            }
        }

        "an existing target or a missing parent is refused before the script runs".config(timeout = limit) {
            val space = space()
            Files.createDirectory(space.dir.resolve("job"))
            var ran = false
            val model = { _: File ->
                ran = true
                support.rendered()
            }
            prepare(space, model).err shouldContain "KSTEP-J-006"
            prepare(space, model, command = space.command("no/job")).err shouldContain "KSTEP-J-006"
            ran shouldBe false
            files(space.dir.resolve("job")) shouldBe emptyList()
        }

        "a script that changes while it runs is refused".config(timeout = limit) {
            val space = space()
            val result =
                prepare(space, {
                    it.appendText("// more\n")
                    support.rendered()
                })
            result.exit shouldBe 1
            result.err shouldContain "changed while it ran"
            space.entries() shouldBe untouched
        }

        "withheld values give no folder and no number".config(timeout = limit) {
            val space = space()
            val result =
                prepare(space, { support.rendered(withholds = true, shapeCount = 7, instanceCount = 7) })
            result.exit shouldBe 1
            result.err shouldContain "KSTEP-J-002"
            result.out shouldBe ""
            result.err.replace("KSTEP-J-002", "") shouldNotContain "7"
            result.err shouldNotContain "10"
            space.entries() shouldBe untouched
        }

        "only one part with geometry can be printed".config(timeout = limit) {
            val space = space()
            val outcomes =
                listOf(
                    support.rendered(shapeCount = 2),
                    support.rendered(instanceCount = 3),
                    support.rendered(contentKind = PreviewContentKind.SUMMARY),
                    PreviewOutcome.PositionFailed("K", "no"),
                    PreviewOutcome.InvalidRequest("no"),
                )
            for (outcome in outcomes) {
                val result = prepare(space, { outcome })
                result.exit shouldBe 1
                result.err shouldContain "KSTEP-J-001"
                space.entries() shouldBe untouched
            }
        }

        "inputs of the script are hashed; a values file is neither hashed nor named".config(timeout = limit) {
            val space = space()
            Files.writeString(space.dir.resolve("data.csv"), "a\n")
            prepare(space, { support.rendered(dependencies = listOf("data.csv")) }).exit shouldBe 0
            val report = Files.readString(space.dir.resolve("job/report.json"))
            report shouldContain "data.csv"
            report shouldContain sha256Of("a\n".toByteArray())
            Files.writeString(space.dir.resolve("secret.kstep-values.json"), "{}")
            val result =
                prepare(
                    space,
                    { support.rendered(dependencies = listOf("secret.kstep-values.json")) },
                    command = space.command("other"),
                )
            result.exit shouldBe 1
            result.err shouldContain "KSTEP-J-002"
            result.err shouldNotContain "secret"
            Files.exists(space.dir.resolve("other")) shouldBe false
            prepare(space, { support.rendered(dependencies = listOf("gone.csv")) }, command = space.command("x"))
                .err shouldContain "KSTEP-J-001"
        }
    })
