package dev.kstep.desktop.edit

import dev.kstep.desktop.TestSupport
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** File > New and Save As with all dialogs faked, real files in temporary folders (ADR-0153). */
class ScriptFileFlowsTest :
    StringSpec({
        val limit = 30.seconds

        class NewHarness {
            val dir: Path = TestSupport.newDir()
            val log = mutableListOf<String>()
            var discard: () -> Boolean = { true }
            var target: Path? = dir.resolve("a")
            var overwrite = true
            var buffer = "old"
            var opened: Path? = null
            var onChoose: () -> Unit = {}
            var geometry = false
            var geometryAsked = 0
            var result: AtomicSaver.Result? = null
            val saver = AtomicSaver()

            val flow =
                NewScriptFlow(
                    confirmDiscard = {
                        log += "discard?"
                        discard()
                    },
                    bufferText = { buffer },
                    chooseTarget = { _, _ ->
                        log += "choose"
                        onChoose()
                        target
                    },
                    confirmOverwrite = {
                        log += "overwrite?"
                        overwrite
                    },
                    write = { p, b, o -> result ?: saver.save(p, b, null, o) },
                    openWithoutAsking = { opened = it },
                    report = { log += "report:$it" },
                    geometryAvailable = {
                        geometryAsked++
                        geometry
                    },
                )
        }

        "cancelling the unsaved question shows no dialog and writes nothing".config(timeout = limit) {
            val h = NewHarness()
            h.discard = { false }
            h.flow.run(h.dir) shouldBe false
            h.log shouldBe listOf("discard?")
            Files.list(h.dir).use { it.count() } shouldBe 0L
        }

        "cancelling the file dialog writes nothing".config(timeout = limit) {
            val h = NewHarness()
            h.target = null
            h.flow.run(h.dir) shouldBe false
            h.opened shouldBe null
            Files.list(h.dir).use { it.count() } shouldBe 0L
        }

        "a new script gets the suffix, the template and is opened after one question".config(timeout = limit) {
            val h = NewHarness()
            h.flow.run(h.dir) shouldBe true
            val written =
                h.dir
                    .resolve("a.kstep.kts")
                    .toAbsolutePath()
                    .normalize()
            h.opened shouldBe written
            Files.readString(written) shouldBe NewScriptTemplate.text(false)
            h.log shouldBe listOf("discard?", "choose")
        }

        "the template follows the answer about the native bridge" {
            for (available in listOf(true, false)) {
                val h = NewHarness()
                h.geometry = available
                h.flow.run(h.dir) shouldBe true
                Files.readString(h.dir.resolve("a.kstep.kts")) shouldBe NewScriptTemplate.text(available)
                h.geometryAsked shouldBe 1
            }
        }

        "the bridge is not asked about when the dialog is cancelled" {
            val h = NewHarness()
            h.target = null
            h.flow.run(h.dir) shouldBe false
            h.geometryAsked shouldBe 0
        }

        "a refused overwrite keeps the file".config(timeout = limit) {
            val h = NewHarness()
            val file = h.dir.resolve("a.kstep.kts")
            Files.writeString(file, "keep")
            h.overwrite = false
            h.flow.run(h.dir) shouldBe false
            Files.readString(file) shouldBe "keep"
            h.opened shouldBe null
        }

        "an accepted overwrite replaces the file".config(timeout = limit) {
            val h = NewHarness()
            val file = h.dir.resolve("a.kstep.kts")
            Files.writeString(file, "keep")
            h.flow.run(h.dir) shouldBe true
            Files.readString(file) shouldBe NewScriptTemplate.text(false)
            h.log shouldBe listOf("discard?", "choose", "overwrite?")
        }

        "a buffer that changed during the dialog is asked about again".config(timeout = limit) {
            val h = NewHarness()
            h.onChoose = { h.buffer = "edited by an agent" }
            var asked = 0
            h.discard = { ++asked == 1 }
            h.flow.run(h.dir) shouldBe false
            asked shouldBe 2
            h.opened shouldBe null
            Files.list(h.dir).use { it.count() } shouldBe 0L
        }

        "a failed write or a file that appeared meanwhile opens nothing".config(timeout = limit) {
            for (result in listOf(AtomicSaver.Result.Failed(SaveFailure.IO), AtomicSaver.Result.Conflict(null))) {
                val h = NewHarness()
                h.result = result
                h.flow.run(h.dir) shouldBe false
                h.opened shouldBe null
                h.log.last().startsWith("report:") shouldBe true
            }
        }

        "the suffix is completed and untitled names count up".config(timeout = limit) {
            fun name(s: String) = ScriptFileNames.withSuffix(Path.of("/w", s)).fileName.toString()
            name("a") shouldBe "a.kstep.kts"
            name("a.kstep") shouldBe "a.kstep.kts"
            name("a.kts") shouldBe "a.kstep.kts"
            name("a.kstep.kts") shouldBe "a.kstep.kts"
            val dir = Path.of("/w")
            ScriptFileNames.untitledName(dir) { false } shouldBe "Untitled.kstep.kts"
            val taken = setOf(dir.resolve("Untitled.kstep.kts"), dir.resolve("Untitled-2.kstep.kts"))
            ScriptFileNames.untitledName(dir) { it in taken } shouldBe "Untitled-3.kstep.kts"
        }

        class SaveAsHarness {
            val dir: Path = TestSupport.newDir()
            val current: Path = Files.writeString(dir.resolve("s.kstep.kts"), "x")
            val log = mutableListOf<String>()
            var target: Path? = null
            var overwrite = true
            var result: SaveAsResult = SaveAsResult.Saved

            val flow =
                SaveAsFlow(
                    currentPath = { current },
                    chooseTarget = { _, _ -> target },
                    confirmOverwrite = {
                        log += "overwrite?"
                        overwrite
                    },
                    save = { log += "save" },
                    saveAs = { p, o ->
                        log += "saveAs ${p.fileName} $o"
                        result
                    },
                    retarget = { log += "retarget ${it.fileName}" },
                    report = { log += "report:$it" },
                )
        }

        "Save As to the open file is a plain save without a question".config(timeout = limit) {
            val h = SaveAsHarness()
            h.target = h.dir.resolve(".").resolve("s.kstep.kts")
            h.flow.run() shouldBe true
            h.log shouldBe listOf("save")
        }

        "Save As to a new file retargets only after the write".config(timeout = limit) {
            val h = SaveAsHarness()
            h.target = h.dir.resolve("t")
            h.flow.run() shouldBe true
            h.log shouldBe listOf("saveAs t.kstep.kts false", "retarget t.kstep.kts")
        }

        "Save As cancelled, refused or failed does not retarget".config(timeout = limit) {
            val cancelled = SaveAsHarness()
            cancelled.flow.run() shouldBe false
            cancelled.log shouldBe emptyList()

            val refused = SaveAsHarness()
            refused.target = Files.writeString(refused.dir.resolve("t.kstep.kts"), "y")
            refused.overwrite = false
            refused.flow.run() shouldBe false
            refused.log shouldBe listOf("overwrite?")

            for (r in listOf(
                SaveAsResult.Failed(SaveFailure.IO),
                SaveAsResult.TargetExists,
                SaveAsResult.Unavailable,
            )) {
                val h = SaveAsHarness()
                h.target = h.dir.resolve("t")
                h.result = r
                h.flow.run() shouldBe false
                h.log.size shouldBe 2
                h.log.last().startsWith("report:") shouldBe true
            }
        }
    })
