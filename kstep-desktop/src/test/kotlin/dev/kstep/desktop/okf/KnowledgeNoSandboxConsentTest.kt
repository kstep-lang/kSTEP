package dev.kstep.desktop.okf

import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.export.ExportController
import dev.kstep.desktop.run.DesktopErrorCodes
import dev.kstep.desktop.run.DesktopModel
import dev.kstep.desktop.run.RunGate
import dev.kstep.desktop.run.RunResult
import dev.kstep.desktop.run.UserScriptSandbox
import dev.kstep.desktop.run.WorkerSandbox
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** The note gate of the knowledge runner and the production gate wiring (ADR-0186 D4). */
class KnowledgeNoSandboxConsentTest :
    StringSpec({
        val noteText = "# Note\n\n```kstep\nshape(a)\n```\n"
        val unavailable = {
            UserScriptSandbox(
                { WorkerSandbox.Unavailable("why", WorkerSandbox.UnavailableKind.WINDOWS) },
            )
        }

        "runBlock without consent: NO_SANDBOX_CONSENT, no block file, nothing started; with consent it runs" {
            val root = TestSupport.newDir()
            val session = BlockSessionFile.createSessionDir()
            val ran = CopyOnWriteArrayList<String>()
            val allowed = AtomicBoolean(false)
            val controller =
                KnowledgeWorkspaceController(
                    workerRun = { file, gen, _ ->
                        ran += Files.readString(file)
                        RunResult.Success(DesktopModel(null, 0, gen, Instant.EPOCH, 1, emptyList()))
                    },
                    sessionDir = session,
                    noteGate = { allowed.get() },
                    scheduler = { _, _ -> AutoCloseable { } },
                )
            try {
                val md = root.resolve("n.md").also { Files.writeString(it, noteText) }
                controller.openFolder(root)
                TestSupport.await(30_000) { controller.workspace.value is WorkspaceState.Open } shouldBe true
                controller.trustFolder()
                controller.onFileOpened(md)
                val refused = controller.runBlock(md, 1) {}
                refused
                    .shouldBeInstanceOf<RunResult.Failure>()
                    .errors
                    .single()
                    .code shouldBe DesktopErrorCodes.NO_SANDBOX_CONSENT
                ran.size shouldBe 0
                Files.list(session).use { it.count() } shouldBe 0L
                allowed.set(true)
                controller.runBlock(md, 2) {}.shouldBeInstanceOf<RunResult.Success>()
                ran.single() shouldBe "shape(a)"
            } finally {
                controller.close()
                root.toFile().deleteRecursively()
            }
        }

        "the production note gate: no sandbox object never, unavailable only after consent, active always" {
            val dir = TestSupport.newDir()
            try {
                val md = TestSupport.script(dir, "n", "x")
                KnowledgeWorkspaceController.noteGateOf(null)(md) shouldBe false
                val box = unavailable()
                val gate = KnowledgeWorkspaceController.noteGateOf(box)
                gate(md) shouldBe false
                box.consent.grant(md)
                gate(md) shouldBe true
                gate(TestSupport.script(dir, "other", "y")) shouldBe false
                val active =
                    UserScriptSandbox(
                        { WorkerSandbox.Bubblewrap(Path.of("/usr/bin/bwrap"), dir, dir, hideTmp = false) },
                    )
                KnowledgeWorkspaceController.noteGateOf(active)(md) shouldBe true
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "the block runner gate accepts only files inside the session folder" {
            val dir = TestSupport.newDir()
            try {
                val gate = KnowledgeWorkspaceController.blockConsentGateOf(dir)
                gate(dir.resolve("block-1.kstep.kts")) shouldBe true
                gate(dir.resolveSibling("elsewhere").resolve("block-1.kstep.kts")) shouldBe false
                gate(dir.resolve("..").resolve("elsewhere").resolve("block-1.kstep.kts")) shouldBe false
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "consent is withdrawn by revoke, so an agent edit forces a new consent" {
            val dir = TestSupport.newDir()
            try {
                val a = TestSupport.script(dir, "a", "x")
                val box = unavailable()
                box.consent.grant(a)
                box.gate(a) shouldBe RunGate.Consented
                box.consent.revoke(a)
                box.consent.isGranted(a) shouldBe false
                (box.gate(a) is RunGate.NeedsConsent) shouldBe true
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "the production export gate: never without a sandbox object, per file consent otherwise" {
            val dir = TestSupport.newDir()
            try {
                val a = TestSupport.script(dir, "a", "x")
                val b = TestSupport.script(dir, "b", "y")
                ExportController.exportConsentGateOf(null)(a) shouldBe false
                val box = unavailable()
                val gate = ExportController.exportConsentGateOf(box)
                gate(a) shouldBe false
                box.consent.grant(a)
                gate(a) shouldBe true
                gate(b) shouldBe false
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    })
