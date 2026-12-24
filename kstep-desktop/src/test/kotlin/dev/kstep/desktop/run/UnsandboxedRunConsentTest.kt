package dev.kstep.desktop.run

import dev.kstep.cli.ImportWorkerSupervisor
import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.run.WorkerSandbox.UnavailableKind
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/** The consent for a run without a sandbox (ADR-0186 D4): the key, the gate in the runner, the gate per kind. */
class UnsandboxedRunConsentTest :
    StringSpec({
        val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

        fun counting(starts: AtomicInteger): (Long, Path, (Process) -> Unit) -> ImportWorkerSupervisor =
            { timeout, base, started ->
                ImportWorkerSupervisor(
                    timeout,
                    tempBase = base,
                    onStarted = started,
                    start = {
                        starts.incrementAndGet()
                        throw java.io.IOException("stop here")
                    },
                )
            }

        fun code(r: RunResult) =
            r
                .shouldBeInstanceOf<RunResult.Failure>()
                .errors
                .single()
                .code

        "the key is the real path: a link or .. does not make another file look agreed".config(enabled = !windows) {
            val dir = TestSupport.newDir()
            try {
                val a = TestSupport.script(dir, "a", "x")
                val b = TestSupport.script(dir, "b", "y")
                val link = dir.resolve("link.kstep.kts")
                Files.createSymbolicLink(link, a)
                val consent = UnsandboxedRunConsent()
                consent.grant(link)
                consent.isGranted(a) shouldBe true
                consent.isGranted(dir.resolve("sub/../a.kstep.kts")) shouldBe true
                consent.isGranted(b) shouldBe false
                UnsandboxedRunConsent().isGranted(a) shouldBe false
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "without a sandbox and without consent no process starts; with consent exactly this file starts" {
            val dir = TestSupport.newDir()
            try {
                val a = TestSupport.script(dir, "a", "x")
                val b = TestSupport.script(dir, "b", "y")
                val consent = UnsandboxedRunConsent()
                val starts = AtomicInteger()
                val runner =
                    WorkerRunner(
                        dir,
                        consentGate = { consent.isGranted(it) },
                        supervisorFactory = counting(starts),
                    )
                code(runner.run(a, 1) { }) shouldBe DesktopErrorCodes.NO_SANDBOX_CONSENT
                starts.get() shouldBe 0
                consent.grant(a)
                code(runner.run(b, 2) { }) shouldBe DesktopErrorCodes.NO_SANDBOX_CONSENT
                starts.get() shouldBe 0
                runner.run(a, 3) { }
                starts.get() shouldBe 1
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "with an active sandbox the gate is not asked" {
            val dir = TestSupport.newDir()
            try {
                val a = TestSupport.script(dir, "a", "x")
                val asked = AtomicInteger()
                val box = WorkerSandbox.Bubblewrap(Path.of("/usr/bin/bwrap"), dir, dir, hideTmp = false)
                WorkerRunner(
                    dir,
                    sandbox = box,
                    consentGate = {
                        asked.incrementAndGet()
                        false
                    },
                    supervisorFactory = counting(AtomicInteger()),
                ).run(a, 1) { }
                asked.get() shouldBe 0
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "the export runner has the same gate" {
            val dir = TestSupport.newDir()
            try {
                val a = TestSupport.script(dir, "a", "x")
                val starts = AtomicInteger()
                val runner =
                    dev.kstep.desktop.export.ExportWorkerRunner(
                        dir,
                        consentGate = { false },
                        supervisorFactory = counting(starts),
                    )
                val r = runner.run(a, dev.kstep.desktop.export.ExportFormat.STEP, 1) { }
                r
                    .shouldBeInstanceOf<dev.kstep.desktop.export.ExportWorkerResult.Failure>()
                    .error.code shouldBe DesktopErrorCodes.NO_SANDBOX_CONSENT
                starts.get() shouldBe 0
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "every kind of unavailable sandbox needs consent, and the production wiring sets the gate" {
            val dir = TestSupport.newDir()
            try {
                val a = TestSupport.script(dir, "a", "x")
                for (kind in UnavailableKind.entries) {
                    val box = UserScriptSandbox({ WorkerSandbox.Unavailable("why", kind) })
                    box.gate(a) shouldBe RunGate.NeedsConsent(kind)
                    val runner = box.workerRunner(dir).value
                    code(runner.run(a, 1) { }) shouldBe DesktopErrorCodes.NO_SANDBOX_CONSENT
                    box.consent.grant(a)
                    box.gate(a) shouldBe RunGate.Consented
                }
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "an active sandbox needs no consent" {
            val dir = TestSupport.newDir()
            try {
                val a = TestSupport.script(dir, "a", "x")
                val box =
                    UserScriptSandbox(
                        { WorkerSandbox.Bubblewrap(Path.of("/usr/bin/bwrap"), dir, dir, hideTmp = false) },
                    )
                box.gate(a) shouldBe RunGate.Sandboxed
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    })
