package dev.kstep.desktop.ui

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path

/** The wiring of the section view in the window (ADR-0155) that no headless scene reaches. */
class SectionWiringSourceTest :
    StringSpec({
        val app =
            generateSequence(Path.of(System.getProperty("kstep.desktop.fixtures")).toAbsolutePath()) { it.parent }
                .map { it.resolve("src/main/kotlin/dev/kstep/desktop/ui/DesktopApp.kt") }
                .first { Files.isRegularFile(it) }
                .let(Files::readString)

        "highlight and visibility use the table of the drawn mesh" {
            app.contains("VisibilityView.of(visibilityState, sc, tree, it)") shouldBe true
            app.contains("pickParts?.let { VisibilityView.of(") shouldBe true
            val highlight = app.substringAfter("derivedStateOf<CanvasHighlight?> {").substringBefore("accentRgb")
            highlight.trim().startsWith("pickParts?.let {") shouldBe true
        }

        "the model is cut before it is exploded, inspector and export keep the original" {
            app.contains("explodedScene(baseMesh, baseParts, explodeVectors") shouldBe true
            app.contains("val explodeVectors = remember(parts)") shouldBe true
            app.contains("partsNow = { partsNowState.value }") shouldBe true
        }

        "the section export dialog compares the section on screen with the one it was opened for" {
            val onExport = app.substringAfter("onExport = { saveFirst ->").substringBefore("onStop = exporter::stop")
            onExport.contains("SectionViewExport.staleReason(") shouldBe true
            onExport.contains("exporter.requestedSectionView") shouldBe true
        }
    })
