package dev.kstep.desktop.export

import dev.kstep.cli.SectionViewArg
import dev.kstep.cli.SectionViewCamera
import dev.kstep.cli.SectionViewPlane
import dev.kstep.cli.SectionViewRequest
import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.run.DesktopError
import dev.kstep.desktop.run.DesktopErrorCodes
import dev.kstep.geometry.StepContainer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

/** The controller with a fake worker: the pipeline, the target handling and the cancel rules, without a process. */
class ExportControllerTest :
    StringSpec({
        class Harness(
            val worker: (Path, ExportFormat, Long, (Process) -> Unit) -> ExportWorkerResult,
        ) {
            val dir: Path = TestSupport.newDir()
            val out: Path = Files.createDirectory(dir.resolve("out"))
            val session: Path = Files.createDirectory(dir.resolve("session"))
            val script: Path = TestSupport.script(dir, "bracket", "// x\n")
            val controller = ExportController(worker = worker)

            fun cleanup() {
                controller.close()
                dir.toFile().deleteRecursively()
            }

            fun awaitState(predicate: (ExportState) -> Boolean): ExportState {
                check(TestSupport.await(20_000) { predicate(controller.state.value) }) {
                    "unexpected state ${controller.state.value}"
                }
                return controller.state.value
            }

            fun produce(
                gen: Long,
                content: ByteArray = "ISO-10303-21;\nDATA;".toByteArray(),
            ): ExportWorkerResult =
                ExportWorkerResult.Produced(Files.write(session.resolve("export-$gen.step"), content))
        }

        fun harness(worker: (Path, ExportFormat, Long, (Process) -> Unit) -> ExportWorkerResult) = Harness(worker)

        fun names(dir: Path): List<String> =
            Files.list(dir).use { s -> s.map { it.fileName.toString() }.sorted().toList() }

        "begin suggests a name from the script and the last format" {
            lateinit var h: Harness
            h = harness { _, _, g, _ -> h.produce(g) }
            try {
                h.controller.begin(h.script, ExportFormat.GLB, h.out)
                val state =
                    h.controller.state.value
                        .shouldBeInstanceOf<ExportState.Configuring>()
                state.format shouldBe ExportFormat.GLB
                state.target shouldBe h.out.resolve("bracket.glb")
            } finally {
                h.cleanup()
            }
        }

        "a section view is a STEP file of its own name; a later normal export has no section any more" {
            val view = AtomicReference<SectionViewRequest?>(null)
            val dir = TestSupport.newDir()
            val out = Files.createDirectory(dir.resolve("out"))
            val script = TestSupport.script(dir, "bracket", "// x\n")
            val seen = CopyOnWriteArrayList<SectionViewRequest?>()
            val controller =
                ExportController(
                    worker = { _, _, gen, _ ->
                        seen += view.get()
                        ExportWorkerResult.Produced(
                            Files.write(dir.resolve("w-$gen.step"), "ISO-10303-21;\nDATA;".toByteArray()),
                        )
                    },
                    sectionViewRef = view,
                )
            val request =
                SectionViewRequest(
                    "v",
                    listOf(SectionViewPlane(0.0, 0.0, 0.0, 1.0, 0.0, 0.0)),
                    SectionViewCamera(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
                )
            try {
                controller.begin(script, ExportFormat.GLB, out, sectionView = request)
                val configuring = controller.state.value.shouldBeInstanceOf<ExportState.Configuring>()
                configuring.format shouldBe ExportFormat.STEP
                configuring.sectionView shouldBe true
                configuring.target shouldBe out.resolve("bracket-section.step")
                controller.chooseFormat(ExportFormat.STL)
                controller.state.value shouldBe configuring
                controller.start()
                check(TestSupport.await(20_000) { controller.state.value is ExportState.Succeeded })
                controller.state.value
                    .shouldBeInstanceOf<ExportState.Succeeded>()
                    .sectionView shouldBe true

                // an existing file needs the usual confirmation
                controller.closeDialog()
                controller.begin(script, ExportFormat.STEP, out, sectionView = request)
                controller.state.value
                    .shouldBeInstanceOf<ExportState.Configuring>()
                    .overwrite
                    .shouldBeInstanceOf<Overwrite.NeedsConfirm>()
                controller.start()
                seen.size shouldBe 1

                controller.begin(script, ExportFormat.STEP, out)
                controller.state.value
                    .shouldBeInstanceOf<ExportState.Configuring>()
                    .sectionView shouldBe false
                view.get() shouldBe null
            } finally {
                controller.close()
                dir.toFile().deleteRecursively()
            }
        }

        "the worker arguments are unchanged without a section view; with one they carry it for STEP only" {
            val dir = TestSupport.newDir()
            val script = dir.resolve("a.kstep.kts")
            val out = dir.resolve("o.step")
            val request =
                SectionViewRequest(
                    "v",
                    listOf(SectionViewPlane(0.0, 0.0, 0.0, 1.0, 0.0, 0.0)),
                    SectionViewCamera(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
                )
            val plain =
                listOf(
                    script.toAbsolutePath().normalize().toString(),
                    "--format",
                    "step",
                    "--out",
                    out.toString(),
                    "--output",
                    "json",
                )
            try {
                ExportWorkerRunner(dir).workerArguments(script, ExportFormat.STEP, out) shouldBe plain
                val runner = ExportWorkerRunner(dir, sectionView = { request }, validateModel = { true })
                runner.workerArguments(script, ExportFormat.STEP, out) shouldBe
                    plain + listOf("--section-view", SectionViewArg.format(request), "--validate")
                (SectionViewArg.FLAG in runner.workerArguments(script, ExportFormat.GLB, out)) shouldBe false
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

        "the note of the worker result reaches the success state" {
            lateinit var h: Harness
            h =
                harness { _, _, g, _ ->
                    ExportWorkerResult.Produced(
                        h.produce(g).shouldBeInstanceOf<ExportWorkerResult.Produced>().file,
                        "Saved with 1 sketch(es) (4 curve(s)).",
                    )
                }
            try {
                h.controller.begin(h.script, ExportFormat.STEP, h.out)
                h.controller.start()
                val done = h.awaitState { it is ExportState.Succeeded }.shouldBeInstanceOf<ExportState.Succeeded>()
                done.note shouldBe "Saved with 1 sketch(es) (4 curve(s))."
            } finally {
                h.cleanup()
            }
        }

        "a .stpz target gets an archive of the worker output, a .step target its bytes (ADR-0241)"
            .config(timeout = 60.seconds) {
                lateinit var h: Harness
                h = harness { _, _, g, _ -> h.produce(g) }
                val content = "ISO-10303-21;\nDATA;".toByteArray()
                try {
                    for (name in listOf("part.step", "part.stpZ")) {
                        h.controller.begin(h.script, ExportFormat.STEP, h.out)
                        h.controller.chooseTarget(h.out.resolve(name))
                        h.controller.start()
                        val done = h.awaitState { it is ExportState.Succeeded }
                        done.shouldBeInstanceOf<ExportState.Succeeded>().fileName shouldBe name
                        done.shouldBeInstanceOf<ExportState.Succeeded>().bytes shouldBe Files.size(h.out.resolve(name))
                        h.controller.closeDialog()
                    }
                    Files.readAllBytes(h.out.resolve("part.step")) shouldBe content
                    StepContainer.decompress(Files.readAllBytes(h.out.resolve("part.stpZ"))) shouldBe content
                    names(h.out) shouldBe listOf("part.step", "part.stpZ")
                    check(TestSupport.await(20_000) { names(h.session).isEmpty() }) { names(h.session).toString() }
                } finally {
                    h.cleanup()
                }
            }

        "a failed write of a .stpz export leaves no temporary file behind".config(timeout = 60.seconds) {
            val dir = TestSupport.newDir()
            val out = Files.createDirectory(dir.resolve("out"))
            val session = Files.createDirectory(dir.resolve("session"))
            val script = TestSupport.script(dir, "bracket", "// x\n")
            val controller =
                ExportController(
                    worker = { _, _, gen, _ ->
                        ExportWorkerResult.Produced(
                            Files.write(session.resolve("export-$gen.step"), "ISO-10303-21;\nDATA;".toByteArray()),
                        )
                    },
                    writer = ExportAtomicWriter(beforeMove = { throw java.io.IOException("disk full") }),
                )
            try {
                controller.begin(script, ExportFormat.STEP, out)
                controller.chooseTarget(out.resolve("part.stpz"))
                controller.start()
                check(
                    TestSupport.await(20_000) {
                        (controller.state.value as? ExportState.Configuring)?.error?.code ==
                            DesktopErrorCodes.EXPORT_WRITE_FAILED
                    },
                ) { controller.state.value.toString() }
                names(out) shouldBe emptyList()
                check(TestSupport.await(20_000) { names(session).isEmpty() }) { names(session).toString() }
            } finally {
                controller.close()
                dir.toFile().deleteRecursively()
            }
        }

        "the model check choice is off by default and can be changed while configuring" {
            lateinit var h: Harness
            h = harness { _, _, g, _ -> h.produce(g) }
            try {
                h.controller.validateModel shouldBe false
                h.controller.validateModel = true
                h.controller.validateModel shouldBe true
                h.controller.validateModel = false
                h.controller.validateModel shouldBe false
            } finally {
                h.cleanup()
            }
        }

        "a successful export writes the target atomically and removes the worker output".config(timeout = 60.seconds) {
            lateinit var h: Harness
            h = harness { _, _, g, _ -> h.produce(g) }
            try {
                h.controller.begin(h.script, ExportFormat.STEP, h.out)
                h.controller.start()
                val done = h.awaitState { it is ExportState.Succeeded }.shouldBeInstanceOf<ExportState.Succeeded>()
                done.fileName shouldBe "bracket.step"
                Files.readString(h.out.resolve("bracket.step")) shouldBe "ISO-10303-21;\nDATA;"
                names(h.out) shouldBe listOf("bracket.step")
                names(h.session) shouldBe emptyList()
            } finally {
                h.cleanup()
            }
        }

        "an existing target needs the inline confirmation, then it is replaced".config(timeout = 60.seconds) {
            lateinit var h: Harness
            h = harness { _, _, g, _ -> h.produce(g) }
            try {
                Files.writeString(h.out.resolve("bracket.step"), "old")
                h.controller.begin(h.script, ExportFormat.STEP, h.out)
                (h.controller.state.value as ExportState.Configuring).overwrite shouldBe Overwrite.NeedsConfirm(3)
                h.controller.start() // ignored without the confirmation
                h.controller.state.value
                    .shouldBeInstanceOf<ExportState.Configuring>()
                Files.readString(h.out.resolve("bracket.step")) shouldBe "old"
                h.controller.confirmReplace()
                h.controller.start()
                h.awaitState { it is ExportState.Succeeded }
                Files.readString(h.out.resolve("bracket.step")) shouldBe "ISO-10303-21;\nDATA;"
            } finally {
                h.cleanup()
            }
        }

        "a failing worker leads back to Configuring with the error and writes nothing".config(timeout = 60.seconds) {
            val error = DesktopError(DesktopErrorCodes.EXPORT_FAILED, null, null, "the script has no geometry")
            val h = harness { _, _, _, _ -> ExportWorkerResult.Failure(error) }
            try {
                h.controller.begin(h.script, ExportFormat.STL, h.out)
                h.controller.start()
                val state = h.awaitState { it is ExportState.Configuring && it.error != null }
                state.shouldBeInstanceOf<ExportState.Configuring>().error shouldBe error
                names(h.out) shouldBe emptyList()
            } finally {
                h.cleanup()
            }
        }

        "an invalid worker output is KSTEP-D-024, nothing is written and the output is removed".config(
            timeout = 60.seconds,
        ) {
            lateinit var h: Harness
            h = harness { _, _, g, _ -> h.produce(g, "not a step file".toByteArray()) }
            try {
                h.controller.begin(h.script, ExportFormat.STEP, h.out)
                h.controller.start()
                val state = h.awaitState { it is ExportState.Configuring && it.error != null }
                state.shouldBeInstanceOf<ExportState.Configuring>().error!!.code shouldBe
                    DesktopErrorCodes.EXPORT_OUTPUT_INVALID
                names(h.out) shouldBe emptyList()
                names(h.session) shouldBe emptyList()
            } finally {
                h.cleanup()
            }
        }

        "a stop while the worker runs writes nothing even if the worker still returns a file".config(
            timeout = 60.seconds,
        ) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            lateinit var h: Harness
            h =
                harness { _, _, g, _ ->
                    entered.countDown()
                    release.await()
                    h.produce(g)
                }
            try {
                h.controller.begin(h.script, ExportFormat.STEP, h.out)
                h.controller.start()
                entered.await()
                h.controller.stop()
                val state =
                    h.controller.state.value
                        .shouldBeInstanceOf<ExportState.Configuring>()
                state.notice shouldBe ExportText.STOPPED_NOTICE
                release.countDown()
                TestSupport.await(10_000) { names(h.session).isEmpty() } shouldBe true
                names(h.out) shouldBe emptyList()
                h.controller.state.value
                    .shouldBeInstanceOf<ExportState.Configuring>()
            } finally {
                release.countDown()
                h.cleanup()
            }
        }

        "a second start while running does not start a second worker".config(timeout = 60.seconds) {
            val calls = AtomicInteger()
            val release = CountDownLatch(1)
            lateinit var h: Harness
            h =
                harness { _, _, g, _ ->
                    calls.incrementAndGet()
                    release.await()
                    h.produce(g)
                }
            try {
                h.controller.begin(h.script, ExportFormat.STEP, h.out)
                h.controller.start()
                h.controller.start()
                h.controller.start()
                release.countDown()
                h.awaitState { it is ExportState.Succeeded }
                calls.get() shouldBe 1
            } finally {
                release.countDown()
                h.cleanup()
            }
        }

        "an unwritable or invalid target is shown before any run" {
            val h = harness { _, _, _, _ -> error("must not run") }
            try {
                h.controller.begin(h.script, ExportFormat.STEP, h.dir.resolve("missing-folder"))
                val state =
                    h.controller.state.value
                        .shouldBeInstanceOf<ExportState.Configuring>()
                state.error!!.code shouldBe DesktopErrorCodes.EXPORT_TARGET_INVALID
            } finally {
                h.cleanup()
            }
        }

        "changing the format keeps the stem and re-checks the new name".config(timeout = 60.seconds) {
            val h = harness { _, _, _, _ -> error("must not run") }
            try {
                Files.writeString(h.out.resolve("bracket.glb"), "12345")
                h.controller.begin(h.script, ExportFormat.STEP, h.out)
                h.controller.chooseFormat(ExportFormat.GLB)
                val state =
                    h.controller.state.value
                        .shouldBeInstanceOf<ExportState.Configuring>()
                state.target shouldBe h.out.resolve("bracket.glb")
                state.overwrite shouldBe Overwrite.NeedsConfirm(5)
            } finally {
                h.cleanup()
            }
        }

        "the progress throttle lets at most ten reports per second pass and never swallows the last one" {
            var now = 0L
            val throttle = ProgressThrottle { now }
            throttle.admit(1, 100) shouldBe true
            now = 50
            throttle.admit(2, 100) shouldBe false
            now = 99
            throttle.admit(3, 100) shouldBe false
            now = 100
            throttle.admit(4, 100) shouldBe true
            now = 110
            throttle.admit(100, 100) shouldBe true
        }
    })
