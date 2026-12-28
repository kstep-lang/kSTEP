package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.seconds

private const val CODE = "ABC234"

/** A person at a terminal, scripted. [onCode] runs while the code is asked for. */
private class FakeTerminal(
    private val name: String? = "Ada Lovelace",
    private val answer: String? = CODE,
    override val interactive: Boolean = true,
    private val onCode: () -> Unit = {},
) : HumanTerminal {
    val shown = StringBuilder()
    var questions = 0

    override fun show(text: String) {
        shown.append(text)
    }

    override fun ask(prompt: String): String? {
        questions++
        if (CODE !in prompt) return name
        onCode()
        return answer
    }
}

/** `print-job approve` and `check` (ADR-0222). */
class PrintJobApprovalTest :
    StringSpec({
        val support = PrintJobTestSupport
        val limit = 180.seconds
        val space = PrintJobTestSupport.Workspace()
        var jobs = 0

        afterSpec { space.delete() }

        // One real preparation; every test gets its own copy.
        val original: Path by lazy { space.prepared("original") }

        fun job(): Path {
            val copy = Files.createDirectory(space.dir.resolve("job${jobs++}"))
            Files.list(original).use { s -> s.toList() }.forEach { Files.copy(it, copy.resolve(it.fileName)) }
            return copy
        }

        val clock = Clock.fixed(Instant.parse("2026-12-28T12:00:00.5Z"), ZoneOffset.UTC)

        fun approve(
            folder: Path,
            terminal: HumanTerminal = FakeTerminal(),
        ) = support.captured { approvePrintJob(folder, terminal, clock) { CODE } }

        fun check(folder: Path) = support.captured { checkPrintJobApproval(folder) }

        fun approved(folder: Path) = folder.resolve("approval.json")

        "a passed job is approved and checks out".config(timeout = limit) {
            val folder = job()
            check(folder).exit shouldBe 4
            val terminal = FakeTerminal()
            approve(folder, terminal).exit shouldBe 0
            terminal.shown.toString() shouldContain "SHA-256 of job.gcode"
            terminal.shown.toString() shouldContain "Not checked at all"
            val text = Files.readString(approved(folder))
            text shouldContain "\"schema\": \"print-approval/0\""
            text shouldContain "\"approvedBy\": \"Ada Lovelace\""
            text shouldContain "\"approvedAt\": \"2026-12-28T12:00:00Z\""
            for (name in JobFiles.PREPARED) text shouldContain "\"$name\""
            val checked = check(folder)
            checked.exit shouldBe 0
            checked.out shouldContain "Approved by Ada Lovelace"
            Files.writeString(folder.resolve(".DS_Store"), "x")
            check(folder).exit shouldBe 0
        }

        "without a terminal, with a wrong code, no name or an end of input nothing is written".config(timeout = limit) {
            val folder = job()
            val cases =
                listOf(
                    FakeTerminal(interactive = false),
                    FakeTerminal(answer = "ABC235"),
                    FakeTerminal(answer = "yes"),
                    FakeTerminal(answer = null),
                    FakeTerminal(name = null),
                    FakeTerminal(name = "  "),
                    FakeTerminal(name = "a\u001b[2J"),
                    FakeTerminal(name = "x".repeat(101)),
                )
            for (terminal in cases) {
                approve(folder, terminal).exit shouldBe 1
                Files.exists(approved(folder)) shouldBe false
            }
            val silent = FakeTerminal(interactive = false)
            approve(folder, silent)
            silent.questions shouldBe 0
        }

        "the console of a test run is not a person".config(timeout = limit) {
            ConsoleTerminal.interactive shouldBe false
            val folder = job()
            support.captured { approvePrintJob(folder) }.exit shouldBe 1
            Files.exists(approved(folder)) shouldBe false
        }

        "failed and incomplete jobs are not offered for approval".config(timeout = limit) {
            val failed = space.prepared("failed", limits = support.LIMITS.copy(maxBed = 10.0))
            val open = space.prepared("open", gcode = support.GCODE + "MACRO\n")
            for ((folder, exit) in listOf(failed to 3, open to 4)) {
                val terminal = FakeTerminal()
                approve(folder, terminal).exit shouldBe exit
                terminal.questions shouldBe 0
                Files.exists(approved(folder)) shouldBe false
            }
        }

        "every bound file, changed alone, invalidates the approval".config(timeout = limit) {
            for (name in JobFiles.PREPARED + JobFiles.APPROVAL) {
                val folder = job()
                approve(folder).exit shouldBe 0
                Files.writeString(folder.resolve(name), "\n;", StandardOpenOption.APPEND)
                val result = check(folder)
                result.exit shouldBe 3
                result.err shouldContain "KSTEP-J-008"
                result.err shouldNotContain folder.toString()
                if (name != JobFiles.APPROVAL) approve(job().also { Files.delete(it.resolve(name)) }).exit shouldBe 3
            }
        }

        "a missing or a foreign file invalidates".config(timeout = limit) {
            val missing = job()
            approve(missing).exit shouldBe 0
            Files.delete(missing.resolve("slicer.log"))
            check(missing).exit shouldBe 3
            val foreign = job()
            approve(foreign).exit shouldBe 0
            Files.writeString(foreign.resolve("notes.txt"), "x")
            check(foreign).exit shouldBe 3
            val folder = job()
            Files.createDirectory(folder.resolve("sub"))
            approve(folder).exit shouldBe 3
            check(space.dir.resolve("nothing")).exit shouldBe 1
            check(space.profile).exit shouldBe 1
            approve(space.dir.resolve("nothing")).exit shouldBe 1
        }

        "a forged report is found even with matching hashes".config(timeout = limit) {
            val folder = space.prepared("forged", limits = support.LIMITS.copy(maxBed = 10.0))
            val report = folder.resolve("report.json")
            val forged =
                Files
                    .readString(report)
                    .replace("\"status\": \"failed\"", "\"status\": \"passed\"")
                    .replace("\"verdict\": \"failed\"", "\"verdict\": \"passed\"")
            Files.writeString(report, forged)
            approve(folder).exit shouldBe 3
            // The same with a changed G-code whose hash was written into the report.
            val other = job()
            val gcode = other.resolve("job.gcode")
            val old = sha256Of(Files.readAllBytes(gcode))
            Files.writeString(gcode, "M104 S999\n", StandardOpenOption.APPEND)
            val text = Files.readString(other.resolve("report.json"))
            Files.writeString(other.resolve("report.json"), text.replace(old, sha256Of(Files.readAllBytes(gcode))))
            approve(other).exit shouldBe 3
            Files.exists(approved(other)) shouldBe false
        }

        "a change while the person types is found".config(timeout = limit) {
            val folder = job()
            val terminal =
                FakeTerminal(onCode = {
                    Files.writeString(folder.resolve("slicer.log"), "later", StandardOpenOption.APPEND)
                })
            approve(folder, terminal).exit shouldBe 3
            Files.exists(approved(folder)) shouldBe false
        }

        "an existing approval file is never replaced".config(timeout = limit) {
            val folder = job()
            Files.writeString(approved(folder), "mine")
            approve(folder).exit shouldBe 1
            Files.readString(approved(folder)) shouldBe "mine"
            check(folder).exit shouldBe 3
            val meanwhile = job()
            val terminal = FakeTerminal(onCode = { Files.writeString(approved(meanwhile), "mine") })
            approve(meanwhile, terminal).exit shouldBe 1
            Files.readString(approved(meanwhile)) shouldBe "mine"
        }

        "a deeply nested report or approval is invalid, not a crash".config(timeout = limit) {
            val deep = "{\"a\":".repeat(10_000) + "1" + "}".repeat(10_000)
            val folder = job()
            approve(folder).exit shouldBe 0
            Files.writeString(approved(folder), deep)
            check(folder).exit shouldBe 3
            Files.writeString(folder.resolve("report.json"), deep)
            check(folder).exit shouldBe 3
        }

        "a link in place of a file is refused".config(timeout = limit) {
            if (TestPlatform.symlinksSupported) {
                val folder = job()
                val outside = Files.copy(folder.resolve("job.gcode"), space.dir.resolve("outside.gcode"))
                Files.delete(folder.resolve("job.gcode"))
                Files.createSymbolicLink(folder.resolve("job.gcode"), outside)
                approve(folder).exit shouldBe 3
                check(folder).exit shouldBe 4
            }
        }
    })
