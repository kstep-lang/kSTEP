package dev.kstep.desktop.ui

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * Source checks of the exploded view wiring (ADR-0152): the derived scene reaches the canvas, the picking and Home
 * only. String based heuristics, accepted like in [ToolbarSourceTest].
 */
class ExplodeWiringSourceTest :
    StringSpec({
        val root =
            generateSequence(Path.of(System.getProperty("kstep.desktop.fixtures")).toAbsolutePath()) { it.parent }
                .map { it.resolve("src/main/kotlin/dev/kstep/desktop/ui") }
                .first { Files.isDirectory(it) }
        val app = Files.readString(root.resolve("DesktopApp.kt"))
        val derived = Regex("\\b(exploded|shownMesh|pickParts|effectiveStep)\\b")

        fun between(
            from: String,
            to: String,
        ): String {
            val start = app.indexOf(from)
            val end = app.indexOf(to, start + from.length)
            check(start >= 0 && end > start) { "not found: $from .. $to" }
            return app.substring(start, end)
        }

        "canvas, picking and Home use the shown scene".config(timeout = 60.seconds) {
            app shouldContain "PickIndex(m, it)"
            between("val pickIndex =", "val tree: AssemblyTree?") shouldContain "shownMesh?.let"
            between("val pickIndex =", "val tree: AssemblyTree?") shouldContain "pickParts?.let"
            between("val home: () -> Unit", "val menuOs") shouldContain "fitReference = shownMesh?.mesh"
            between("Canvas(\n                                        state,", "openFile,") shouldContain "shownMesh"
        }

        "selection info, MCP and export never see the derived scene".config(timeout = 60.seconds) {
            listOf(
                between("val selectedPart: PartInfo?", "// The camera and the fit scale"),
                between("val menuModel: MenuModel?", "val home: () -> Unit"),
                between("val mcpPublisher =", "AutoPreviewDriver("),
                between("val openExport: () -> Unit", "var selectedError by"),
            ).forEach { derived.containsMatchIn(it) shouldBe false }
            app shouldContain "partsNow = { partsNowState.value }"
            app shouldContain "val partsNowState = rememberUpdatedState(parts)"
        }
    })
