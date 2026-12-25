package dev.kstep.desktop.edit

import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.draft.DraftKey
import dev.kstep.desktop.draft.DraftStore
import dev.kstep.desktop.run.DesktopModel
import dev.kstep.desktop.run.LiveRunController
import dev.kstep.desktop.run.RunResult
import dev.kstep.desktop.watch.WatchSignal
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/** Save As in the editor session (ADR-0153): real files and draft store in temporary folders, no real timer. */
class EditorSessionSaveAsTest :
    StringSpec({
        val limit = 60.seconds

        class Harness(
            saver: ((Path, ByteArray, ByteArray?, Boolean) -> AtomicSaver.Result)? = null,
        ) {
            val root: Path = TestSupport.newDir()
            val work: Path = Files.createDirectories(root.resolve("work"))
            val dir: Path = root.resolve("config").resolve("drafts")
            val atomic = AtomicSaver()
            val session =
                EditorSession(
                    saver = saver ?: { p, b, h, f -> atomic.save(p, b, h, f) },
                    drafts = DraftStore(dir, { 1_700_000_000_000L }),
                    draftTimer = DraftTimer { _, _ -> AutoCloseable { } },
                )

            fun script(text: String = "val a = 1\n"): Path = TestSupport.script(work, "s", text)

            fun draftExists(file: Path) = Files.exists(dir.resolve(DraftKey.fileName(DraftKey.normalize(file))))

            fun open(file: Path) {
                session.open(file)
                session.awaitIdle()
            }

            fun type(text: String) = session.onTextChanged(text, text.length)

            val editing: EditorState.Editing get() =
                session.view.value.state
                    .shouldBeInstanceOf<EditorState.Editing>()
        }

        fun withHarness(
            saver: ((Path, ByteArray, ByteArray?, Boolean) -> AtomicSaver.Result)? = null,
            block: (Harness) -> Unit,
        ) {
            val h = Harness(saver)
            try {
                block(h)
            } finally {
                h.session.close()
                h.root.toFile().deleteRecursively()
            }
        }

        "Save As writes the new file, leaves the old one, drops its draft and keeps Undo".config(timeout = limit) {
            withHarness { h ->
                val old = h.script()
                h.open(old)
                h.type("val a = 2\n")
                h.session.writeDraftNow()
                h.draftExists(old) shouldBe true
                val revision = h.session.view.value.revision
                val target = h.work.resolve("t.kstep.kts")
                h.session.saveAs(target, false) shouldBe SaveAsResult.Saved
                h.editing.path shouldBe target.toAbsolutePath().normalize()
                h.editing.dirty shouldBe false
                h.session.view.value.revision shouldBe revision
                Files.readString(target) shouldBe "val a = 2\n"
                Files.readString(old) shouldBe "val a = 1\n"
                h.session.awaitIdle() // the draft is deleted after the result is reported
                h.draftExists(old) shouldBe false
                h.session.undo()
                h.session.view.value.text shouldBe "val a = 1\n"
            }
        }

        "a failed write and an existing target change nothing".config(timeout = limit) {
            withHarness { h ->
                val old = h.script()
                h.open(old)
                h.type("val a = 2\n")
                val other = Files.writeString(h.work.resolve("t.kstep.kts"), "keep")
                h.session.saveAs(other, false) shouldBe SaveAsResult.TargetExists
                Files.readString(other) shouldBe "keep"
                h.session
                    .saveAs(h.work.resolve("missing").resolve("x.kstep.kts"), false)
                    .shouldBeInstanceOf<SaveAsResult.Failed>()
                h.editing.path shouldBe old.toAbsolutePath().normalize()
                h.editing.dirty shouldBe true
            }
        }

        "CRLF line ends and the BOM are kept".config(timeout = limit) {
            withHarness { h ->
                val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
                val old = Files.write(h.work.resolve("c.kstep.kts"), bom + "a\r\nb\r\n".toByteArray())
                h.open(old)
                val target = h.work.resolve("t.kstep.kts")
                h.session.saveAs(target, false) shouldBe SaveAsResult.Saved
                Files.readAllBytes(target).contentEquals(Files.readAllBytes(old)) shouldBe true
            }
        }

        "a running and a pending save do not reach the old file after Save As".config(timeout = limit) {
            val gate = CountDownLatch(1)
            val entered = CountDownLatch(1)
            val block = AtomicBoolean(true)
            val written = CopyOnWriteArrayList<String>()
            val atomic = AtomicSaver()
            withHarness({ p, b, hash, f ->
                written += "${p.fileName}:${String(b).trim()}"
                if (block.getAndSet(false)) {
                    entered.countDown()
                    gate.await(30, TimeUnit.SECONDS)
                }
                atomic.save(p, b, hash, f)
            }) { h ->
                val old = h.script()
                h.open(old)
                h.type("first\n")
                h.session.save()
                entered.await(30, TimeUnit.SECONDS) shouldBe true
                h.type("second\n")
                h.session.save() // becomes the pending save
                val target = h.work.resolve("t.kstep.kts")
                var result: SaveAsResult? = null
                val caller = thread { result = h.session.saveAs(target, false, 30_000) }
                // the Save As task must be queued before the first write finishes
                TestSupport.await(10_000) { caller.state == Thread.State.TIMED_WAITING } shouldBe true
                gate.countDown()
                caller.join(30_000)
                h.session.awaitIdle()
                result shouldBe SaveAsResult.Saved
                written.toList() shouldBe listOf("s.kstep.kts:first", "t.kstep.kts:second")
                Files.readString(old) shouldBe "first\n"
                Files.readString(target) shouldBe "second\n"
                h.editing.dirty shouldBe false
                h.editing.saving shouldBe null
                h.editing.conflict shouldBe null
            }
        }

        "after a timeout the session never switches".config(timeout = limit) {
            val gate = CountDownLatch(1)
            val atomic = AtomicSaver()
            withHarness({ p, b, hash, f ->
                gate.await(30, TimeUnit.SECONDS)
                atomic.save(p, b, hash, f)
            }) { h ->
                val old = h.script()
                h.open(old)
                h.session.saveAs(h.work.resolve("t.kstep.kts"), false, 50).shouldBeInstanceOf<SaveAsResult.Failed>()
                gate.countDown()
                h.session.awaitIdle()
                h.editing.path shouldBe old.toAbsolutePath().normalize()
            }
        }

        fun sessionWith(
            dir: Path,
            drafts: (Path) -> DraftStore,
            block: (EditorSession, Path) -> Unit,
        ) {
            val session = EditorSession(drafts = drafts(dir), draftTimer = DraftTimer { _, _ -> AutoCloseable { } })
            try {
                val old = TestSupport.script(dir, "s", "val a = 1\n")
                session.open(old)
                session.awaitIdle()
                block(session, old)
            } finally {
                session.close()
                dir.toFile().deleteRecursively()
            }
        }

        "a slow draft delete does not turn a successful Save As into a failure".config(timeout = limit) {
            val dir = TestSupport.newDir()
            val gate = CountDownLatch(1)
            val entered = CountDownLatch(1)
            sessionWith(dir, {
                object : DraftStore(it.resolve("d"), { 1L }) {
                    override fun delete(normalized: Path) {
                        entered.countDown()
                        gate.await(30, TimeUnit.SECONDS)
                    }
                }
            }) { session, _ ->
                val target = dir.resolve("t.kstep.kts")
                val result = session.saveAs(target, false, 5_000)
                val stillDeleting = entered.await(30, TimeUnit.SECONDS)
                gate.countDown()
                stillDeleting shouldBe true
                result shouldBe SaveAsResult.Saved
                session.view.value.state.path shouldBe target.toAbsolutePath().normalize()
                session.awaitIdle()
            }
        }

        "a draft delete that throws leaves Save As successful".config(timeout = limit) {
            val dir = TestSupport.newDir()
            val calls = CopyOnWriteArrayList<Path>()
            sessionWith(dir, {
                object : DraftStore(it.resolve("d"), { 1L }) {
                    override fun delete(normalized: Path) {
                        calls.add(normalized)
                        throw IllegalStateException("boom")
                    }
                }
            }) { session, _ ->
                val target = dir.resolve("t.kstep.kts")
                session.saveAs(target, false) shouldBe SaveAsResult.Saved
                session.awaitIdle()
                calls.size shouldBe 1
                session.view.value.state.path shouldBe target.toAbsolutePath().normalize()
            }
        }

        "a timeout during the write reports Failed and keeps the old file and its draft".config(timeout = limit) {
            val gate = CountDownLatch(1)
            val atomic = AtomicSaver()
            withHarness({ p, b, hash, f ->
                gate.await(30, TimeUnit.SECONDS)
                atomic.save(p, b, hash, f)
            }) { h ->
                val old = h.script()
                h.open(old)
                h.type("val a = 2\n")
                h.session.writeDraftNow()
                val target = h.work.resolve("t.kstep.kts")
                h.session
                    .saveAs(target, false, 50)
                    .shouldBeInstanceOf<SaveAsResult.Failed>()
                    .reason shouldBe SaveFailure.IO
                gate.countDown()
                h.session.awaitIdle()
                h.editing.path shouldBe old.toAbsolutePath().normalize()
                // accepted (ADR-0153): the write still happens, only the session does not switch
                Files.exists(target) shouldBe true
                h.draftExists(old) shouldBe true
            }
        }

        "Save As leaves a conflict and a deleted file behind".config(timeout = limit) {
            withHarness { h ->
                val old = h.script()
                h.open(old)
                h.type("mine\n")
                Files.writeString(old, "theirs\n")
                h.session.onDiskSignal(WatchSignal.CHANGED)
                h.session.awaitIdle()
                (h.editing.conflict != null) shouldBe true
                val target = h.work.resolve("t.kstep.kts")
                h.session.saveAs(target, false) shouldBe SaveAsResult.Saved
                h.editing.conflict shouldBe null
                Files.readString(old) shouldBe "theirs\n"

                Files.delete(target)
                h.session.onDiskSignal(WatchSignal.MISSING)
                h.editing.deletedOnDisk shouldBe true
                h.session.saveAs(h.work.resolve("u.kstep.kts"), false) shouldBe SaveAsResult.Saved
                h.editing.deletedOnDisk shouldBe false
                h.editing.dirty shouldBe false
            }
        }

        "an unanswered draft offer makes Save As unavailable".config(timeout = limit) {
            withHarness { h ->
                val file = h.script()
                h.open(file)
                h.type("val a = 2\n")
                h.session.writeDraftNow()
                val next =
                    EditorSession(
                        drafts = DraftStore(h.dir, { 1_700_000_000_000L }),
                        draftTimer = DraftTimer { _, _ -> AutoCloseable { } },
                    )
                try {
                    next.open(file)
                    next.awaitIdle()
                    (next.view.value.draftOffer != null) shouldBe true
                    val target = h.work.resolve("t.kstep.kts")
                    next.saveAs(target, false) shouldBe SaveAsResult.Unavailable
                    Files.exists(target) shouldBe false
                } finally {
                    next.close()
                }
            }
        }

        "New over the open file leaves no conflict banner".config(timeout = limit) {
            withHarness { h ->
                val file = h.script()
                h.open(file)
                h.type("unsaved\n")
                NewScriptFlow(
                    confirmDiscard = { true },
                    bufferText = { h.session.view.value.text },
                    chooseTarget = { _, _ -> file },
                    confirmOverwrite = { true },
                    write = { p, b, o -> h.atomic.save(p, b, null, o) },
                    openWithoutAsking = { h.session.open(it) },
                    report = { error(it) },
                    geometryAvailable = { false },
                ).run(h.work) shouldBe true
                h.session.onDiskSignal(WatchSignal.CHANGED)
                h.session.awaitIdle()
                h.session.awaitIdle()
                h.editing.conflict shouldBe null
                h.editing.dirty shouldBe false
                h.editing.text shouldBe NewScriptTemplate.text(false)
            }
        }

        "retargeting starts exactly one run and closes the old watcher".config(timeout = limit) {
            val runs = CopyOnWriteArrayList<Path>()
            val watched = CopyOnWriteArrayList<Path>()
            val closed = CopyOnWriteArrayList<Path>()
            val controller =
                LiveRunController(
                    runner = { file, generation, _ ->
                        runs.add(file)
                        RunResult.Success(DesktopModel(null, 0, generation, Instant.EPOCH, 1, emptyList()))
                    },
                    watcherFactory = { file, _ ->
                        watched.add(file)
                        AutoCloseable { closed.add(file) }
                    },
                )
            try {
                withHarness { h ->
                    val old = h.script()
                    h.open(old)
                    controller.open(old)
                    TestSupport.await(10_000) { runs.size == 1 } shouldBe true
                    val target = h.work.resolve("t.kstep.kts")
                    SaveAsFlow(
                        currentPath = { h.editing.path },
                        chooseTarget = { _, _ -> target },
                        confirmOverwrite = { true },
                        save = { h.session.save() },
                        saveAs = { p, o -> h.session.saveAs(p, o) },
                        retarget = { controller.open(it) },
                        report = { error(it) },
                    ).run() shouldBe true
                    TestSupport.await(10_000) { runs.size == 2 } shouldBe true
                    runs.map { it.fileName.toString() } shouldBe listOf("s.kstep.kts", "t.kstep.kts")
                    watched.size shouldBe 2
                    closed.map { it.fileName.toString() } shouldBe listOf("s.kstep.kts")
                }
            } finally {
                controller.close()
            }
        }
    })
