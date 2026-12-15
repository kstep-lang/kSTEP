package dev.kstep.desktop.ui

import dev.kstep.desktop.edit.EditorState
import dev.kstep.desktop.edit.LineEnding
import dev.kstep.desktop.run.DesktopModel
import dev.kstep.desktop.run.DesktopState
import dev.kstep.desktop.run.PreviewOrigin
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.time.Instant

class SectionViewPreviewTest :
    StringSpec({
        val file = Path.of("a.kstep.kts")
        val model = DesktopModel(null, 0, 1, Instant.EPOCH, 1, emptyList(), sourceText = "x\n")

        fun editing(
            text: String = "x\n",
            base: String = "x\n",
        ) = EditorState.Editing(file, base, null, text, LineEnding.LF, false, false)

        "only the successful preview of exactly the saved script matches" {
            previewMatchesSaved(DesktopState.Ok(file, 1, model), editing()) shouldBe true
            previewMatchesSaved(DesktopState.Idle, editing()) shouldBe false
            previewMatchesSaved(DesktopState.Ok(file, 1, model), editing(text = "y\n")) shouldBe false
            previewMatchesSaved(DesktopState.Ok(file, 1, model), editing(text = "y\n", base = "y\n")) shouldBe false
            previewMatchesSaved(DesktopState.Ok(Path.of("b.kstep.kts"), 1, model), editing()) shouldBe false
            val buffer = model.copy(origin = PreviewOrigin.Buffer("x\n"))
            previewMatchesSaved(DesktopState.Ok(file, 1, buffer), editing()) shouldBe false
            previewMatchesSaved(DesktopState.Ok(file, 1, model.copy(sourceText = null)), editing()) shouldBe false
        }
    })
